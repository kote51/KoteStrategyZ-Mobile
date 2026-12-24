package com.kotestrategyz.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.kotestrategyz.core.IpFamilyAutoController
import com.kotestrategyz.core.IpFamilyMode
import com.kotestrategyz.core.OperationFailureKind
import com.kotestrategyz.core.OperationPhase
import com.kotestrategyz.core.OperationSnapshot
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors

/**
 * KSZ physical-network diagnostics. All probes are bound to a validated
 * non-VPN Android Network; the screen never tests through its own VPN TUN.
 */
class NetworkDiagnosticsActivity : Activity() {
    private companion object {
        const val MAX_VISIBLE_REPORT_CHARS = 24_000
        // Shared across Activity instances so monitor refreshes cannot duplicate timeline events.
        val lastProfileEvent = java.util.concurrent.atomic.AtomicReference<String?>(null)
    }

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView
    private lateinit var modeGroup: RadioGroup
    private lateinit var runButton: Button
    private lateinit var autoApplyToggle: CheckBox
    private lateinit var profileStatus: TextView
    private lateinit var connectionLight: TextView
    private lateinit var connectionHealth: TextView
    private lateinit var profileAutoToggle: CheckBox
    private var networkMonitor: KoteNetworkMonitor? = null
    private val profileRuntime by lazy { NetworkProfileRuntime(this) }
    @Volatile private var lastObservedSnapshot: NetworkSnapshot? = null
    private var latestReport: String = ""
    private var diagnosticsGeneration: Long = 0L
    private var diagnosticsState: OperationSnapshot<String> = OperationSnapshot()
    @Volatile private var activityDestroyed: Boolean = false
    private val createLogRequestCode = 7412
    private val exportBackupRequestCode = 7413
    private val importBackupRequestCode = 7414
    private var pendingBackupImport: String? = null
    private val settings by lazy {
        getSharedPreferences("ksz_network_settings", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = KszTheme.statusBar
        window.navigationBarColor = KszTheme.statusBar

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(KszTheme.canvas)
        }
        val scroll = ScrollView(this).apply { addView(root) }
        KszTypography.applyRecursively(scroll)
        setContentView(scroll)

        root.addView(label("KOTESTRATEGYZ  /  NETWORK LAB", 11, KszTheme.accentCyan, true))
        root.addView(label("Сеть и диагностика", 26, KszTheme.white, true).apply {
            setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(label(
            "DNS · TCP · TLS отдельно по IPv4 и IPv6. Проверяем физическую сеть; эти режимы не меняют маршруты AWG.",
            14, KszTheme.textSecondarySoft, false
        ))
        profileStatus = label("Профиль сети: ожидаю подтверждённую физическую сеть…", 13, KszTheme.textSecondarySoft, false).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(48)
            background = panelBackground(16)
        }
        root.addView(profileStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val healthRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = panelBackground(16)
        }
        connectionLight = label("●", 22, KszTheme.warning, true)
        connectionHealth = label("Качество физической сети: ожидает проверки", 13, KszTheme.textSecondarySoft, false)
        healthRow.addView(connectionLight, LinearLayout.LayoutParams(dp(28), dp(32)))
        healthRow.addView(connectionHealth, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(healthRow)
        val saveNetworkProfileButton = Button(this).apply {
            text = "Сохранить профиль текущей сети"
            isAllCaps = false
            styleActionButton(this)
            setOnClickListener { saveCurrentNetworkProfile() }
        }
        root.addView(saveNetworkProfileButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(6) })

        profileAutoToggle = CheckBox(this).apply {
            text = "Автоматически выбирать профиль по активной сети"
            textSize = 13f
            setTextColor(KszTheme.white)
            buttonTintList = android.content.res.ColorStateList.valueOf(KszTheme.accentCyan)
            isChecked = profileRuntime.currentSettings().autoSwitchEnabled &&
                profileRuntime.currentSettings().pinnedSlot == null
            setOnCheckedChangeListener { _, checked ->
                if (profileRuntime.setAutomaticSelection(checked)) {
                    KszEventLog.record(this@NetworkDiagnosticsActivity, "network_profile_auto_selection_changed",
                        details = mapOf("enabled" to checked.toString(), "apply" to "selection_only"))
                    networkMonitor?.refreshAll()
                } else {
                    Toast.makeText(this@NetworkDiagnosticsActivity, "Не удалось сохранить режим профилей",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(profileAutoToggle)

        val pinProfileButton = Button(this).apply {
            text = "Закрепить профиль вручную"
            isAllCaps = false
            styleActionButton(this)
            setOnClickListener { choosePinnedNetworkProfile() }
        }
        root.addView(pinProfileButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ))

        val editProfileButton = Button(this).apply {
            text = "Настроить IP-режим профиля"
            isAllCaps = false
            styleActionButton(this)
            setOnClickListener { editNetworkProfilePolicy() }
        }
        root.addView(editProfileButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ))

        val clearPinButton = Button(this).apply {
            text = "Снять закрепление · включить Авто"
            isAllCaps = false
            styleActionButton(this)
            setOnClickListener {
                if (profileRuntime.clearPinAndEnableAutomaticSelection()) {
                    profileAutoToggle.isChecked = true
                    KszEventLog.record(this@NetworkDiagnosticsActivity, "network_profile_pin_cleared",
                        details = mapOf("auto_selection" to "enabled"))
                    networkMonitor?.refreshAll()
                } else {
                    Toast.makeText(this@NetworkDiagnosticsActivity, "Не удалось изменить режим профилей",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(clearPinButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ))

        root.addView(label("РЕЖИМ IP-СЕМЕЙСТВА", 11, KszTheme.warning, true).apply {
            setPadding(0, dp(22), 0, dp(8))
        })
        modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modes = listOf(
            "auto_failover" to "Авто: оценка + рекомендация переключения",
            "auto" to "Авто по задержке (диагностика)",
            "ipv4" to "Тестировать только IPv4",
            "ipv6" to "Тестировать только IPv6",
        )
        modes.forEach { (value, title) ->
            modeGroup.addView(RadioButton(this).apply {
                id = ViewGroup.generateViewId()
                tag = value
                text = title
                textSize = 14f
                setTextColor(KszTheme.white)
                buttonTintList = android.content.res.ColorStateList.valueOf(KszTheme.accentCyan)
                isChecked = settings.getString("ksz_ip_family_mode", "auto_failover") == value
            })
        }
        modeGroup.setOnCheckedChangeListener { group, checkedId ->
            val selected = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            settings.edit().putString("ksz_ip_family_mode", selected.tag as String).apply()
            KszEventLog.record(this, "ip_family_mode_changed", details = mapOf("mode" to (selected.tag as String)))
            output.text = "Режим сохранён: ${selected.text}\nЗапусти диагностику, чтобы проверить доступность."
        }
        root.addView(modeGroup)

        autoApplyToggle = CheckBox(this).apply {
            text = "Автоприменение только к DPI (AmneziaWG не меняется)"
            textSize = 13f
            setTextColor(KszTheme.white)
            buttonTintList = android.content.res.ColorStateList.valueOf(KszTheme.accentCyan)
            isChecked = settings.getBoolean("ksz_ip_family_apply_automatically", false)
            setOnCheckedChangeListener { _, checked ->
                settings.edit().putBoolean("ksz_ip_family_apply_automatically", checked).apply()
                KszEventLog.record(
                    this@NetworkDiagnosticsActivity,
                    "ip_family_auto_apply_changed",
                    details = mapOf("enabled" to checked.toString(), "scope" to "KSZ_DPI_ONLY"),
                )
            }
        }
        root.addView(autoApplyToggle)

        runButton = Button(this).apply {
            text = "Запустить диагностику"
            isAllCaps = false
            styleActionButton(this, primary = true)
            setOnClickListener { runDiagnostics() }
        }
        root.addView(runButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(18) })

        val repairButton = Button(this).apply {
            text = "Самопроверка и восстановление MTProto"
            isAllCaps = false
            styleActionButton(this)
            setOnClickListener {
                AmneziaMtProtoRelayService.recover(this@NetworkDiagnosticsActivity)
                KszEventLog.record(this@NetworkDiagnosticsActivity, "mtproto_self_repair_requested")
                output.text = "Самопроверка MTProto запущена. KSZ проверит выбранный маршрут, при необходимости пересоздаст релей и проверит настоящий Telegram MTProto handshake. Результат смотри в журнале событий."
            }
        }
        root.addView(repairButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(8) })

        val repairHint = label(
            "Конфигурации не меняются. В AWG_ONLY прямой обход не включается.",
            12, KszTheme.textSecondarySoft, false,
        )
        root.addView(repairHint)

        val logActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val copyLogButton = Button(this).apply {
            text = "Скопировать лог"
            isAllCaps = false
            setOnClickListener { copyLog() }
        }
        val saveLogButton = Button(this).apply {
            text = "Сохранить .txt"
            isAllCaps = false
            setOnClickListener { saveLog() }
        }
        val historyButton = Button(this).apply {
            text = "Журнал событий"
            isAllCaps = false
            setOnClickListener { showEventHistory() }
        }
        logActions.addView(copyLogButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        logActions.addView(saveLogButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })
        root.addView(logActions)
        root.addView(historyButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        val backupActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        val exportBackupButton = Button(this).apply {
            text = "Экспорт настроек"
            isAllCaps = false
            setOnClickListener { exportSettingsBackup() }
        }
        val importBackupButton = Button(this).apply {
            text = "Импорт настроек"
            isAllCaps = false
            setOnClickListener { importSettingsBackup() }
        }
        backupActions.addView(exportBackupButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        backupActions.addView(importBackupButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })
        root.addView(backupActions)

        output = label(
            "Выбери семейство адресов для проверки. Это не переключает маршрут AWG. Telegram здесь проверяется через HTTPS API, не через MTProto.",
            13, KszTheme.white, false
        ).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            minHeight = dp(92)
            background = panelBackground(18)
        }
        root.addView(output, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        latestReport = KszEventLog.readLatestReport(this)
        if (latestReport.isNotBlank()) {
            output.text = "Последний сохранённый отчёт (время формирования указано внутри):\n\n" + visibleReport(latestReport)
        }
    }

    override fun onResume() {
        super.onResume()
        startNetworkProfileMonitor()
        if (::modeGroup.isInitialized) {
            val current = settings.getString("ksz_ip_family_mode", "auto_failover")
            autoApplyToggle.isChecked = settings.getBoolean("ksz_ip_family_apply_automatically", false)
            val profileSettings = profileRuntime.currentSettings()
            profileAutoToggle.isChecked = profileSettings.autoSwitchEnabled && profileSettings.pinnedSlot == null
            for (index in 0 until modeGroup.childCount) {
                val button = modeGroup.getChildAt(index) as? RadioButton ?: continue
                button.isChecked = button.tag == current
            }
        }
    }

    private fun startNetworkProfileMonitor() {
        if (networkMonitor != null) return
        val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        networkMonitor = KoteNetworkMonitor(connectivity, onChanged = { snapshots ->
            val activeNetworkId = connectivity.activeNetwork?.hashCode()
            val active = snapshots.firstOrNull { it.networkId == activeNetworkId }
                ?: snapshots.singleOrNull()
            lastObservedSnapshot = active
            val decision = active?.let(profileRuntime::evaluate)
            if (decision != null) {
                val signature = "${active.networkId}|${decision.networkKind}|${decision.profile.strategyProfileId}|${decision.profile.ipFamilyMode}|${decision.reason}"
                if (lastProfileEvent.getAndSet(signature) != signature) {
                    KszEventLog.record(this, "network_profile_selected", details = mapOf(
                        "network_kind" to decision.networkKind.name,
                        "strategy_profile" to decision.profile.strategyProfileId,
                        "ip_family_mode" to decision.profile.ipFamilyMode.name,
                        "reconnect_required" to decision.reconnectRequired.toString(),
                        "reason" to decision.reason,
                        "apply" to "selection_only_no_route_change",
                    ))
                }
                profileStatus.post {
                    profileStatus.text = "Профиль сети: ${decision.profile.strategyProfileId} · ${decision.profile.ipFamilyMode}\n${decision.reason}. Маршруты не менялись."
                }
                setConnectionIndicator(KszTheme.warning, "Сеть подтверждена; ожидает диагностики")
            } else if (snapshots.isEmpty()) {
                profileStatus.post { profileStatus.text = "Профиль сети: нет подтверждённой физической сети." }
                setConnectionIndicator(KszTheme.statusError, "Нет подтверждённой физической сети")
            }
        }).also { monitor ->
            runCatching { monitor.start(); monitor.refreshAll() }
                .onFailure {
                    networkMonitor = null
                    profileStatus.text = "Профиль сети: монитор недоступен (${it.javaClass.simpleName})."
                }
        }
    }

    private fun saveCurrentNetworkProfile() {
        val snapshot = lastObservedSnapshot
        if (snapshot == null) {
            Toast.makeText(this, "Нет подтверждённой активной физической сети", Toast.LENGTH_LONG).show()
            return
        }
        val choices = when (snapshot.kind) {
            AndroidNetworkKind.WIFI -> listOf(
                "Домашний Wi-Fi" to NetworkProfileSlot.HOME_WIFI,
                "Публичный Wi-Fi" to NetworkProfileSlot.PUBLIC_WIFI,
            )
            AndroidNetworkKind.CELLULAR -> listOf("Мобильная сеть" to NetworkProfileSlot.MOBILE)
            else -> listOf("Пользовательская сеть" to NetworkProfileSlot.CUSTOM)
        }
        AlertDialog.Builder(this)
            .setTitle("Сохранить профиль для ${snapshot.kind}?")
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                val slot = choices[which].second
                if (profileRuntime.rememberCurrentNetwork(snapshot, slot)) {
                    KszEventLog.record(this, "network_profile_saved", details = mapOf(
                        "slot" to slot.name,
                        "network_kind" to snapshot.kind.name,
                        "identity" to if (snapshot.kind == AndroidNetworkKind.WIFI) "sha256_opaque" else "not_applicable",
                    ))
                    Toast.makeText(this, "Профиль сохранён: ${choices[which].first}. Используется текущая стратегия по умолчанию.", Toast.LENGTH_LONG).show()
                    lastProfileEvent.set(null)
                    networkMonitor?.refreshAll()
                } else {
                    Toast.makeText(this, "Не удалось сохранить профиль сети", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun choosePinnedNetworkProfile() {
        val profiles = profileRuntime.currentSettings().profiles
        val slots = NetworkProfileSlot.values().filter { profiles[it]?.profile?.enabled == true }
        if (slots.isEmpty()) {
            Toast.makeText(this, "Сначала сохрани хотя бы один профиль сети", Toast.LENGTH_LONG).show()
            return
        }
        val labels = slots.map { slot ->
            val stored = profiles.getValue(slot)
            "${slotLabel(slot)} · ${stored.profile.strategyProfileId}"
        }
        AlertDialog.Builder(this)
            .setTitle("Закрепить профиль до ручной отмены")
            .setItems(labels.toTypedArray()) { _, which ->
                val slot = slots[which]
                if (profileRuntime.pinProfile(slot)) {
                    profileAutoToggle.isChecked = false
                    KszEventLog.record(this, "network_profile_pinned",
                        details = mapOf("slot" to slot.name, "apply" to "selection_only_no_route_change"))
                    networkMonitor?.refreshAll()
                } else {
                    Toast.makeText(this, "Профиль недоступен или отключён", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun editNetworkProfilePolicy() {
        val profiles = profileRuntime.currentSettings().profiles
        val slots = NetworkProfileSlot.values().filter { profiles[it] != null }
        if (slots.isEmpty()) {
            Toast.makeText(this, "Сначала сохрани профиль сети", Toast.LENGTH_LONG).show()
            return
        }
        val strategyIds = com.kotestrategyz.core.StrategyCatalog.androidV013FamilyIds()
        val strategyLabels = listOf(
            "1 · SYN split", "2 · DELAY", "3 · QUIC", "4 · OOB + split",
            "5 · RST + split", "6 · SYN + RST", "7 · DELAY + RST", "8 · SYN + QUIC",
        )
        AlertDialog.Builder(this)
            .setTitle("Выбери профиль сети")
            .setItems(slots.map(::slotLabel).toTypedArray()) { _, which ->
                val slot = slots[which]
                val stored = profiles[slot] ?: return@setItems
                val currentIndex = strategyIds.indexOf(stored.profile.strategyProfileId).coerceAtLeast(0)
                AlertDialog.Builder(this)
                    .setTitle("Стратегия ByeDPI · ${slotLabel(slot)}")
                    .setSingleChoiceItems(strategyLabels.toTypedArray(), currentIndex) { dialog, strategyIndex ->
                        val strategyId = strategyIds[strategyIndex]
                        val modes = IpFamilyMode.values()
                        AlertDialog.Builder(this)
                            .setTitle("IP-режим · ${slotLabel(slot)}")
                            .setItems(modes.map { it.name }.toTypedArray()) { _, modeIndex ->
                                val mode = modes[modeIndex]
                                if (profileRuntime.updateProfilePolicy(
                                        slot,
                                        strategyId,
                                        mode,
                                        stored.profile.enabled,
                                    )
                                ) {
                                    KszEventLog.record(this, "network_profile_policy_updated",
                                        details = mapOf(
                                            "slot" to slot.name,
                                            "strategy_profile" to strategyId,
                                            "ip_family_mode" to mode.name,
                                            "apply" to "selection_only_no_engine_restart",
                                        ))
                                    networkMonitor?.refreshAll()
                                } else {
                                    Toast.makeText(this, "Стратегия не поддерживается или профиль не сохранён",
                                        Toast.LENGTH_LONG).show()
                                }
                            }
                            .setNegativeButton("Отмена", null)
                            .show()
                        dialog.dismiss()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun slotLabel(slot: NetworkProfileSlot): String = when (slot) {
        NetworkProfileSlot.HOME_WIFI -> "Домашний Wi-Fi"
        NetworkProfileSlot.MOBILE -> "Мобильная сеть"
        NetworkProfileSlot.PUBLIC_WIFI -> "Публичный Wi-Fi"
        NetworkProfileSlot.CUSTOM -> "Пользовательская сеть"
    }

    @Suppress("DEPRECATION")
    private fun runDiagnostics() {
        if (diagnosticsState.phase == OperationPhase.LOADING ||
            diagnosticsState.phase == OperationPhase.RETRYING
        ) return
        val generation = ++diagnosticsGeneration
        diagnosticsState = diagnosticsState.begin(generation, System.currentTimeMillis())
        runButton.isEnabled = false
        runButton.text = "Проверяю…"
        setConnectionIndicator(KszTheme.warning, "Проверка DNS, TCP и TLS…")
        KszEventLog.record(this, "network_diagnostics_started",
            details = mapOf("generation" to generation.toString()))
        output.text = "⏳ Проверяю физическую сеть, DNS, TCP и TLS…"
        executor.execute {
            if (!diagnosticsState.acceptsCallback(generation)) return@execute
            try {
                val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val networks = connectivity.allNetworks.filter { network ->
                    val caps = connectivity.getNetworkCapabilities(network)
                    caps != null &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                }
                if (networks.isEmpty()) {
                    KszEventLog.record(this, "network_diagnostics_no_validated_network", "WARN")
                    setConnectionIndicator(KszTheme.statusError, "Нет подтверждённой физической сети")
                    finishDiagnosticsFailure(
                        generation,
                        OperationFailureKind.OFFLINE,
                        "Нет подтверждённой физической сети с доступом в Интернет. Проверь Wi-Fi или мобильные данные и повтори проверку.",
                    )
                    return@execute
                }

                val fallbackMode = when (settings.getString("ksz_ip_family_mode", "auto_failover")) {
                    "auto" -> IpFamilyMode.AUTO
                    "ipv4" -> IpFamilyMode.IPV4_ONLY
                    "ipv6" -> IpFamilyMode.IPV6_ONLY
                    else -> IpFamilyMode.AUTO_FAILOVER
                }
                // Read the saved profile for each physical network. Its IP mode
                // controls this diagnostic decision only; no VPN route is changed.
                val diagnosticProfileRuntime = NetworkProfileRuntime(this)
                val hosts = listOf("www.youtube.com", "discord.com", "api.telegram.org")
                val report = StringBuilder()
                var totalTestedHosts = 0
                var successfulTcpHosts = 0
                var successfulTlsHosts = 0
                networks.forEachIndexed { index, network ->
                    val caps = connectivity.getNetworkCapabilities(network) ?: return@forEachIndexed
                    val snapshot = NetworkSnapshot.from(network, caps, connectivity.getLinkProperties(network))
                        ?: return@forEachIndexed
                    report.append("\nСЕТЬ ${index + 1}: ${snapshot.kind}")
                        .append("\nIPv4: ${snapshot.hasIpv4} · IPv6: ${snapshot.hasIpv6} · Android validated: ${snapshot.validated}\n")
                    val profileDecision = diagnosticProfileRuntime.evaluate(snapshot)
                    val mode = profileDecision?.profile?.ipFamilyMode ?: fallbackMode
                    val modeSource = if (profileDecision != null) "saved_network_profile" else "global_diagnostic_setting"
                    report.append("IP-режим диагностики: ").append(mode)
                        .append(" · источник: ").append(modeSource)
                        .append(profileDecision?.profile?.strategyProfileId?.let { " · стратегия: $it" } ?: "")
                        .append("\n")
                    KszEventLog.record(this, "network_diagnostics_profile_mode", details = mapOf(
                        "network" to snapshot.kind.name,
                        "mode" to mode.name,
                        "source" to modeSource,
                        "strategy_profile" to (profileDecision?.profile?.strategyProfileId ?: "none"),
                        "apply" to "diagnostics_only_no_route_change",
                    ))
                    val result = NetworkFamilyAutoProbe.probeServices(
                        network = network,
                        hosts = hosts,
                        controller = IpFamilyAutoController(),
                        mode = mode,
                        timeoutMillis = 2500,
                        minimumSuccessfulHosts = 2,
                    )
                    val testedHosts = result.ipv4 + result.ipv6
                    totalTestedHosts += testedHosts.size
                    successfulTcpHosts += testedHosts.count { it.tcp.success }
                    successfulTlsHosts += testedHosts.count { it.tls.success }
                    testedHosts.forEach { item ->
                        listOf("DNS" to item.dns, "TCP" to item.tcp, "TLS" to item.tls)
                            .forEach { (stage, step) ->
                                KszEventLog.record(this, "network_probe_result",
                                    if (step.success) "INFO" else "WARN",
                                    mapOf(
                                        "network" to snapshot.kind.name,
                                        "endpoint" to item.host,
                                        "family" to item.family.name,
                                        "phase" to stage,
                                        "failure_stage" to (item.failedStage?.name ?: "NONE"),
                                        "result" to if (step.success) "success" else "failed",
                                        "duration_ms" to (step.elapsedMillis?.toString() ?: "unknown"),
                                        "tcp_attempts" to if (stage == "TCP") item.tcpAttempts.toString() else "0",
                                        "reason" to step.detail,
                                    ))
                            }
                    }
                    appendFamilyReport(report, "IPv4", result.ipv4, hosts.size)
                    appendFamilyReport(report, "IPv6", result.ipv6, hosts.size)
                    report.append("\nРекомендация по результатам диагностики: ${result.decision.selected ?: "нет доступного семейства"}")
                        .append(" · критерий доступности: TCP · ${result.decision.reason}")
                        .append("\nМаршруты AWG не изменялись; автоматического обхода VPN нет.\n")
                }
                val greenThreshold = maxOf(2, (totalTestedHosts * 3 + 3) / 4)
                val warningThreshold = maxOf(1, (totalTestedHosts + 1) / 2)
                when {
                    totalTestedHosts == 0 -> setConnectionIndicator(KszTheme.statusError, "Нет результатов сетевой проверки")
                    successfulTlsHosts >= greenThreshold ->
                        setConnectionIndicator(KszTheme.success, "Хорошо: DNS, TCP и TLS проходят")
                    successfulTlsHosts >= warningThreshold || successfulTcpHosts >= warningThreshold ->
                        setConnectionIndicator(KszTheme.warning, "Частично: часть проверок проходит, TLS требует внимания")
                    else -> setConnectionIndicator(KszTheme.statusError, "Плохо: большинство TCP-проверок не проходит")
                }
                KszEventLog.record(this, "network_diagnostics_completed",
                    details = mapOf("generation" to generation.toString()))
                publish(
                    report.toString().ifBlank { "Не удалось получить сведения о физических сетях." },
                    generation,
                )
            } catch (error: Exception) {
                KszEventLog.record(this, "network_diagnostics_failed", "ERROR",
                    mapOf("reason" to error.javaClass.simpleName, "generation" to generation.toString()))
                setConnectionIndicator(KszTheme.statusError, "Диагностика завершилась ошибкой")
                val kind = when (error) {
                    is SocketTimeoutException -> OperationFailureKind.TIMEOUT
                    is UnknownHostException -> OperationFailureKind.OFFLINE
                    is ConnectException -> OperationFailureKind.SERVICE_UNAVAILABLE
                    is SecurityException -> OperationFailureKind.INTEGRITY
                    else -> OperationFailureKind.INTERNAL
                }
                finishDiagnosticsFailure(
                    generation,
                    kind,
                    when (kind) {
                        OperationFailureKind.TIMEOUT -> "Истекло время ожидания сетевой проверки. Можно повторить."
                        OperationFailureKind.OFFLINE -> "Не удалось определить доступную сеть. Проверь подключение и повтори."
                        OperationFailureKind.SERVICE_UNAVAILABLE -> "Сетевая служба или удалённый узел не отвечает. Повтори позже."
                        OperationFailureKind.INTEGRITY -> "Android не разрешил выполнить сетевую проверку. Проверь разрешения."
                        else -> "Не удалось завершить диагностику. Открой журнал событий для безопасной технической причины."
                    },
                )
            }
        }
    }

    private fun finishDiagnosticsFailure(
        generation: Long,
        kind: OperationFailureKind,
        message: String,
    ) {
        runOnUiThread {
            if (activityDestroyed || !diagnosticsState.acceptsCallback(generation)) return@runOnUiThread
            diagnosticsState = diagnosticsState.fail(
                kind = kind,
                safeMessageKey = "network_diagnostics.${kind.name.lowercase()}",
                canRetry = kind in setOf(
                    OperationFailureKind.OFFLINE,
                    OperationFailureKind.SERVICE_UNAVAILABLE,
                    OperationFailureKind.TIMEOUT,
                    OperationFailureKind.INTERNAL,
                ),
                nowEpochMs = System.currentTimeMillis(),
            )
            output.text = buildString {
                append("⚠ ").append(message)
                diagnosticsState.lastSuccessAtEpochMs?.let { lastSuccess ->
                    append("\\n\\nПоследний успешный отчёт сохранён: ")
                    append(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                        .format(java.util.Date(lastSuccess)))
                    append(". Он может быть устаревшим.")
                    if (latestReport.isNotBlank()) append("\\n\\n").append(visibleReport(latestReport))
                } ?: append("\\n\\nПредыдущего успешного отчёта пока нет.")
            }
            runButton.isEnabled = true
            runButton.text = if (diagnosticsState.retryable) "Повторить диагностику" else "Запустить диагностику"
        }
    }


    private fun appendFamilyReport(
        report: StringBuilder,
        title: String,
        items: List<NetworkHostDiagnostic>,
        expectedHosts: Int,
    ) {
        report.append("\n").append(title)
            .append(" — DNS ").append(items.count { it.dns.success }).append("/").append(expectedHosts)
            .append("; TCP ").append(items.count { it.tcp.success }).append("/").append(expectedHosts)
            .append("; TLS ").append(items.count { it.tls.success }).append("/").append(expectedHosts)
        items.forEach { item ->
            report.append("\n  ").append(item.host)
                .append(": DNS ").append(item.dns.detail)
                .append(" (").append(item.dns.elapsedMillis?.let { "${it}ms" } ?: "—").append(")")
                .append("; TCP ").append(item.tcp.detail)
                .append(" (").append(item.tcp.elapsedMillis?.let { "${it}ms" } ?: "—")
                .append("; ").append(item.tcpAttempts).append(" попыток)")
                .append("; TLS ").append(item.tls.detail)
                .append(" (").append(item.tls.elapsedMillis?.let { "${it}ms" } ?: "—").append(")")
            if (!item.tlsVersion.isNullOrBlank()) report.append("; ").append(item.tlsVersion)
            val failedStage = item.failedStage
            if (failedStage != null) report.append("; ПЕРВЫЙ СБОЙ: ").append(failedStage.name)
        }
        report.append("\n")
    }

    private fun setConnectionIndicator(color: Int, message: String) {
        runOnUiThread {
            if (::connectionLight.isInitialized) connectionLight.setTextColor(color)
            if (::connectionHealth.isInitialized) connectionHealth.text = message
        }
    }

    private fun publish(value: String, generation: Long) {
        runOnUiThread {
            if (activityDestroyed || !diagnosticsState.acceptsCallback(generation)) return@runOnUiThread
            diagnosticsState = diagnosticsState.succeed(value, System.currentTimeMillis())
            val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
                .format(java.util.Date())
            latestReport = buildString {
                append("KOTESTRATEGYZ — NETWORK LAB\n")
                append("Время формирования: ").append(timestamp).append("\n")
                append("Устройство: ").append(android.os.Build.MANUFACTURER).append(" ")
                    .append(android.os.Build.MODEL).append("\n")
                append("Android: ").append(android.os.Build.VERSION.RELEASE)
                    .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
                append("========================================\n")
                append(value)
                append("\n========================================\n")
                append("Секреты MTProto и приватные ключи в отчёт не включаются.\n")
            }
            KszEventLog.writeLatestReport(this, latestReport)
            output.text = "✓ Диагностика завершена. Отчёт обновлён.\n\n" + visibleReport(value)
            runButton.isEnabled = true
            runButton.text = "Повторить диагностику"
        }
    }

    /**
     * Keep the on-screen TextView bounded on low-memory devices. The complete
     * report remains in latestReport and in the atomic export snapshot.
     */
    private fun visibleReport(value: String): String {
        if (value.length <= MAX_VISIBLE_REPORT_CHARS) return value
        val omitted = value.length - MAX_VISIBLE_REPORT_CHARS
        return "[Показана последняя часть отчёта; скрыто символов: $omitted. Полный отчёт доступен через экспорт .txt.]\n\n" +
            value.takeLast(MAX_VISIBLE_REPORT_CHARS)
    }

    private fun copyLog() {
        val report = buildExportText()
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("KoteStrategyZ Network Lab", report))
        Toast.makeText(this, "Лог скопирован", Toast.LENGTH_SHORT).show()
    }

    private fun showEventHistory() {
        val history = KszEventLog.read(this).takeLast(24_000).ifBlank { "Журнал пока пуст. События появятся после запуска VPN и диагностики." }
        AlertDialog.Builder(this)
            .setTitle("Постоянный журнал событий")
            .setMessage(history)
            .setPositiveButton("Скопировать") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("KSZ event log", history))
                Toast.makeText(this, "Журнал скопирован", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Очистить") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Очистить журнал событий?")
                    .setMessage("Будут удалены записи журнала и последний сохранённый отчёт диагностики. Настройки и VPN-конфигурации останутся без изменений.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Очистить") { _, _ ->
                        val journalCleared = KszEventLog.clear(this)
                        val reportCleared = KszEventLog.clearLatestReport(this)
                        if (journalCleared && reportCleared) {
                            latestReport = ""
                            output.text = "Журнал событий и последний отчёт диагностики очищены."
                        }
                        Toast.makeText(
                            this,
                            if (journalCleared && reportCleared) "Журнал и отчёт очищены"
                            else "Не удалось полностью очистить данные",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    .show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun buildExportText(): String = buildString {
        append("KOTESTRATEGYZ — NETWORK LAB / EVENT LOG\n")
        append("========================================\n")
        append("ПОСТОЯННЫЙ ЖУРНАЛ СОБЫТИЙ\n")
        append(KszEventLog.read(this@NetworkDiagnosticsActivity).ifBlank { "Журнал пока пуст.\n" })
        append("\nПОСЛЕДНИЙ ОТЧЁТ ДИАГНОСТИКИ\n")
        append("========================================\n")
        append(latestReport.ifBlank { "Диагностика ещё не запускалась.\n" })
        append("\nСекреты и содержимое VPN-конфигов не сохраняются в журнал.\n")
    }

    private fun saveLog() {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "KoteStrategyZ_NetworkLab_" + stamp + ".txt")
        }
        try {
            startActivityForResult(intent, createLogRequestCode)
        } catch (error: Exception) {
            Toast.makeText(this, "Не удалось открыть сохранение: " + error.javaClass.simpleName,
                Toast.LENGTH_LONG).show()
        }
    }

    private fun exportSettingsBackup() {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "KSZ_Settings_Backup_" + stamp + ".json")
        }
        runCatching { startActivityForResult(intent, exportBackupRequestCode) }
            .onFailure {
                Toast.makeText(this, "Не удалось открыть экспорт: ${it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
    }

    private fun importSettingsBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        runCatching { startActivityForResult(intent, importBackupRequestCode) }
            .onFailure {
                Toast.makeText(this, "Не удалось открыть импорт: ${it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
    }

    private fun readBackupPayload(uri: android.net.Uri): String {
        val result = StringBuilder()
        contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val buffer = CharArray(8192)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                require(result.length + count <= 1_048_576) { "BACKUP_TOO_LARGE" }
                result.append(buffer, 0, count)
            }
        } ?: throw IllegalStateException("Не удалось открыть файл резервной копии")
        return result.toString()
    }

    private fun confirmBackupImport(payload: String) {
        pendingBackupImport = payload
        AlertDialog.Builder(this)
            .setTitle("Восстановить настройки KSZ?")
            .setMessage(
                "Файл проверен по формату и версии перед записью. Импорт объединит совместимые несекретные настройки с текущими. " +
                    "VPN-конфиги, ключи и секреты MTProto не импортируются. Продолжить?"
            )
            .setPositiveButton("Восстановить") { _, _ ->
                val selected = pendingBackupImport
                pendingBackupImport = null
                if (selected == null) return@setPositiveButton
                runCatching { KszSettingsBackup.restore(this, selected) }
                    .onSuccess { count ->
                        KszEventLog.record(this, "settings_backup_import_ui_completed",
                            details = mapOf("settings_count" to count.toString()))
                        Toast.makeText(this, "Восстановлено настроек: $count. Перезапусти нужные функции для применения.",
                            Toast.LENGTH_LONG).show()
                    }
                    .onFailure { error ->
                        KszEventLog.record(this, "settings_backup_import_ui_failed", "WARN",
                            mapOf("reason" to error.javaClass.simpleName))
                        Toast.makeText(this, "Импорт отклонён: ${error.message ?: error.javaClass.simpleName}",
                            Toast.LENGTH_LONG).show()
                    }
            }
            .setNegativeButton("Отмена") { _, _ -> pendingBackupImport = null }
            .setOnCancelListener { pendingBackupImport = null }
            .show()
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            createLogRequestCode -> runCatching {
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                    it.write(buildExportText())
                } ?: throw IllegalStateException("Не удалось открыть файл")
            }.onSuccess {
                Toast.makeText(this, "Лог сохранён", Toast.LENGTH_SHORT).show()
            }.onFailure { error ->
                Toast.makeText(this, "Ошибка сохранения: " + error.javaClass.simpleName,
                    Toast.LENGTH_LONG).show()
            }
            exportBackupRequestCode -> runCatching {
                val payload = KszSettingsBackup.export(this)
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                    it.write(payload)
                } ?: throw IllegalStateException("Не удалось открыть файл")
            }.onSuccess {
                Toast.makeText(this, "Резервная копия настроек сохранена", Toast.LENGTH_LONG).show()
            }.onFailure { error ->
                Toast.makeText(this, "Ошибка экспорта: ${error.message ?: error.javaClass.simpleName}",
                    Toast.LENGTH_LONG).show()
            }
            importBackupRequestCode -> runCatching { readBackupPayload(uri) }
                .onSuccess(::confirmBackupImport)
                .onFailure { error ->
                    Toast.makeText(this, "Файл не принят: ${error.message ?: error.javaClass.simpleName}",
                        Toast.LENGTH_LONG).show()
                }
        }
    }


    private fun panelBackground(radiusDp: Int = 18) = GradientDrawable().apply {
        setColor(KszTheme.surfaceRaised)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), KszTheme.strokeSubtle)
    }

    private fun styleActionButton(button: Button, primary: Boolean = false) {
        button.minHeight = dp(48)
        button.minimumHeight = dp(48)
        button.setPadding(dp(14), dp(8), dp(14), dp(8))
        button.setTextColor(if (primary) KszTheme.ink else KszTheme.textSupport)
        button.background = GradientDrawable().apply {
            setColor(if (primary) KszTheme.accentCyanBright else KszTheme.surfaceBlue)
            cornerRadius = dp(14).toFloat()
            if (!primary) setStroke(dp(1), KszTheme.strokeSubtle)
        }
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onPause() {
        networkMonitor?.close()
        networkMonitor = null
        super.onPause()
    }

    override fun onDestroy() {
        activityDestroyed = true
        diagnosticsGeneration += 1
        networkMonitor?.close()
        networkMonitor = null
        executor.shutdownNow()
        super.onDestroy()
    }
}

package com.kotestrategyz.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.app.KeyguardManager
import android.content.pm.ApplicationInfo
import java.io.File
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.kotestrategyz.core.IpFamilyAutoController
import com.kotestrategyz.core.IpFamilyMode
import java.util.concurrent.Executors

/**
 * KSZ physical-network diagnostics. All probes are bound to a validated
 * non-VPN Android Network; the screen never tests through its own VPN TUN.
 */
class NetworkDiagnosticsActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView
    private lateinit var modeGroup: RadioGroup
    private lateinit var runButton: Button
    private var latestReport: String = ""
    private val createLogRequestCode = 7412
    private val settings by lazy {
        getSharedPreferences("ksz_network_settings", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 10, 20)
        window.navigationBarColor = Color.rgb(5, 10, 20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        root.addView(label("KOTESTRATEGYZ  /  NETWORK LAB", 11, Color.rgb(50, 216, 244), true))
        root.addView(label("Сеть и диагностика", 26, Color.WHITE, true).apply {
            setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(label(
            "DNS · TCP · TLS отдельно по IPv4 и IPv6. Проверки идут через физическую сеть; VPN-транспорт исключён.",
            14, Color.rgb(159, 178, 200), false
        ))

        root.addView(label("РЕЖИМ IP-СЕМЕЙСТВА", 11, Color.rgb(255, 181, 71), true).apply {
            setPadding(0, dp(22), 0, dp(8))
        })
        modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modes = listOf(
            "auto_failover" to "Авто + переключение при сбое",
            "auto" to "Авто по задержке",
            "ipv4" to "Только IPv4",
            "ipv6" to "Только IPv6",
        )
        modes.forEach { (value, title) ->
            modeGroup.addView(RadioButton(this).apply {
                id = ViewGroup.generateViewId()
                tag = value
                text = title
                textSize = 14f
                setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(50, 216, 244))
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

        runButton = Button(this).apply {
            text = "Запустить диагностику"
            isAllCaps = false
            setTextColor(Color.rgb(7, 17, 31))
            setBackgroundColor(Color.rgb(50, 216, 244))
            setOnClickListener { runDiagnostics() }
        }
        root.addView(runButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(18) })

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

        val securityCenterButton = Button(this).apply {
            text = "Security Center"
            isAllCaps = false
            setOnClickListener { showSecurityCenter() }
        }
        root.addView(securityCenterButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ))

        output = label(
            "Выбери режим IP и запусти проверку. Telegram здесь проверяется через HTTPS API, не через MTProto.",
            13, Color.WHITE, false
        ).apply { setPadding(0, dp(20), 0, 0) }
        root.addView(output)
        latestReport = KszEventLog.readLatestReport(this)
        if (latestReport.isNotBlank()) {
            output.text = "Последний сохранённый отчёт (время формирования указано внутри):\n\n" + latestReport
        }
    }

    override fun onResume() {
        super.onResume()
        if (::modeGroup.isInitialized) {
            val current = settings.getString("ksz_ip_family_mode", "auto_failover")
            for (index in 0 until modeGroup.childCount) {
                val button = modeGroup.getChildAt(index) as? RadioButton ?: continue
                button.isChecked = button.tag == current
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun runDiagnostics() {
        runButton.isEnabled = false
        runButton.text = "Проверяю…"
        KszEventLog.record(this, "network_diagnostics_started")
        latestReport = ""
        val startedAt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
            .format(java.util.Date())
        KszEventLog.writeLatestReport(this,
            "KOTESTRATEGYZ — NETWORK LAB\nВремя формирования: $startedAt\nСтатус: сбор нового отчёта выполняется. Предыдущий отчёт заменён.\n")
        output.text = "Ищу подтверждённые физические сети…"
        executor.execute {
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
                    publish("Нет подтверждённой физической сети с доступом в Интернет.")
                    return@execute
                }

                val mode = when (settings.getString("ksz_ip_family_mode", "auto_failover")) {
                    "auto" -> IpFamilyMode.AUTO
                    "ipv4" -> IpFamilyMode.IPV4_ONLY
                    "ipv6" -> IpFamilyMode.IPV6_ONLY
                    else -> IpFamilyMode.AUTO_FAILOVER
                }
                val hosts = listOf("www.youtube.com", "discord.com", "api.telegram.org")
                val report = StringBuilder()
                networks.forEachIndexed { index, network ->
                    val caps = connectivity.getNetworkCapabilities(network) ?: return@forEachIndexed
                    val snapshot = NetworkSnapshot.from(network, caps, connectivity.getLinkProperties(network))
                        ?: return@forEachIndexed
                    report.append("\nСЕТЬ ${index + 1}: ${snapshot.kind}")
                        .append("\nIPv4: ${snapshot.hasIpv4} · IPv6: ${snapshot.hasIpv6} · Android validated: ${snapshot.validated}\n")
                    val result = NetworkFamilyAutoProbe.probeServices(
                        network = network,
                        hosts = hosts,
                        controller = IpFamilyAutoController(),
                        mode = mode,
                        timeoutMillis = 2500,
                        minimumSuccessfulHosts = 2,
                    )
                    (result.ipv4 + result.ipv6).forEach { item ->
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
                                        "reason" to step.detail,
                                        "tcp_attempts" to item.tcpAttempts.toString(),
                                    ))
                            }
                    }
                    report.append("\nIPv4 — TCP ${result.ipv4.count { it.tcp.success }}/${hosts.size}; полный TLS ${result.ipv4.count { it.success }}/${hosts.size} узла")
                    result.ipv4.forEach { item ->
                        report.append("\n  ${item.host}: DNS ${item.dns.detail} ${item.dns.elapsedMillis ?: "—"}ms; TCP ${item.tcp.detail} ${item.tcp.elapsedMillis ?: "—"}ms (${item.tcpAttempts} попыток); TLS ${item.tls.detail} ${item.tls.elapsedMillis ?: "—"}ms ${item.tlsVersion ?: ""}")
                        report.append("\n    IPv4-адреса: ${item.resolvedAddresses.joinToString(", ").ifBlank { "нет" }}; первый отказ: ${item.failedStage ?: "нет"}")
                        if (item.otherFamilyAddresses.isNotEmpty()) {
                            report.append("\n    DNS-ответы другого семейства: ${item.otherFamilyAddresses.joinToString(", ")}")
                        }
                    }
                    report.append("\nIPv6 — TCP ${result.ipv6.count { it.tcp.success }}/${hosts.size}; полный TLS ${result.ipv6.count { it.success }}/${hosts.size} узла")
                    result.ipv6.forEach { item ->
                        report.append("\n  ${item.host}: DNS ${item.dns.detail} ${item.dns.elapsedMillis ?: "—"}ms; TCP ${item.tcp.detail} ${item.tcp.elapsedMillis ?: "—"}ms (${item.tcpAttempts} попыток); TLS ${item.tls.detail}")
                        report.append("\n    IPv6-адреса: ${item.resolvedAddresses.joinToString(", ").ifBlank { "нет" }}; первый отказ: ${item.failedStage ?: "нет"}")
                        if (item.otherFamilyAddresses.isNotEmpty()) {
                            report.append("\n    DNS-ответы другого семейства: ${item.otherFamilyAddresses.joinToString(", ")}")
                        }
                    }
                    report.append("\nРекомендация: ${result.decision.selected ?: "нет доступного семейства"}")
                        .append(" · критерий доступности: TCP · ${result.decision.reason}\n")
                }
                KszEventLog.record(this, "network_diagnostics_completed")
                publish(report.toString().ifBlank { "Не удалось получить сведения о физических сетях." })
            } catch (error: Exception) {
                KszEventLog.record(this, "network_diagnostics_failed", "ERROR", mapOf("reason" to error.javaClass.simpleName))
                publish("Ошибка диагностики: ${error.javaClass.simpleName}: ${error.message}")
            }
        }
    }

    private fun publish(value: String) {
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
        runOnUiThread {
            output.text = value
            runButton.isEnabled = true
            runButton.text = "Повторить диагностику"
        }
    }

    /**
     * Reports observable security posture only. A green local check is not treated as
     * proof of packet-level DNS leak protection or AWG split-routing enforcement.
     */
    private fun showSecurityCenter() {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val vpnAuthorized = VpnService.prepare(this) == null
        val awgRunning = AmneziaWgController.isTunnelUp()
        val deviceLock = keyguard?.isDeviceSecure == true
        val releaseBuild = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0
        val eventLog = File(filesDir, "ksz-events.log")
        val logBytes = eventLog.takeIf { it.isFile }?.length() ?: 0L
        val logBounded = logBytes <= 128L * 1024L
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(applicationContext)
        val mtState = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
        val mtRunning = prefs.getBoolean("ksz_mtproto_proxy_running", false)
        val appSplitPolicy = AwgAppSplitRouting.load(this)
        val appSplitStatus = appSplitPolicy?.let { policy ->
            when (policy.mode) {
                AwgAppSplitRouting.Mode.INCLUDE_ONLY -> "include-only: ${policy.packages.size} apps configured (not device-verified)"
                AwgAppSplitRouting.Mode.EXCLUDE_SELECTED -> "exclude-selected: ${policy.packages.size} apps configured (not device-verified)"
            }
        } ?: "not configured"
        val dnsProviderStatus = AwgDnsProviderPolicy.selectedProviderId(this) ?: "profile default"
        val lines = listOf(
            "VPN permission: " + if (vpnAuthorized) "granted" else "not granted",
            "AmneziaWG tunnel: " + if (awgRunning) "running" else "stopped",
            "Device screen lock: " + if (deviceLock) "configured" else "not configured",
            "Application build: " + if (releaseBuild) "non-debuggable" else "DEBUGGABLE",
            "Persistent event log: ${logBytes} / 131072 bytes " + if (logBounded) "(within limit)" else "(OVER LIMIT)",
            "MTProto relay: ${mtState}" + if (mtRunning) " (running flag set)" else " (not running)",
            "",
            "DNS provider: ${dnsProviderStatus} (reachability not verified)",
            "DNS leak protection: NOT VERIFIED — packet-path enforcement and packet-capture proof are still required.",
            "AWG app split routing: ${appSplitStatus}",
            "AWG domain/service split routing: NOT VERIFIED — per-domain routing inside AWG TUN is still separate work.",
        )
        AlertDialog.Builder(this)
            .setTitle("KSZ · Security Center")
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("Закрыть", null)
            .show()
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

    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != createLogRequestCode || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(buildExportText())
            } ?: throw IllegalStateException("Не удалось открыть файл")
            Toast.makeText(this, "Лог сохранён", Toast.LENGTH_SHORT).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Ошибка сохранения: " + error.javaClass.simpleName,
                Toast.LENGTH_LONG).show()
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

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}

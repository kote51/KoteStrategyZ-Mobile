package com.kotestrategyz.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.widget.Toast
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.kotestrategyz.core.IpFamilyAutoController
import com.kotestrategyz.core.IpFamilyMode
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
    private lateinit var tlsButton: Button
    private var latestReport: String = ""
    private val createLogRequestCode = 7412
    private val createBackupRequestCode = 7413
    private val restoreBackupRequestCode = 7414
    private val settings by lazy {
        getSharedPreferences("ksz_network_settings", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 10, 20)
        window.navigationBarColor = Color.rgb(5, 10, 20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        root.addView(label("KOTESTRATEGYZ  /  NETWORK LAB", 11, Color.rgb(50, 216, 244), true))
        root.addView(label("Сеть и диагностика", 22, Color.WHITE, true).apply {
            setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(label(
            "DNS · TCP · TLS отдельно по IPv4 и IPv6. Проверки идут через физическую сеть; VPN-транспорт исключён.",
            14, Color.rgb(159, 178, 200), false
        ))

        root.addView(label("РЕЖИМ IP-СЕМЕЙСТВА", 11, Color.rgb(255, 181, 71), true).apply {
            setPadding(0, dp(15), 0, dp(6))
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

        runButton = actionButton("Запустить диагностику", primary = true) { runDiagnostics() }
        root.addView(runButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ).apply { topMargin = dp(18) })

        tlsButton = actionButton("TLS Telegram через AmneziaWG") { runTelegramTlsMatrix() }
        root.addView(tlsButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(8) })

        val logActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val copyLogButton = actionButton("Скопировать лог") { copyLog() }
        val saveLogButton = actionButton("Сохранить .txt") { saveLog() }
        val historyButton = actionButton("Журнал событий") { showEventHistory() }
        logActions.addView(copyLogButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        logActions.addView(saveLogButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })
        root.addView(logActions)
        root.addView(historyButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        root.addView(label("ИНСТРУМЕНТЫ ПРИЛОЖЕНИЯ", 10, Color.rgb(140, 168, 194), true).apply {
            setPadding(0, dp(18), 0, dp(7))
        })
        root.addView(actionButton("Проверить новую версию", primary = true) { checkForUpdates() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        val backupActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        backupActions.addView(actionButton("Бэкап настроек") { createSettingsBackup() },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(4) })
        backupActions.addView(actionButton("Восстановить") { restoreSettingsBackup() },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(4) })
        root.addView(backupActions)
        root.addView(actionButton("Сбросить к заводским") { confirmFactoryReset() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(6) })
        root.addView(actionButton("Генератор конфигов AmneziaWG") { openAwgGenerator() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(6) })
        root.addView(actionButton("Проверить ресурсы приложения") { measureAppResources() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(6) })

        output = label(
            "Выбери режим IP и запусти проверку. Telegram здесь проверяется через HTTPS API, не через MTProto.",
            13, Color.WHITE, false
        ).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(13, 29, 49))
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), Color.rgb(35, 65, 91))
            }
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        root.addView(output, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2).apply {
            topMargin = dp(12)
        })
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
        tlsButton.isEnabled = false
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
                                    ))
                            }
                    }
                    report.append("\nIPv4 — TCP ${result.ipv4.count { it.tcp.success }}/${hosts.size}; полный TLS ${result.ipv4.count { it.success }}/${hosts.size} узла")
                    result.ipv4.forEach { item ->
                        report.append("\n  ${item.host}: DNS ${item.dns.detail} ${item.dns.elapsedMillis ?: "—"}ms; TCP ${item.tcp.detail} ${item.tcp.elapsedMillis ?: "—"}ms; TLS ${item.tls.detail} ${item.tls.elapsedMillis ?: "—"}ms ${item.tlsVersion ?: ""}")
                    }
                    report.append("\nIPv6 — TCP ${result.ipv6.count { it.tcp.success }}/${hosts.size}; полный TLS ${result.ipv6.count { it.success }}/${hosts.size} узла")
                    result.ipv6.forEach { item ->
                        report.append("\n  ${item.host}: DNS ${item.dns.detail}; TCP ${item.tcp.detail}; TLS ${item.tls.detail}")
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

    private fun runTelegramTlsMatrix() {
        if (!AmneziaWgController.isRunning()) {
            output.text = "Для TLS-диагностики Telegram сначала подключи AmneziaWG."
            Toast.makeText(this, "AmneziaWG не подключён", Toast.LENGTH_SHORT).show()
            return
        }
        val previousReport = latestReport.ifBlank { KszEventLog.readLatestReport(this) }
        runButton.isEnabled = false
        tlsButton.isEnabled = false
        tlsButton.text = "Проверяю TLS…"
        output.text = "Проверяю Telegram WSS, TLS и альтернативные адреса через AWG. Это может занять до минуты."
        KszEventLog.record(this, "diagnostics_tls_matrix_started")
        executor.execute {
            val results = runCatching { TelegramTlsMatrixProbe.run(applicationContext) }
                .getOrElse { listOf("Ошибка TLS-диагностики: ${it.javaClass.simpleName}: ${it.message ?: "без подробностей"}") }
            val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
                .format(java.util.Date())
            val section = buildString {
                append("TELEGRAM TLS / WSS ЧЕРЕЗ AMNEZIAWG\n")
                append("Время: ").append(timestamp).append("\n")
                results.forEach { append(it).append("\n") }
            }
            val updatedReport = buildString {
                if (previousReport.isNotBlank()) {
                    append(previousReport.trimEnd()).append("\n\n")
                } else {
                    append("KOTESTRATEGYZ — NETWORK LAB\n")
                }
                append(section)
            }
            KszEventLog.record(this, "diagnostics_tls_matrix_completed", details = mapOf(
                "result" to if (results.any { it.contains("FAIL") }) "completed_with_failures" else "completed"
            ))
            KszEventLog.writeLatestReport(this, updatedReport)
            runOnUiThread {
                latestReport = updatedReport
                output.text = section
                tlsButton.isEnabled = true
                tlsButton.text = "Повторить TLS-диагностику Telegram"
                runButton.isEnabled = true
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
            tlsButton.isEnabled = true
            runButton.text = "Повторить диагностику"
        }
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
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            when (requestCode) {
                createLogRequestCode -> {
                    contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                        it.write(buildExportText())
                    } ?: throw IllegalStateException("Не удалось открыть файл")
                    Toast.makeText(this, "Лог сохранён", Toast.LENGTH_SHORT).show()
                }
                createBackupRequestCode -> {
                    contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                        it.write(buildSettingsBackup())
                    } ?: throw IllegalStateException("Не удалось создать файл резервной копии")
                    Toast.makeText(this, "Резервная копия настроек сохранена", Toast.LENGTH_SHORT).show()
                }
                restoreBackupRequestCode -> {
                    val backup = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("Не удалось прочитать файл")
                    applySettingsBackup(backup)
                }
                else -> return
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Ошибка: " + (error.message ?: error.javaClass.simpleName),
                Toast.LENGTH_LONG).show()
        }
    }

    private fun actionButton(
        caption: String,
        primary: Boolean = false,
        onClick: () -> Unit,
    ) = Button(this).apply {
        text = caption
        isAllCaps = false
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (primary) Color.rgb(5, 17, 31) else Color.rgb(220, 235, 248))
        minHeight = dp(42)
        minimumHeight = dp(42)
        stateListAnimator = null
        background = GradientDrawable().apply {
            setColor(if (primary) Color.rgb(50, 216, 244) else Color.rgb(19, 42, 65))
            cornerRadius = dp(13).toFloat()
            if (!primary) setStroke(dp(1), Color.rgb(49, 81, 107))
        }
        setPadding(dp(10), 0, dp(10), 0)
        setOnClickListener { onClick() }
    }

    private fun checkForUpdates() {
        output.text = "Проверяю GitHub Releases…"
        KszEventLog.record(this, "app_update_check_started")
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("https://api.github.com/repos/kote51/KoteStrategyZ-Mobile/releases/latest")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "KSZ-Android")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                val statusCode = connection.responseCode
                if (statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
                    runOnUiThread {
                        output.text = "Публичный релиз пока не опубликован. APK можно будет скачать со страницы GitHub Releases."
                        AlertDialog.Builder(this)
                            .setTitle("Релиз не найден")
                            .setMessage("Релиз не найден или репозиторий закрыт. Для закрытого репозитория GitHub потребует авторизацию; открой страницу релизов вручную.")
                            .setPositiveButton("Открыть GitHub") { _, _ -> openExternalUrl("https://github.com/kote51/KoteStrategyZ-Mobile/releases") }
                            .setNegativeButton("ОК", null)
                            .show()
                    }
                    KszEventLog.record(this, "app_update_check_no_release", "WARN")
                    return@execute
                }
                if (statusCode !in 200..299) throw IllegalStateException("GitHub HTTP $statusCode")
                val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val release = JSONObject(payload)
                val tag = release.optString("tag_name", "").removePrefix("v")
                val current = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty().removePrefix("v")
                val page = release.optString("html_url", "https://github.com/kote51/KoteStrategyZ-Mobile/releases/latest")
                val assets = release.optJSONArray("assets") ?: JSONArray()
                var apkUrl: String? = null
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").takeIf { it.startsWith("https://") }
                        if (apkUrl != null) break
                    }
                }
                val newer = isVersionNewer(tag, current)
                val releaseApkUrl = apkUrl
                KszEventLog.record(this, "app_update_check_completed", details = mapOf(
                    "current" to current,
                    "latest" to tag,
                    "update_available" to newer.toString(),
                    "apk_available" to (apkUrl != null).toString(),
                ))
                runOnUiThread {
                    if (newer) {
                        output.text = "Доступна новая версия: $tag (установлена $current)."
                        AlertDialog.Builder(this)
                            .setTitle("Доступно обновление KSZ")
                            .setMessage(if (releaseApkUrl != null) "Новая версия $tag. APK опубликован в GitHub Releases." else "Новая версия $tag найдена, но APK в релизе не приложен.")
                            .setPositiveButton(if (releaseApkUrl != null) "Скачать APK" else "Открыть релиз") { _, _ -> openExternalUrl(releaseApkUrl ?: page) }
                            .setNeutralButton("Страница релиза") { _, _ -> openExternalUrl(page) }
                            .setNegativeButton("Позже", null)
                            .show()
                    } else {
                        output.text = "Установлена последняя опубликованная версия ($current)."
                        Toast.makeText(this, "Обновлений нет", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (error: Exception) {
                KszEventLog.record(this, "app_update_check_failed", "WARN", mapOf("reason" to error.javaClass.simpleName))
                runOnUiThread {
                    output.text = "Не удалось проверить обновление: ${error.javaClass.simpleName}. Можно открыть GitHub Releases вручную."
                    AlertDialog.Builder(this)
                        .setTitle("Проверка обновлений не удалась")
                        .setMessage("GitHub сейчас недоступен или нет соединения. Открой страницу релизов и проверь наличие новой версии.")
                        .setPositiveButton("Открыть GitHub") { _, _ -> openExternalUrl("https://github.com/kote51/KoteStrategyZ-Mobile/releases") }
                        .setNegativeButton("ОК", null)
                        .show()
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun isVersionNewer(latest: String, current: String): Boolean {
        fun parts(value: String) = Regex("\\d+").findAll(value).map { it.value.toIntOrNull() ?: 0 }.toList()
        val left = parts(latest)
        val right = parts(current)
        if (left.isEmpty()) return false
        for (index in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        // A stable release is newer than an alpha/beta build with the same numeric version.
        return current.contains('-') && !latest.contains('-')
    }

    private fun openExternalUrl(value: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) }
            .onFailure { Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_LONG).show() }
    }

    private fun createSettingsBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "KSZ_settings_backup.json")
        }
        startActivityForResult(intent, createBackupRequestCode)
    }

    private fun restoreSettingsBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, restoreBackupRequestCode)
    }

    private fun isSensitivePreference(key: String, value: Any? = null): Boolean {
        val normalized = key.lowercase()
        if (normalized == "byedpi_cmd_args") return true
        if (listOf("secret", "private", "token", "password", "mtproxy", "mtproto", "awg_config", "vpn_config", "credential", "identity").any(normalized::contains)) {
            return true
        }
        val text = value as? String ?: return false
        return Regex("(?i)(secret|private.?key|password|token)\\s*[:=]\\s*\\S+").containsMatchIn(text)
    }

    private fun encodePreferences(preferences: SharedPreferences): JSONObject {
        val result = JSONObject()
        preferences.all.forEach { (key, value) ->
            if (isSensitivePreference(key, value)) return@forEach
            val item = JSONObject()
            when (value) {
                is String -> item.put("type", "string").put("value", value)
                is Boolean -> item.put("type", "boolean").put("value", value)
                is Int -> item.put("type", "int").put("value", value)
                is Long -> item.put("type", "long").put("value", value)
                is Float -> item.put("type", "float").put("value", value.toDouble())
                is Set<*> -> item.put("type", "string_set").put("value", JSONArray(value.filterIsInstance<String>()))
                else -> return@forEach
            }
            result.put(key, item)
        }
        return result
    }

    private fun buildSettingsBackup(): String {
        val root = JSONObject()
            .put("format", "ksz-settings-backup")
            .put("format_version", 1)
            .put("app_version", packageManager.getPackageInfo(packageName, 0).versionName.orEmpty())
            .put("created_at", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).format(java.util.Date()))
            .put("preferences", JSONObject()
                .put("default", encodePreferences(PreferenceManager.getDefaultSharedPreferences(this)))
                .put("network", encodePreferences(settings)))
        return root.toString(2)
    }

    private fun isAllowedBackupKey(key: String): Boolean {
        return key in setOf(
            "app_theme", "byedpi_mode", "dns_ip", "ipv6_enable",
            "byedpi_enable_cmd_settings", "ksz_ip_family_mode",
        ) || key.startsWith("byedpi_")
    }

    private fun restorePreferenceObject(source: JSONObject, target: SharedPreferences): Int {
        val editor = target.edit()
        var restored = 0
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!isAllowedBackupKey(key) || isSensitivePreference(key)) continue
            val item = source.optJSONObject(key) ?: continue
            val value = item.opt("value")
            when (item.optString("type")) {
                "string" -> if (value is String && value.length <= 8_192 && value.none { it.code == 0 }) {
                    val valid = when (key) {
                        "app_theme" -> value in setOf("system", "light", "dark")
                        "byedpi_mode" -> value in setOf("vpn", "proxy")
                        "ksz_ip_family_mode" -> value in setOf("auto_failover", "auto", "ipv4", "ipv6")
                        "dns_ip" -> Regex("^[0-9a-fA-F:.]{1,45}$").matches(value)
                        else -> true
                    }
                    if (valid) { editor.putString(key, value); restored++ }
                }
                "boolean" -> if (value is Boolean) { editor.putBoolean(key, value); restored++ }
                "int" -> if (value is Number) { editor.putInt(key, value.toInt()); restored++ }
                "long" -> if (value is Number) { editor.putLong(key, value.toLong()); restored++ }
                "float" -> if (value is Number) { editor.putFloat(key, value.toFloat()); restored++ }
                "string_set" -> if (value is JSONArray) {
                    val set = buildSet { for (index in 0 until value.length()) value.optString(index).takeIf(String::isNotBlank)?.let(::add) }
                    editor.putStringSet(key, set)
                    restored++
                }
            }
        }
        check(editor.commit()) { "Не удалось записать настройки" }
        return restored
    }

    private fun applySettingsBackup(text: String) {
        require(text.length <= 512 * 1024) { "Файл резервной копии слишком большой" }
        val root = JSONObject(text)
        require(root.optString("format") == "ksz-settings-backup") { "Это не резервная копия KSZ" }
        require(root.optInt("format_version") == 1) { "Неподдерживаемая версия резервной копии" }
        val preferences = root.getJSONObject("preferences")
        val defaultCount = restorePreferenceObject(preferences.getJSONObject("default"), PreferenceManager.getDefaultSharedPreferences(this))
        val networkCount = restorePreferenceObject(preferences.getJSONObject("network"), settings)
        output.text = "Восстановлено настроек: $defaultCount основных и $networkCount сетевых. Секреты и VPN-конфиги не импортировались."
        KszEventLog.record(this, "settings_backup_restored", details = mapOf("default" to defaultCount.toString(), "network" to networkCount.toString()))
        Toast.makeText(this, "Настройки восстановлены", Toast.LENGTH_SHORT).show()
    }

    private fun confirmFactoryReset() {
        AlertDialog.Builder(this)
            .setTitle("Сбросить настройки KSZ?")
            .setMessage("Вернутся исходные настройки DPI и диагностики. VPN-конфиги, ключи, MTProxy-секреты и журнал событий не удаляются.")
            .setPositiveButton("Сбросить") { _, _ ->
                val defaults = PreferenceManager.getDefaultSharedPreferences(this)
                val editor = defaults.edit()
                defaults.all.forEach { (key, value) -> if (!isSensitivePreference(key, value)) editor.remove(key) }
                editor.apply()
                settings.edit().clear().putString("ksz_ip_family_mode", "auto_failover").apply()
                output.text = "Настройки сброшены к исходным значениям. Секреты и сохранённые VPN-конфиги сохранены."
                KszEventLog.record(this, "settings_factory_reset")
                Toast.makeText(this, "Настройки восстановлены по умолчанию", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun openAwgGenerator() {
        AlertDialog.Builder(this)
            .setTitle("Генератор AmneziaWG")
            .setMessage("Откроется внешний WARP-генератор. Выбери формат AWG, создай конфигурацию и скачай .conf. Затем вернись в KSZ → AmneziaWG → «Добавить конфиг». Файл проверяется перед подключением. Не отправляй конфиг посторонним: в нём есть приватный ключ.")
            .setPositiveButton("Открыть генератор") { _, _ ->
                openExternalUrl("https://warp-generation-config.github.io/")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun measureAppResources() {
        output.text = "Измеряю память и загрузку CPU процесса KSZ…"
        executor.execute {
            val cpuStart = Process.getElapsedCpuTime()
            val wallStart = SystemClock.elapsedRealtime()
            val pssKb = Debug.getPss()
            Thread.sleep(1_000)
            val cpuDelta = (Process.getElapsedCpuTime() - cpuStart).coerceAtLeast(0L)
            val wallDelta = (SystemClock.elapsedRealtime() - wallStart).coerceAtLeast(1L)
            val cpuPercent = (cpuDelta.toDouble() / wallDelta.toDouble() * 100.0).coerceIn(0.0, 100.0)
            val heapUsed = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024.0 * 1024.0)
            val result = String.format(
                java.util.Locale.US,
                "Память процесса: %.1f МиБ PSS\nJava heap: %.1f МиБ\nCPU процесса за 1 с: %.1f%%\n\nЭто замер памяти и CPU самого KSZ. Энергопотребление батареи Android не позволяет достоверно разделить между приложениями изнутри KSZ.",
                pssKb / 1024.0,
                heapUsed,
                cpuPercent,
            )
            KszEventLog.record(this, "app_resource_snapshot", details = mapOf(
                "pss_kb" to pssKb.toString(),
                "heap_mb" to String.format(java.util.Locale.US, "%.1f", heapUsed),
                "cpu_percent_1s" to String.format(java.util.Locale.US, "%.1f", cpuPercent),
            ))
            runOnUiThread { output.text = result }
        }
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}

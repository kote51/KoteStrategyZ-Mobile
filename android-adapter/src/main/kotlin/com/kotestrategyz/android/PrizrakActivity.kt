package com.kotestrategyz.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** Experimental Prizrak profile and subscription screen. */
class PrizrakActivity : Activity() {
    private lateinit var profileStatus: TextView
    private lateinit var subscriptionUrl: EditText
    private lateinit var subscriptionButton: Button
    private val preferences by lazy { getSharedPreferences(PREFERENCES, MODE_PRIVATE) }
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusRefresh = object : Runnable {
        override fun run() {
            if (::profileStatus.isInitialized) refreshProfileStatus()
            statusHandler.postDelayed(this, 750L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::profileStatus.isInitialized) refreshProfileStatus()
        statusHandler.removeCallbacks(statusRefresh)
        statusHandler.post(statusRefresh)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusRefresh)
        super.onPause()
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(dp(22), dp(28), dp(22), dp(24))
            setBackgroundColor(0xFF07111F.toInt())
        }
        root.addView(TextView(this).apply {
            text = "PRIZRAK CORE"
            textSize = 25f
            setTextColor(0xFF42D9F5.toInt())
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Подписка Prizrak Box · Mihomo / Clash YAML и JSON"
            textSize = 14f
            setTextColor(0xFF9FB2C8.toInt())
            setPadding(0, dp(8), 0, dp(18))
        }, matchWrap())
        subscriptionUrl = EditText(this).apply {
            hint = "https://… ссылка на подписку"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(preferences.getString(KEY_SUBSCRIPTION_URL, ""))
            setTextColor(0xFFF4F8FC.toInt())
            setHintTextColor(0xFF8294A8.toInt())
        }
        root.addView(subscriptionUrl, matchWrap())
        subscriptionButton = Button(this).apply {
            text = "Загрузить / обновить подписку"
            isAllCaps = false
            setOnClickListener { downloadSubscription() }
        }
        root.addView(subscriptionButton, buttonParams())
        profileStatus = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFF4F8FC.toInt())
            setPadding(0, dp(8), 0, dp(18))
        }
        root.addView(profileStatus, matchWrap())
        addButton(root, "Импортировать профиль из файла") { chooseConfig() }
        addButton(root, "Запустить Prizrak") { requestVpnPermissionAndStart() }
        addButton(root, "Серверы подписки · выбрать узел") { showProxyGroups() }
        addButton(root, "Остановить Prizrak") { stopPrizrak() }
        root.addView(TextView(this).apply {
            text = "Поддерживается конфигурация Mihomo / Clash YAML и JSON. Ссылки должны открываться по HTTPS. GeoIP/GeoSite-источники, указанные в конфигурации, обрабатывает сам Core. Совместимость конкретной подписки подтверждается только после разбора Core."
            textSize = 12f
            setTextColor(0xFFFFB547.toInt())
            setPadding(0, dp(18), 0, 0)
        }, matchWrap())
        setContentView(root)
        refreshProfileStatus()
    }

    private fun addButton(root: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
        }
        root.addView(button, buttonParams())
    }

    private fun buttonParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
    ).apply { bottomMargin = dp(10) }

    private fun chooseConfig() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQUEST_CONFIG)
    }

    @Deprecated("Kept compatible with the pinned Android source baseline.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CONFIG && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            runCatching { readAndStoreConfig(uri) }
                .onSuccess {
                    refreshProfileStatus()
                    Toast.makeText(this, "Профиль сохранён", Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(this, "Не удалось импортировать профиль: " + (it.message ?: "ошибка файла"), Toast.LENGTH_LONG).show()
                }
        } else if (requestCode == REQUEST_VPN_PERMISSION && resultCode == RESULT_OK) {
            startPrizrak()
        }
    }

    private fun readAndStoreConfig(uri: Uri) {
        val input = contentResolver.openInputStream(uri) ?: error("Файл недоступен")
        val bytes = input.use { readBounded(it, MAX_CONFIG_BYTES) }
        val config = validateConfig(bytes)
        check(preferences.edit()
            .putString(KEY_CONFIG, config)
            .putString(KEY_NAME, uri.lastPathSegment?.substringAfterLast('/')?.take(64)?.takeIf { it.isNotBlank() } ?: "Локальный профиль")
            .remove(KEY_SUBSCRIPTION_URL)
            .commit()) { "Не удалось сохранить профиль" }
        subscriptionUrl.setText("")
    }

    private fun downloadSubscription() {
        val source = subscriptionUrl.text.toString().trim()
        if (source.isEmpty()) {
            Toast.makeText(this, "Вставь HTTPS-ссылку на подписку", Toast.LENGTH_SHORT).show()
            return
        }
        subscriptionButton.isEnabled = false
        subscriptionButton.text = "Загружаю подписку…"
        Thread {
            val result = runCatching {
                val config = downloadHttpsConfig(source)
                check(preferences.edit()
                    .putString(KEY_CONFIG, config)
                    .putString(KEY_NAME, "Подписка Prizrak Box")
                    .putString(KEY_SUBSCRIPTION_URL, source)
                    .commit()) { "Не удалось сохранить подписку" }
                KszEventLog.record(this, "prizrak_subscription_saved", details = mapOf(
                    "service" to "PrizrakSubscription", "result" to "saved",
                    "config_bytes" to config.toByteArray(Charsets.UTF_8).size.toString()
                ))
            }.onFailure { failure ->
                KszEventLog.record(this, "prizrak_subscription_failed", "ERROR", mapOf(
                    "service" to "PrizrakSubscription", "error_type" to failure.javaClass.simpleName,
                    "stage" to "download_validate_or_save"
                ))
            }
            runOnUiThread {
                subscriptionButton.isEnabled = true
                subscriptionButton.text = "Загрузить / обновить подписку"
                result.onSuccess {
                    refreshProfileStatus()
                    Toast.makeText(this, "Подписка загружена и сохранена", Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(this, "Ошибка подписки: " + (it.message ?: "загрузка не удалась"), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun downloadHttpsConfig(source: String): String {
        var current = URL(source)
        repeat(MAX_REDIRECTS + 1) { redirect ->
            require(current.protocol.equals("https", ignoreCase = true) &&
                !current.host.isNullOrBlank() && current.userInfo == null) {
                "Разрешены только HTTPS-ссылки без userinfo"
            }
            val connection = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/yaml, text/yaml, application/json, text/plain, */*")
                setRequestProperty("User-Agent", "prizrak-box/1.0")
            }
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    require(redirect < MAX_REDIRECTS) { "Слишком много перенаправлений" }
                    val location = connection.getHeaderField("Location")
                        ?: error("Сервер вернул перенаправление без Location")
                    current = URL(current, location)
                    require(current.protocol.equals("https", ignoreCase = true)) {
                        "Перенаправление на незащищённый HTTP запрещено"
                    }
                } else {
                    require(status == HttpURLConnection.HTTP_OK) { "HTTP $status" }
                    require(connection.getHeaderField("Prizrak-Routing").isNullOrBlank() &&
                        connection.getHeaderField("Prizrak-Routing-Override").isNullOrBlank()) {
                        "Подписка требует сборки Prizrak-Box routing template; эта часть совместимости ещё не подключена"
                    }
                    val bytes = connection.inputStream.use { readBounded(it, MAX_CONFIG_BYTES) }
                    return validateConfig(bytes)
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Не удалось загрузить подписку")
    }

    private fun validateConfig(bytes: ByteArray): String {
        require(bytes.isNotEmpty()) { "Пустая конфигурация" }
        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF").trim()
        require(text.isNotEmpty()) { "Пустая конфигурация" }
        require('\u0000' !in text) { "Файл не похож на текстовую конфигурацию" }
        val lower = text.take(4096).lowercase()
        require(!lower.contains("<html") && !lower.startsWith("<!doctype")) {
            "Сервер вернул HTML вместо конфигурации"
        }
        val firstLine = text.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
        if (firstLine.startsWith("[Interface]", ignoreCase = true)) {
            error("Получен WireGuard/Amnezia .conf; сейчас нужен готовый Mihomo/Clash YAML или JSON")
        }
        if (Regex("(?i)^(vless|vmess|trojan|ss|hysteria2|hy2|tuic|vpn)://").containsMatchIn(firstLine)) {
            error("Получена подписка из отдельных ключей. Импорт ключей и сборка шаблона Prizrak-Box ещё не подключены; нужен готовый Mihomo/Clash YAML")
        }
        val lowerBody = text.lowercase()
        require(!lowerBody.contains("prizrak-routing:")) {
            "В подписке есть prizrak-routing; сборка routing/template ещё не поддерживается"
        }
        val looksLikeJson = text.startsWith("{")
        val looksLikeYaml = Regex("(?m)^\\s*(proxies|proxy-groups|proxy-providers|rules|rule-providers|mixed-port|tun|dns|port|socks-port)\\s*:")
            .containsMatchIn(text)
        require(looksLikeJson || looksLikeYaml) {
            "Ответ не похож на готовую конфигурацию Mihomo/Clash YAML или JSON"
        }
        return text
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Размер профиля превышает 2 MiB" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun requestVpnPermissionAndStart() {
        if (preferences.getString(KEY_CONFIG, null).isNullOrBlank()) {
            Toast.makeText(this, "Сначала загрузи подписку или импортируй профиль", Toast.LENGTH_SHORT).show()
            return
        }
        val consent = VpnService.prepare(this)
        if (consent != null) startActivityForResult(consent, REQUEST_VPN_PERMISSION)
        else startPrizrak()
    }

    private fun startPrizrak() {
        val config = preferences.getString(KEY_CONFIG, null)
        if (config.isNullOrBlank()) {
            Toast.makeText(this, "Сначала загрузи подписку или импортируй профиль", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, PrizrakVpnService::class.java).apply {
            action = PrizrakVpnService.ACTION_START
            putExtra(PrizrakVpnService.EXTRA_CONFIG_JSON, config)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            Toast.makeText(this, "Команда запуска Prizrak отправлена", Toast.LENGTH_SHORT).show()
        } catch (failure: Exception) {
            Toast.makeText(this, "Запуск не удался: " + (failure.message ?: "ошибка"), Toast.LENGTH_LONG).show()
        }
    }

    private fun showProxyGroups() {
        requestProxyControl(PrizrakControlService.MSG_GET_PROXY_GROUPS, null, null) { data ->
            val error = data.getString("error")
            if (!error.isNullOrBlank()) {
                Toast.makeText(this, "Серверы недоступны: $error", Toast.LENGTH_LONG).show()
                return@requestProxyControl
            }
            val raw = data.getString("result").orEmpty()
            runCatching {
                val json = JSONObject(raw)
                check(!json.has("error")) { json.optString("error", "Core недоступен") }
                val groups = json.keys().asSequence().sorted().mapNotNull { name ->
                    val group = json.optJSONObject(name) ?: return@mapNotNull null
                    val nodes = group.optJSONArray("all") ?: return@mapNotNull null
                    val options = (0 until nodes.length()).mapNotNull { nodes.optString(it).takeIf(String::isNotBlank) }
                    if (options.isEmpty()) null else Triple(name, group.optString("now"), options)
                }.toList()
                check(groups.isNotEmpty()) { "В подписке нет доступных ручных групп прокси" }
                val labels = groups.map { (name, selected, nodes) ->
                    "$name · $selected · ${nodes.size} узл."
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Группы серверов")
                    .setItems(labels) { _, index ->
                        val (groupName, selected, nodes) = groups[index]
                        AlertDialog.Builder(this)
                            .setTitle("$groupName · текущий: $selected")
                            .setItems(nodes.toTypedArray()) { _, nodeIndex ->
                                val node = nodes[nodeIndex]
                                requestProxyControl(PrizrakControlService.MSG_SELECT_PROXY, groupName, node) { result ->
                                    val selectionError = result.getString("error")
                                    if (selectionError.isNullOrBlank()) {
                                        Toast.makeText(this, "Выбран сервер: $node", Toast.LENGTH_SHORT).show()
                                        refreshProfileStatus()
                                    } else {
                                        Toast.makeText(this, "Не удалось выбрать сервер: $selectionError", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            .setNegativeButton("Назад", null)
                            .show()
                    }
                    .setNegativeButton("Закрыть", null)
                    .show()
            }.onFailure {
                Toast.makeText(this, "Не удалось прочитать список серверов: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestProxyControl(
        command: Int,
        group: String?,
        node: String?,
        onResponse: (android.os.Bundle) -> Unit,
    ) {
        val serviceIntent = Intent(this, PrizrakControlService::class.java).apply {
            action = PrizrakControlService.ACTION_BIND_CONTROL
        }
        var bound = false
        lateinit var connection: ServiceConnection
        val reply = Messenger(Handler(Looper.getMainLooper()) { response ->
            if (bound) runCatching { unbindService(connection) }
            onResponse(response.data ?: android.os.Bundle())
            true
        })
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null) {
                    if (bound) runCatching { unbindService(this) }
                    Toast.makeText(this@PrizrakActivity, "Prizrak IPC binder недоступен", Toast.LENGTH_LONG).show()
                    return
                }
                val request = Message.obtain(null, command)
                request.replyTo = reply
                request.data = android.os.Bundle().apply {
                    if (group != null) putString("group", group)
                    if (node != null) putString("node", node)
                }
                try {
                    Messenger(binder).send(request)
                } catch (failure: RemoteException) {
                    if (bound) runCatching { unbindService(this) }
                    Toast.makeText(this@PrizrakActivity, "Связь с Prizrak Core потеряна: ${failure.message}", Toast.LENGTH_LONG).show()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (bound) runCatching { unbindService(this) }
            }
        }
        bound = try {
            bindService(serviceIntent, connection, BIND_AUTO_CREATE)
        } catch (_: Exception) {
            false
        }
        if (!bound) Toast.makeText(this, "Prizrak не запущен. Сначала запусти VPN.", Toast.LENGTH_LONG).show()
    }

    private fun stopPrizrak() {
        val intent = Intent(this, PrizrakVpnService::class.java).apply {
            action = PrizrakVpnService.ACTION_STOP
        }
        runCatching { startService(intent) }
            .onSuccess { Toast.makeText(this, "Команда остановки Prizrak отправлена", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(this, "Не удалось остановить Prizrak: " + it.message, Toast.LENGTH_LONG).show() }
    }

    private fun refreshProfileStatus() {
        val name = preferences.getString(KEY_NAME, null)
        profileStatus.text = if (name.isNullOrBlank()) {
            "Профиль не импортирован"
        } else {
            val source = if (preferences.getString(KEY_SUBSCRIPTION_URL, null).isNullOrBlank()) {
                "Источник: локальный файл"
            } else {
                "Источник: HTTPS-подписка (адрес скрыт)"
            }
            // SharedPreferences caches are process-local on Android. Prizrak runs in
            // :prizrak, so derive the live state from the cross-process event journal.
            val latestPrizrakEvent = KszEventLog.read(this).lineSequence()
                .map { it.substringAfter("] ", "") }
                .filter { it.startsWith("prizrak_") }
                .lastOrNull()
            val eventName = latestPrizrakEvent?.substringBefore(' ')?.trim()
            val storedStatus = preferences.getString("last_start_status", null)
            val startStatus = when (eventName) {
                "prizrak_core_started" -> "running"
                "prizrak_stopped", "prizrak_stop_requested" -> "stopped"
                "prizrak_start_failed", "prizrak_core_rejected_profile",
                "prizrak_underlay_failed", "prizrak_start_rejected" -> "failed"
                "prizrak_starting", "prizrak_start_requested", "prizrak_tun_established" -> "starting"
                else -> storedStatus
            }
            val eventCause = latestPrizrakEvent
                ?.substringAfter(" cause=", "")
                ?.takeIf { it.isNotBlank() && it != latestPrizrakEvent }
                ?.replace('_', ' ')
            val startError = if (startStatus == "failed") {
                eventCause ?: preferences.getString("last_start_error", null)
                    ?: eventName?.replace("prizrak_", "Prizrak: ")
            } else preferences.getString("last_start_error", null)
            val runtime = when (startStatus) {
                "starting" -> "\nСостояние VPN: запуск…"
                "running" -> "\nСостояние VPN: Core запущен (трафик ещё не проверен)"
                "failed" -> "\nСостояние VPN: ошибка запуска\nПричина: ${startError ?: "неизвестная ошибка"}"
                "stopped" -> "\nСостояние VPN: остановлен"
                else -> "\nСостояние Core: ещё не запускался"
            }
            "Сохранено: $name\n$source\nКонфигурация хранится в приватном хранилище приложения.$runtime"
        }
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFERENCES = "ksz_prizrak"
        private const val KEY_CONFIG = "config_json" // Kept to migrate existing local JSON profiles.
        private const val KEY_NAME = "config_name"
        private const val KEY_SUBSCRIPTION_URL = "subscription_url"
        private const val REQUEST_CONFIG = 7301
        private const val REQUEST_VPN_PERMISSION = 7302
        private const val MAX_CONFIG_BYTES = 2 shl 20
        private const val MAX_REDIRECTS = 3
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
    }
}

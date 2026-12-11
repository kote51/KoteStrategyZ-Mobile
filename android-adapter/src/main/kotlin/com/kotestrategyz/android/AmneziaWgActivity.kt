package com.kotestrategyz.android

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.Button
import androidx.appcompat.app.AlertDialog
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** KSZ screen for importing, securely saving and reusing a working AmneziaWG tunnel. */
class AmneziaWgActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var savedAction: Button
    private lateinit var importAction: Button
    private lateinit var telegramAction: Button
    private lateinit var tlsMatrixAction: Button
    private lateinit var appSplitAction: Button
    private lateinit var dnsProviderAction: Button
    private var pendingConfig: String? = null
    private var pendingConfigName: String = "AmneziaWG.conf"
    private var busy = false
    private var statusRefreshJob: Job? = null
    private var statusPinned = false
    private var tlsMatrixRunning = false

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            statusPinned = false
            readAndAuthorize(uri)
        } else {
            showStatus("Файл не выбран. Можно повторить импорт.")
        }
    }

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val config = pendingConfig
            val name = pendingConfigName
            pendingConfig = null
            if (config != null) connect(config, name)
            else showStatus("Конфигурация потеряна. Импортируй файл ещё раз.")
        } else {
            pendingConfig = null
            showStatus("Разрешение Android VPN не выдано")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "KSZ · AmneziaWG"
        window.statusBarColor = Color.rgb(5, 10, 20)
        window.navigationBarColor = Color.rgb(5, 10, 20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        val eyebrow = TextView(this).apply {
            text = "KOTESTRATEGYZ  /  VPN TUNNEL"
            textSize = 12f
            letterSpacing = 0.08f
            setTextColor(Color.rgb(50, 216, 244))
        }
        val headingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        val heading = TextView(this).apply {
            text = "AmneziaWG"
            textSize = 30f
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, dp(4))
        }
        val infoAction = Button(this).apply {
            text = "i"
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.rgb(50, 216, 244))
            minWidth = dp(44)
            minimumWidth = dp(44)
            minHeight = dp(44)
            minimumHeight = dp(44)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(15, 34, 55), dp(22), Color.rgb(57, 111, 143), dp(1))
            contentDescription = "Информация о связке AmneziaWG и Telegram"
            setOnClickListener { showTelegramInfo() }
        }
        headingRow.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        headingRow.addView(infoAction, LinearLayout.LayoutParams(dp(44), dp(44)))
        status = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.rgb(220, 232, 245))
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(22), dp(18), dp(22))
            background = roundedBackground(Color.rgb(13, 29, 49), dp(18), Color.rgb(35, 65, 91), dp(1))
            text = "Импортируй конфиг AmneziaWG или подключи последний успешно проверенный."
        }
        savedAction = Button(this).apply {
            text = "Подключить последний успешный конфиг"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.rgb(3, 18, 30))
            minHeight = dp(58)
            minimumHeight = dp(58)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(54, 211, 239), dp(16))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener {
                if (AmneziaWgController.isRunning()) {
                    statusPinned = false
                    disconnect()
                } else {
                    connectSaved()
                }
            }
        }
        importAction = Button(this).apply {
            text = "＋  Добавить конфиг (.conf)"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(58)
            minimumHeight = dp(58)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(15, 34, 55), dp(16), Color.rgb(57, 111, 143), dp(1))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener {
                if (AmneziaWgController.isRunning()) {
                    showStatus("Сначала отключи текущий туннель, затем можно заменить конфиг.")
                } else {
                    statusPinned = false
                    status.text = "Открываю выбор файла…"
                    filePicker.launch(arrayOf("*/*"))
                }
            }
        }
        root.addView(eyebrow)
        root.addView(headingRow, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(22)
            bottomMargin = dp(24)
        })
        telegramAction = Button(this).apply {
            text = "Telegram  ·  MTProto"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(54)
            minimumHeight = dp(54)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(15, 34, 55), dp(16), Color.rgb(57, 111, 143), dp(1))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { openTelegramProxy() }
        }
        root.addView(savedAction, LinearLayout.LayoutParams(-1, dp(58)))
        root.addView(importAction, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(12) })
        appSplitAction = Button(this).apply {
            text = "Раздельная маршрутизация приложений"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(52)
            minimumHeight = dp(52)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(15, 34, 55), dp(16), Color.rgb(57, 111, 143), dp(1))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { showAppSplitRoutingDialog() }
        }
        root.addView(appSplitAction, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        dnsProviderAction = Button(this).apply {
            text = "DNS-провайдер для AmneziaWG"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(52)
            minimumHeight = dp(52)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(15, 34, 55), dp(16), Color.rgb(57, 111, 143), dp(1))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { showDnsProviderDialog() }
        }
        root.addView(dnsProviderAction, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        root.addView(telegramAction, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(12) })
        tlsMatrixAction = Button(this).apply {
            text = "TLS-диагностика Telegram + контроль"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(52)
            minimumHeight = dp(52)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(15, 34, 55), dp(16), Color.rgb(57, 111, 143), dp(1))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isEnabled = false
            setOnClickListener { runTlsMatrix() }
        }
        root.addView(tlsMatrixAction, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        setContentView(root)
        refreshSavedLabel()
        refreshRoutingPolicyLabels()
    }

    /** The relay service stores its running flag and encrypted secret in default app preferences. */
    private fun mainPreferences() = PreferenceManager.getDefaultSharedPreferences(applicationContext)

    private fun showDnsProviderDialog() {
        val providers = com.kotestrategyz.core.DnsProviderCatalog.providers
        val selected = AwgDnsProviderPolicy.selectedProviderId(applicationContext)
        val labels = arrayOf("DNS из исходного конфига") + providers.map { it.displayName + " (IPv4)" }
        val checked = when {
            selected == null -> 0
            else -> providers.indexOfFirst { it.id == selected }.let { if (it >= 0) it + 1 else 0 }
        }
        AlertDialog.Builder(this)
            .setTitle("DNS-провайдер")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                if (which == 0) {
                    AwgDnsProviderPolicy.clear(applicationContext)
                    refreshRoutingPolicyLabels()
                    showStatus("Выбор DNS сброшен. При следующем подключении будут использованы DNS из исходного конфига.")
                } else {
                    val provider = providers[which - 1]
                    runCatching { AwgDnsProviderPolicy.select(applicationContext, provider.id) }
                        .onSuccess {
                            refreshRoutingPolicyLabels()
                            showStatus(
                                "${provider.displayName} выбран. При следующем подключении будут применены его IPv4 DNS-адреса. Они должны входить в AllowedIPs; иначе туннель безопасно отклонит конфиг."
                            )
                        }
                        .onFailure { showStatus("Не удалось сохранить DNS-провайдер: ${it.message ?: it.javaClass.simpleName}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showAppSplitRoutingDialog() {
        val saved = AwgAppSplitRouting.load(applicationContext)
        val choices = arrayOf(
            "Только выбранные приложения через AmneziaWG",
            "Все приложения через AmneziaWG, кроме выбранных",
            "Сбросить правило (использовать конфиг как есть)",
        )
        AlertDialog.Builder(this)
            .setTitle("Раздельная маршрутизация")
            .setSingleChoiceItems(choices, -1) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> showInstalledAppsForSplit(AwgAppSplitRouting.Mode.INCLUDE_ONLY, saved)
                    1 -> showInstalledAppsForSplit(AwgAppSplitRouting.Mode.EXCLUDE_SELECTED, saved)
                    2 -> {
                        AwgAppSplitRouting.clear(applicationContext)
                        refreshRoutingPolicyLabels()
                        showStatus("Правило разделения сброшено. При следующем подключении будет использована исходная маршрутизация конфига.")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showInstalledAppsForSplit(
        mode: AwgAppSplitRouting.Mode,
        previous: AwgAppSplitRouting.Policy?,
    ) {
        val apps = AwgAppSplitRouting.installedLaunchableApps(this)
        if (apps.isEmpty()) {
            showStatus("Не удалось получить список приложений с иконкой запуска.")
            return
        }
        val selected = if (previous?.mode == mode) previous.packages else emptySet()
        val checked = BooleanArray(apps.size) { apps[it].packageName in selected }
        val labels = apps.map { "${it.label}  ·  ${it.packageName}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (mode == AwgAppSplitRouting.Mode.INCLUDE_ONLY) "Какие приложения пускать через AWG?" else "Какие приложения исключить из AWG?")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Применить") { _, _ ->
                val packages = apps.indices.filter { checked[it] }.map { apps[it].packageName }.toSet()
                if (packages.isEmpty()) {
                    showStatus("Нужно выбрать хотя бы одно приложение. Пустое правило не сохранено.")
                    return@setPositiveButton
                }
                runCatching {
                    AwgAppSplitRouting.save(applicationContext, AwgAppSplitRouting.Policy(mode, packages))
                }.onSuccess {
                    refreshRoutingPolicyLabels()
                    showStatus(
                        "Правило сохранено для ${packages.size} приложений. Оно применяется при следующем подключении; переподключи AmneziaWG."
                    )
                }.onFailure {
                    showStatus("Не удалось сохранить правило: ${it.message ?: it.javaClass.simpleName}")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun runTlsMatrix() {
        if (!AmneziaWgController.isRunning()) {
            showStatus("Сначала подключи AmneziaWG. TLS-пробы выполняются только внутри активного туннеля.")
            return
        }
        if (tlsMatrixRunning) return
        tlsMatrixRunning = true
        tlsMatrixAction.isEnabled = false
        statusPinned = true
        status.text = "Проверяю Telegram, альтернативные хосты и Cloudflare: до 5 секунд на пробу…"
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching { TelegramTlsMatrixProbe.run(applicationContext) }
                .getOrElse { listOf("Ошибка матрицы: " + it.javaClass.simpleName + ": " + (it.message ?: "без подробностей")) }
            withContext(Dispatchers.Main) {
                tlsMatrixRunning = false
                statusPinned = false
                tlsMatrixAction.isEnabled = AmneziaWgController.isRunning() && !busy && !tlsMatrixRunning
                status.text = "TLS-матрица завершена. Результаты доступны в окне диагностики."
                AlertDialog.Builder(this@AmneziaWgActivity)
                    .setTitle("TLS до kws2.web.telegram.org")
                    .setMessage(result.joinToString("\n"))
                    .setPositiveButton("Закрыть", null)
                    .show()
            }
        }
    }

    private fun openTelegramProxy() {
        if (!AmneziaWgController.isRunning()) {
            showStatus("Сначала подключи AmneziaWG.")
            return
        }
        if (!mainPreferences().getBoolean("ksz_mtproto_proxy_running", false)) {
            showStatus("MTProto-релей ещё запускается. Подожди немного и повтори.")
            return
        }
        try {
            val secret = MtProtoSecretStore(mainPreferences()).loadOrCreate()
            val link = MtProtoProxySettings(secretHex = secret).telegramDeepLink()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
            } catch (_: Exception) {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, link)
                }
                startActivity(Intent.createChooser(share, "Подключить Telegram через KSZ"))
            }
        } catch (error: Exception) {
            showStatus("Не удалось подготовить MTProto: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun showMtProxyDialog() {
        val store = MtProxyEndpointStore(mainPreferences())
        val saved = store.load()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val hostInput = android.widget.EditText(this).apply {
            hint = "Сервер, например proxy.example.com"
            setSingleLine(true)
            setText(saved?.host.orEmpty())
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val portInput = android.widget.EditText(this).apply {
            hint = "Порт (обычно 443)"
            setSingleLine(true)
            setText(saved?.port?.toString() ?: "443")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val secretInput = android.widget.EditText(this).apply {
            hint = if (saved == null) "Secret: 32 hex; dd + 32 для padded" else "Новый secret (пусто — оставить сохранённый)"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        panel.addView(hostInput, LinearLayout.LayoutParams(-1, dp(54)))
        panel.addView(portInput, LinearLayout.LayoutParams(-1, dp(54)))
        panel.addView(secretInput, LinearLayout.LayoutParams(-1, dp(54)))
        panel.addView(TextView(this).apply {
            text = "Используется только указанный тобой сервер. Secret хранится зашифрованно в Android Keystore и не попадает в логи. Владелец MTProxy видит IP и время соединений — добавляй только доверенный сервер. Fake-TLS secret с ee пока не поддерживается. После сохранения переподключи AmneziaWG."
            textSize = 12f
            setTextColor(Color.rgb(160, 184, 205))
            setPadding(0, dp(10), 0, 0)
        }, LinearLayout.LayoutParams(-1, -2))

        val builder = AlertDialog.Builder(this)
            .setTitle("Внешний Telegram MTProxy")
            .setView(panel)
            .setPositiveButton("Сохранить") { _, _ ->
                runCatching {
                    val secret = secretInput.text.toString().trim().ifBlank { saved?.secretHex.orEmpty() }
                    val endpoint = MtProxyEndpoint(
                        host = hostInput.text.toString().trim(),
                        port = portInput.text.toString().trim().toInt(),
                        secretHex = secret,
                    )
                    store.save(endpoint)
                    showStatus("MTProxy сохранён. Переподключи AmneziaWG, чтобы включить его в автоматический выбор.")
                }.onFailure {
                    showStatus("Не удалось сохранить MTProxy: ${it.message ?: it.javaClass.simpleName}")
                }
            }
            .setNegativeButton("Отмена", null)
        if (saved != null) {
            builder.setNeutralButton("Отключить") { _, _ ->
                runCatching { store.clear() }
                    .onSuccess {
                        showStatus("MTProxy отключён. Переподключи AmneziaWG для применения.")
                    }
                    .onFailure { showStatus("Не удалось удалить MTProxy: ${it.javaClass.simpleName}") }
            }
        }
        builder.show()
    }

    private fun showTelegramInfo() {
        AlertDialog.Builder(this)
            .setTitle("Telegram через AmneziaWG")
            .setMessage(
                "Зачем нужна эта связка\n" +
                    "Локальный MTProto-прокси помогает подключать Telegram, а AmneziaWG проводит его внешний трафик через VPN-туннель.\n\n" +
                    "Почему именно так\n" +
                    "Android обычно разрешает только один активный VPN на профиль. Поэтому AmneziaWG занимает VPN-слот, а MTProto работает как локальный прокси внутри этой схемы.\n\n" +
                    "Почему используется IPv4\n" +
                    "Текущий маршрут AmneziaWG проверяется как IPv4-маршрут. В некоторых Wi-Fi-сетях выбор IPv6-адреса может привести к обходу этого маршрута. Для MTProto мы пробуем IPv4, сохраняя имя сервера для TLS. Это мера совместимости, которую ещё проверяем, а не доказанная причина всех сбоев.\n\n" +
                    "Важно\n" +
                    "Работа связки зависит от сети и доступности сервера. Если Telegram не подключается, проверь, что в самом Telegram выбран локальный MTProto-прокси."
            )
            .setNeutralButton(
                if (MtProxyEndpointStore(mainPreferences()).load() == null) "Настроить внешний MTProxy"
                else "Изменить внешний MTProxy",
            ) { _, _ -> showMtProxyDialog() }
            .setPositiveButton("Понятно", null)
            .show()
    }

    private fun connectSaved() {
        setBusy(true, "Читаю сохранённый конфиг…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val saved = SavedAmneziaConfigStore.load(applicationContext)
                    ?: throw IllegalStateException("Сохранённого рабочего конфига пока нет. Сначала импортируй .conf.")
                withContext(Dispatchers.Main) {
                    setBusy(false, "Подключаю: ${saved.displayName}")
                    connect(saved.text, saved.displayName)
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    setBusy(false, "Сохранённый конфиг недоступен")
                    showStatus(error.message ?: error.javaClass.simpleName)
                }
            }
        }
    }

    private fun readAndAuthorize(uri: Uri) {
        status.text = "Файл выбран. Читаю и проверяю конфигурацию…"
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val fileName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    } ?: "AmneziaWG.conf"

                val config = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val result = StringBuilder()
                    val buffer = CharArray(8192)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        require(result.length + count <= 256 * 1024) {
                            "Конфигурация больше допустимых 256 КиБ"
                        }
                        result.append(buffer, 0, count)
                    }
                    result.toString().removePrefix("\uFEFF")
                } ?: throw IllegalStateException("Android не смог открыть выбранный файл")

                val parsed = com.kotestrategyz.core.VpnConfigParser.parse(config)
                require(parsed.isValid) {
                    "Файл прочитан, но конфигурация не прошла проверку: " +
                        parsed.errors.take(4).joinToString("; ")
                }
                require(parsed.summary?.protocol == com.kotestrategyz.core.VpnProtocol.AMNEZIA_WG) {
                    "Это обычный WireGuard-конфиг, а не AmneziaWG. Нужен экспорт именно AmneziaWG (.conf)."
                }

                withContext(Dispatchers.Main) {
                    statusPinned = false
                    status.text = "Конфиг «$fileName» проверен. Запрашиваю разрешение VPN…"
                    val permission = AmneziaWgController.authorizationIntent(this@AmneziaWgActivity)
                    if (permission != null) {
                        pendingConfig = config
                        pendingConfigName = fileName
                        vpnPermission.launch(permission)
                    } else {
                        connect(config, fileName)
                    }
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    showStatus("Импорт не выполнен: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun connect(config: String, displayName: String) {
        statusPinned = false
        setBusy(true, "Запускаю AmneziaWG…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val appRoutedConfig = AwgAppSplitRouting.apply(
                    config,
                    AwgAppSplitRouting.load(applicationContext),
                )
                val effectiveConfig = AwgDnsProviderPolicy.apply(
                    appRoutedConfig,
                    AwgDnsProviderPolicy.selectedProviderId(applicationContext),
                )
                val connectStartedAt = System.currentTimeMillis() / 1000L
                AmneziaWgController.connect(this@AmneziaWgActivity, effectiveConfig)
                val peerConfirmed = waitForPeerHandshake(connectStartedAt)
                var saved = false
                if (peerConfirmed) {
                    // Replace last-known-good only after a fresh peer handshake.
                    SavedAmneziaConfigStore.save(applicationContext, config, displayName)
                    KszEventLog.record(applicationContext, "awg_last_known_good_saved")
                    saved = true
                } else {
                    KszEventLog.record(applicationContext, "awg_connected_without_peer_confirmation", "WARN")
                }
                withContext(Dispatchers.Main) {
                    setBusy(false, if (saved) "Подключено. Конфиг сохранён." else "Туннель запущен, но peer не подтвердил связь.")
                    refreshSavedLabel()
                    refreshState()
                    if (!saved) {
                        statusPinned = true
                        status.text = "Туннель поднят, но свежий handshake от сервера не получен за 30 секунд. Этот конфиг НЕ сохранён как рабочий; предыдущий сохранённый конфиг не затронут."
                    }
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    setBusy(false, "Ошибка подключения")
                    refreshState()
                    showStatus(
                        if (AmneziaWgController.isRunning()) {
                            "Туннель поднят, но конфиг не удалось сохранить: ${error.message ?: error.javaClass.simpleName}"
                        } else {
                            "Не удалось подключить AmneziaWG: ${error.message ?: error.javaClass.simpleName}"
                        }
                    )
                }
            }
        }
    }

    /** Require a fresh peer handshake, not merely the local VPN interface entering UP. */
    private suspend fun waitForPeerHandshake(connectStartedAt: Long): Boolean {
        repeat(30) {
            val snapshot = AmneziaWgController.diagnostics(applicationContext)
            if (snapshot.running && snapshot.handshakeEpochSeconds >= connectStartedAt - 5L) return true
            delay(1_000)
        }
        return false
    }

    private fun disconnect() {
        statusPinned = false
        setBusy(true, "Отключаю AmneziaWG…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.disconnect(applicationContext)
                withContext(Dispatchers.Main) {
                    setBusy(false, "AmneziaWG отключён")
                    refreshState()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    setBusy(false, "Ошибка отключения")
                    showStatus("Ошибка отключения: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRoutingPolicyLabels()
        statusRefreshJob?.cancel()
        statusRefreshJob = lifecycleScope.launch {
            while (isActive) {
                refreshState()
                delay(2_000)
            }
        }
    }

    override fun onPause() {
        statusRefreshJob?.cancel()
        statusRefreshJob = null
        super.onPause()
    }

    private suspend fun refreshState() {
        if (!::status.isInitialized || busy || statusPinned) return
        val snapshot = withContext(Dispatchers.IO) {
            AmneziaWgController.diagnostics(applicationContext)
        }
        if (busy || statusPinned) return
        refreshSavedLabel()
        telegramAction.isEnabled = snapshot.running &&
            mainPreferences().getBoolean("ksz_mtproto_proxy_running", false) && !busy
        tlsMatrixAction.isEnabled = snapshot.running && !busy && !tlsMatrixRunning
        if (!snapshot.running) {
            status.text = if (SavedAmneziaConfigStore.hasSaved(applicationContext)) {
                "Туннель отключён. Последний успешный конфиг сохранён и готов к повторному подключению."
            } else {
                "Туннель отключён. Добавь конфиг .conf; после подтверждения связи он сохранится автоматически."
            }
            savedAction.text = "Подключить последний успешный конфиг"
            savedAction.isEnabled = SavedAmneziaConfigStore.hasSaved(applicationContext)
            importAction.isEnabled = true
            return
        }
        savedAction.text = "Отключить AmneziaWG"
        savedAction.isEnabled = true
        importAction.isEnabled = false
        val handshakeLine = when {
            snapshot.handshakeEpochSeconds > 0L -> {
                val age = (System.currentTimeMillis() / 1000L - snapshot.handshakeEpochSeconds).coerceAtLeast(0L)
                "Handshake: был $age сек. назад"
            }
            snapshot.handshakeEpochSeconds == 0L -> "Handshake: ещё не получен"
            snapshot.handshakeEpochSeconds == -1L -> "Handshake: backend не вернул время"
            snapshot.handshakeEpochSeconds == -2L -> "Handshake: ошибка чтения статистики"
            else -> "Handshake: туннель не активен"
        }
        val diagnosis = when {
            snapshot.handshakeEpochSeconds > 0L -> "Peer ответил. Туннель работает."
            snapshot.txBytes > 0L && snapshot.rxBytes == 0L &&
                snapshot.endpoint?.contains("engage.cloudflareclient.com:4500", ignoreCase = true) == true ->
                "Есть исходящий трафик, но нет входящих байтов: проверь UDP-доступность Endpoint."
            snapshot.txBytes > 0L && snapshot.rxBytes == 0L ->
                "Есть исходящий трафик, но нет входящих байтов: проверь UDP-доступность Endpoint и ответ peer."
            snapshot.txBytes == 0L ->
                "Нет исходящего трафика к peer. Проверь, создаётся ли сетевой запрос на телефоне."
            else -> "Пока нет подтверждения ответа peer. Сравни результат на Wi-Fi и мобильной сети."
        }
        val prefs = mainPreferences()
        val mtState = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
        val mtHealthy = prefs.getBoolean("ksz_mtproto_proxy_healthy", false)
        val mtClients = prefs.getInt("ksz_mtproto_proxy_clients", 0)
        val mtError = prefs.getString("ksz_mtproto_proxy_error", "").orEmpty()
        status.text = buildString {
            appendLine("Туннель: поднят")
            appendLine("Сеть: ${snapshot.network} (интернет подтверждён: ${if (snapshot.validatedInternet) "да" else "нет/неизвестно"})")
            appendLine("Peer: ${snapshot.endpoint ?: "Endpoint не найден в конфиге"}")
            appendLine(handshakeLine)
            appendLine("Отправлено: ${formatBytes(snapshot.txBytes)} · получено: ${formatBytes(snapshot.rxBytes)}")
            appendLine("Backend: ${snapshot.backendVersion}")
            appendLine()
            appendLine("MTProto relay: ${when (mtState) { "READY" -> if (mtHealthy) "работает" else "проверяется"; "DEGRADED" -> "есть сбой"; "RECOVERING" -> "восстановление"; "ROUTE_ERROR" -> "ошибка маршрута"; "FAILED" -> "остановлен с ошибкой"; "STOPPED" -> "не запущен"; else -> mtState }}")
            appendLine("Клиенты Telegram: ${mtClients}")
            if (mtError.isNotBlank()) appendLine("Причина: ${mtError}")
            append(diagnosis)
        }
    }

    private fun refreshRoutingPolicyLabels() {
        if (::appSplitAction.isInitialized) {
            appSplitAction.text = when (AwgAppSplitRouting.load(applicationContext)?.mode) {
                AwgAppSplitRouting.Mode.INCLUDE_ONLY -> "Раздельная маршрутизация · только выбранные"
                AwgAppSplitRouting.Mode.EXCLUDE_SELECTED -> "Раздельная маршрутизация · исключения"
                null -> "Раздельная маршрутизация приложений"
            }
        }
        if (::dnsProviderAction.isInitialized) {
            val providerName = AwgDnsProviderPolicy.selectedProviderId(applicationContext)
                ?.let { id -> com.kotestrategyz.core.DnsProviderCatalog.get(id)?.displayName }
                ?: "из конфига"
            dnsProviderAction.text = "DNS-провайдер · $providerName"
        }
    }

    private fun refreshSavedLabel() {
        if (!::savedAction.isInitialized || AmneziaWgController.isRunning()) return
        val saved = runCatching { SavedAmneziaConfigStore.load(applicationContext) }.getOrNull()
        savedAction.text = if (saved != null) {
            "Подключить: ${saved.displayName}"
        } else {
            "Подключить последний успешный конфиг"
        }
        savedAction.isEnabled = saved != null && !busy
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun roundedBackground(
        fillColor: Int,
        cornerRadius: Int,
        strokeColor: Int? = null,
        strokeWidth: Int = 0,
    ) = GradientDrawable().apply {
        setColor(fillColor)
        this.cornerRadius = cornerRadius.toFloat()
        if (strokeColor != null && strokeWidth > 0) setStroke(strokeWidth, strokeColor)
    }
    private fun formatBytes(value: Long): String {
        if (value < 1024L) return "$value Б"
        val units = listOf("КиБ", "МиБ", "ГиБ", "ТиБ")
        var amount = value.toDouble()
        var unit = -1
        while (amount >= 1024.0 && unit < units.lastIndex) {
            amount /= 1024.0
            unit++
        }
        return String.format(java.util.Locale.ROOT, "%.1f %s", amount, units[unit])
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        status.text = message
        savedAction.isEnabled = !value
        importAction.isEnabled = !value && !AmneziaWgController.isRunning()
        telegramAction.isEnabled = !value && AmneziaWgController.isRunning() &&
            mainPreferences().getBoolean("ksz_mtproto_proxy_running", false)
        tlsMatrixAction.isEnabled = !value && AmneziaWgController.isRunning() && !tlsMatrixRunning
        if (value) savedAction.text = "Подожди…"
    }

    private fun showStatus(value: String) {
        statusPinned = true
        status.text = value
        savedAction.isEnabled = SavedAmneziaConfigStore.hasSaved(applicationContext)
        importAction.isEnabled = !AmneziaWgController.isRunning()
        telegramAction.isEnabled = AmneziaWgController.isRunning() &&
            mainPreferences().getBoolean("ksz_mtproto_proxy_running", false)
        tlsMatrixAction.isEnabled = AmneziaWgController.isRunning() && !busy
        refreshSavedLabel()
    }
}

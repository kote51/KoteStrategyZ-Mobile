package com.kotestrategyz.android

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private lateinit var profilesAction: Button
    private lateinit var handshakeValue: TextView
    private lateinit var networkValue: TextView
    private lateinit var receivedValue: TextView
    private lateinit var sentValue: TextView
    private lateinit var peerValue: TextView
    private lateinit var telegramState: TextView
    private lateinit var routeModeAction: Button
    private var pendingConfig: String? = null
    private var pendingConfigName: String = "AmneziaWG.conf"
    private var busy = false
    private var statusRefreshJob: Job? = null
    private var statusPinned = false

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

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            addView(content)
            setBackgroundColor(Color.rgb(7, 17, 31))
        }

        content.addView(TextView(this).apply {
            text = "KOTESTRATEGYZ  ·  VPN"
            textSize = 10f
            letterSpacing = 0.10f
            setTextColor(Color.rgb(50, 216, 244))
        })
        val headingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(10))
        }
        headingRow.addView(TextView(this).apply {
            text = "AmneziaWG"
            textSize = 21f
            typeface = Typeface.create("sans-serif-rounded", Typeface.NORMAL)
            setTextColor(Color.rgb(232, 241, 250))
            setPadding(0, dp(2), 0, dp(2))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        headingRow.addView(Button(this).apply {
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
            background = roundedBackground(Color.rgb(9, 24, 42), dp(24), Color.rgb(57, 111, 143), dp(1))
            contentDescription = "Информация о связке AmneziaWG и Telegram"
            setOnClickListener { showTelegramInfo() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(headingRow)

        status = TextView(this).apply {
            text = "Туннель отключён. Добавь конфиг AmneziaWG или подключи последний успешный."
            textSize = 13f
            setTextColor(Color.rgb(220, 232, 245))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(62)
            background = roundedBackground(Color.rgb(13, 29, 49), dp(22), Color.rgb(35, 65, 91), dp(1))
        }
        content.addView(status, LinearLayout.LayoutParams(-1, -2))

        val metricsTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        handshakeValue = metricValue("—")
        networkValue = metricValue("—")
        metricsTop.addView(metricCard("Handshake", handshakeValue), LinearLayout.LayoutParams(0, dp(70), 1f).apply {
            topMargin = dp(8); marginEnd = dp(5)
        })
        metricsTop.addView(metricCard("Сеть", networkValue), LinearLayout.LayoutParams(0, dp(70), 1f).apply {
            topMargin = dp(8); marginStart = dp(5)
        })
        content.addView(metricsTop)

        val metricsBottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        receivedValue = metricValue("0 Б")
        sentValue = metricValue("0 Б")
        metricsBottom.addView(metricCard("Получено ↓", receivedValue), LinearLayout.LayoutParams(0, dp(82), 1f).apply {
            topMargin = dp(7); marginEnd = dp(5)
        })
        metricsBottom.addView(metricCard("Отправлено ↑", sentValue), LinearLayout.LayoutParams(0, dp(82), 1f).apply {
            topMargin = dp(7); marginStart = dp(5)
        })
        content.addView(metricsBottom)

        peerValue = TextView(this).apply {
            text = "Peer · ожидает подключения"
            textSize = 12f
            setTextColor(Color.rgb(145, 171, 195))
            setPadding(dp(3), dp(8), dp(3), dp(7))
        }
        content.addView(peerValue)

        val telegramCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = roundedBackground(Color.rgb(13, 29, 49), dp(15), Color.rgb(35, 65, 91), dp(1))
            isClickable = true
            isFocusable = true
            contentDescription = "Добавить локальный MTProto-прокси в Telegram"
            setOnClickListener { openLocalMtProtoInTelegram() }
        }
        telegramCard.addView(TextView(this).apply {
            text = "TELEGRAM  ·  MTProto"
            textSize = 11f
            letterSpacing = 0.08f
            setTextColor(Color.rgb(50, 216, 244))
        })
        telegramState = TextView(this).apply {
            text = "Релей не запущен"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.rgb(220, 232, 245))
            setPadding(0, dp(4), 0, dp(2))
        }
        telegramCard.addView(telegramState)
        content.addView(telegramCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        routeModeAction = Button(this).apply {
            text = mtProtoRouteModeLabel()
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.rgb(220, 232, 245))
            background = roundedBackground(Color.rgb(20, 43, 65), dp(14), Color.rgb(35, 65, 91), dp(1))
            setOnClickListener { showMtProtoRouteModeDialog() }
        }
        content.addView(routeModeAction, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(7) })

        savedAction = Button(this).apply {
            text = "Подключить последний успешный конфиг"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.rgb(3, 18, 30))
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(54, 211, 239), dp(14))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener {
                if (AmneziaWgController.isRunning()) {
                    statusPinned = false
                    disconnect()
                } else connectSaved()
            }
        }
        content.addView(savedAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })

        importAction = Button(this).apply {
            text = "＋  Добавить конфиг (.conf)"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(13, 29, 49), dp(14), Color.rgb(57, 111, 143), dp(1))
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
        content.addView(importAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })

        profilesAction = Button(this).apply {
            text = "Мои конфиги · ${runCatching { SavedAmneziaProfilesStore.list(applicationContext).size }.getOrDefault(0)}"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.rgb(216, 235, 248))
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(Color.rgb(17, 39, 62), dp(14), Color.rgb(57, 111, 143), dp(1))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { showProfilesDialog() }
        }
        content.addView(profilesAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })

        setContentView(scroll)
        refreshSavedLabel()
    }

    private fun metricValue(initial: String) = TextView(this).apply {
        text = initial
        textSize = 20f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(Color.rgb(220, 235, 248))
        setPadding(0, dp(5), 0, 0)
        maxLines = 1
    }

    private fun metricCard(caption: String, value: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(9), dp(10), dp(8))
        background = roundedBackground(Color.rgb(17, 39, 62), dp(20))
        addView(TextView(this@AmneziaWgActivity).apply {
            text = caption
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.rgb(145, 171, 195))
        })
        addView(value)
    }

    /** The relay service stores its running flag and encrypted secret in default app preferences. */
    private fun mainPreferences() = PreferenceManager.getDefaultSharedPreferences(applicationContext)

    /**
     * Adds the KSZ loopback relay directly to Telegram. The same encrypted
     * secret is used by AmneziaMtProtoRelayService; users must not copy it by hand.
     */
    private fun mtProtoRouteMode(): String =
        mainPreferences().getString("ksz_mtproto_route_mode", "AWG_ONLY") ?: "AWG_ONLY"

    private fun mtProtoRouteModeLabel(): String = when (mtProtoRouteMode()) {
        "AUTO" -> "Маршрут MTProto: Авто (AWG → прямая сеть)"
        "DIRECT_ONLY" -> "Маршрут MTProto: Только физическая сеть"
        else -> "Маршрут MTProto: Только AmneziaWG"
    }

    private fun showMtProtoRouteModeDialog() {
        val modes = arrayOf("AUTO", "AWG_ONLY", "DIRECT_ONLY")
        val labels = arrayOf(
            "Авто — сначала AWG, затем проверенная физическая сеть",
            "Только AmneziaWG — без прямого fallback",
            "Только физическая сеть — AWG не используется",
        )
        val selected = modes.indexOf(mtProtoRouteMode()).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Маршрут MTProto")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                val mode = modes[which]
                mainPreferences().edit().putString("ksz_mtproto_route_mode", mode).apply()
                routeModeAction.text = mtProtoRouteModeLabel()
                // Starting an already-running service is harmless: it notices the
                // persisted mode change and rebuilds the relay with the new binding.
                runCatching { AmneziaMtProtoRelayService.start(applicationContext) }
                    .onFailure { showStatus("Не удалось запустить MTProto: ${it.message ?: it.javaClass.simpleName}") }
                showStatus("Режим MTProto изменён: ${labels[which]}. Проверяю доступность маршрута.")
                dialog.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun openLocalMtProtoInTelegram() {
        runCatching {
            val prefs = mainPreferences()
            val secret = MtProtoSecretStore(prefs).loadOrCreate()
            val settings = MtProtoProxySettings(secretHex = secret)
            val state = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
            check(state == "READY" || state == "DEGRADED" || state == "RECOVERING" || state == "STARTING") {
                "Сначала выбери режим маршрута и дождись запуска локального MTProto-релея."
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(settings.telegramDeepLink()))
            startActivity(intent)
            showStatus("Открываю Telegram: локальный MTProto 127.0.0.1:${settings.port}. Подтверди добавление прокси в Telegram.")
        }.onFailure { error ->
            showStatus(
                if (error is android.content.ActivityNotFoundException) {
                    "Telegram не найден. Установи Telegram, затем повтори добавление локального MTProto."
                } else {
                    error.message ?: "Не удалось открыть локальный MTProto в Telegram."
                }
            )
        }
    }

    private fun showMtProxyDialog() {
        val store = MtProxyEndpointStore(mainPreferences())
        val saved = store.load()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(2))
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
        panel.addView(hostInput, LinearLayout.LayoutParams(-1, dp(46)))
        panel.addView(portInput, LinearLayout.LayoutParams(-1, dp(54)))
        panel.addView(secretInput, LinearLayout.LayoutParams(-1, dp(54)))
        panel.addView(TextView(this).apply {
            text = "Используется только указанный тобой сервер. Secret хранится зашифрованно в Android Keystore и не попадает в логи. Владелец MTProxy видит IP и время соединений — добавляй только доверенный сервер. Fake-TLS secret с ee пока не поддерживается. После сохранения переподключи AmneziaWG."
            textSize = 11f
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
            .setTitle("Telegram через KSZ MTProto")
            .setMessage(
                "Локальный MTProto-прокси KSZ может работать через AmneziaWG или напрямую через выбранную физическую сеть. " +
                    "Режим задаётся кнопкой маршрута. Для работы выбери прокси KSZ в настройках Telegram."
            )
            .setPositiveButton("ОК", null)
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
                val savedProfile = SavedAmneziaProfilesStore.upsert(this@AmneziaWgActivity, config, fileName)
                KszEventLog.record(this@AmneziaWgActivity, "awg_profile_imported", details = mapOf(
                    "profile_id" to savedProfile.id,
                    "storage" to "encrypted_local",
                ))

                withContext(Dispatchers.Main) {
                    profilesAction.text = "Мои конфиги · ${SavedAmneziaProfilesStore.list(applicationContext).size}"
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
                val connectStartedAt = System.currentTimeMillis() / 1000L
                AmneziaWgController.connect(this@AmneziaWgActivity, config)
                val peerConfirmed = waitForPeerHandshake(connectStartedAt)
                var saved = false
                if (peerConfirmed) {
                    // Replace last-known-good only after a fresh peer handshake.
                    SavedAmneziaProfilesStore.markSuccessful(applicationContext, config, displayName)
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
        if (!snapshot.running) {
            status.text = if (SavedAmneziaConfigStore.hasSaved(applicationContext)) {
                "Туннель отключён\nПоследний успешный конфиг сохранён и готов к повторному подключению."
            } else {
                "Туннель отключён\nДобавь конфиг .conf — после проверки связи он сохранится автоматически."
            }
            handshakeValue.text = "—"
            networkValue.text = "—"
            receivedValue.text = "0 Б"
            sentValue.text = "0 Б"
            peerValue.text = "Peer · не подключён"
            val mtState = mainPreferences().getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
            val mtError = mainPreferences().getString("ksz_mtproto_proxy_error", "").orEmpty()
            telegramState.text = when (mtState) {
                "READY" -> "MTProto · Работает"
                "DEGRADED" -> "MTProto · Есть сбой"
                "RECOVERING" -> "MTProto · Восстановление"
                "ROUTE_ERROR" -> "MTProto · Ошибка маршрута"
                "FAILED" -> "MTProto · Ошибка запуска"
                else -> "MTProto · Не запущен"
            } + if (mtError.isNotBlank()) "\n${mtError}" else ""
            savedAction.text = "Подключить последний успешный конфиг"
            savedAction.background = roundedBackground(Color.rgb(54, 211, 239), dp(18))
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
        val age = if (snapshot.handshakeEpochSeconds > 0L)
            (System.currentTimeMillis() / 1000L - snapshot.handshakeEpochSeconds).coerceAtLeast(0L) else -1L
        handshakeValue.text = when {
            age >= 0L -> "${age} с"
            snapshot.handshakeEpochSeconds == 0L -> "Ожидается"
            else -> "Нет данных"
        }
        networkValue.text = snapshot.network
        receivedValue.text = formatBytes(snapshot.rxBytes)
        sentValue.text = formatBytes(snapshot.txBytes)
        peerValue.text = "Peer · ${snapshot.endpoint ?: "Endpoint не указан"} · ${snapshot.backendVersion}"
        val mtLabel = when (mtState) {
            "READY" -> if (mtHealthy) "Работает" else "Проверяется"
            "DEGRADED" -> "Есть сбой"
            "RECOVERING" -> "Восстановление"
            "ROUTE_ERROR" -> "Ошибка маршрута"
            "FAILED" -> "Остановлен с ошибкой"
            "STOPPED" -> "Не запущен"
            else -> mtState
        }
        telegramState.text = "MTProto · ${mtLabel} · клиентов: ${mtClients}" +
            if (mtError.isNotBlank()) "\n${mtError}" else ""
        status.text = "Туннель активен\n" +
            (if (snapshot.handshakeEpochSeconds > 0L) "Peer ответил. Туннель работает." else diagnosis) +
            "\nИнтернет: ${if (snapshot.validatedInternet) "подтверждён" else "не подтверждён"}"
        savedAction.background = roundedBackground(Color.rgb(48, 28, 38), dp(18), Color.rgb(255, 91, 104), dp(1))

    }

    private fun refreshSavedLabel() {
        if (::profilesAction.isInitialized) {
            val count = runCatching { SavedAmneziaProfilesStore.list(applicationContext).size }.getOrDefault(0)
            profilesAction.text = "Мои конфиги · $count"
        }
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
        if (value) savedAction.text = "Подожди…"
    }

    private fun showStatus(value: String) {
        statusPinned = true
        status.text = value
        savedAction.isEnabled = SavedAmneziaConfigStore.hasSaved(applicationContext)
        importAction.isEnabled = !AmneziaWgController.isRunning()
        refreshSavedLabel()
    }
}

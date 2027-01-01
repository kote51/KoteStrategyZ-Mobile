package com.kotestrategyz.android

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.InputType
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Spinner
import android.widget.ArrayAdapter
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
import kotlinx.coroutines.withTimeoutOrNull

/** KSZ screen for importing, securely saving and reusing a working AmneziaWG tunnel. */
class AmneziaWgActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var savedAction: Button
    private lateinit var importAction: Button
    private lateinit var profilesAction: Button
    private lateinit var whitelistAction: Button
    private lateinit var generatorAction: Button
    private lateinit var managerAction: Button
    private lateinit var handshakeValue: TextView
    private lateinit var networkValue: TextView
    private lateinit var receivedValue: TextView
    private lateinit var sentValue: TextView
    private lateinit var peerValue: TextView
    private lateinit var systemHealthSummary: TextView
    private lateinit var telegramState: TextView
    private lateinit var telegramLight: TextView
    private lateinit var routeModeAction: Button
    private lateinit var directTcpAction: Button
    private lateinit var appSplitAction: Button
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
        window.statusBarColor = KszTheme.statusBar
        window.navigationBarColor = KszTheme.statusBar

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            setBackgroundColor(KszTheme.canvas)
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            addView(content)
            setBackgroundColor(KszTheme.canvas)
        }

        content.addView(TextView(this).apply {
            text = "KOTESTRATEGYZ  ·  VPN"
            textSize = 10f
            letterSpacing = 0.10f
            setTextColor(KszTheme.accentCyan)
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
            setTextColor(KszTheme.textPrimary)
            setPadding(0, dp(2), 0, dp(2))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        headingRow.addView(Button(this).apply {
            text = "i"
            isAllCaps = false
            textSize = 18f
            setTextColor(KszTheme.accentCyan)
            minWidth = dp(44)
            minimumWidth = dp(44)
            minHeight = dp(44)
            minimumHeight = dp(44)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(KszTheme.surface, dp(24), KszTheme.stroke, dp(1))
            contentDescription = "Информация о связке AmneziaWG и Telegram"
            setOnClickListener { showTelegramInfo() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(headingRow)

        status = TextView(this).apply {
            text = "Туннель отключён. Добавь конфиг AmneziaWG или подключи последний успешный."
            textSize = 13f
            setTextColor(KszTheme.textBody)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(62)
            background = roundedBackground(KszTheme.surfaceRaised, dp(18), KszTheme.strokeSubtle, dp(1))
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
            setTextColor(KszTheme.textSecondary)
            setPadding(dp(3), dp(8), dp(3), dp(7))
        }
        content.addView(peerValue)

        systemHealthSummary = TextView(this).apply {
            textSize = 12f
            setTextColor(KszTheme.textSecondary)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBackground(KszTheme.surfaceRaised, dp(14), KszTheme.strokeSubtle, dp(1))
            text = "Состояние компонентов загружается…"
        }
        content.addView(systemHealthSummary, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4)
        })

        val telegramCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBackground(KszTheme.surfaceRaised, dp(18), KszTheme.strokeSubtle, dp(1))
            isClickable = true
            isFocusable = true
            contentDescription = "Запустить локальный MTProto без обязательного AmneziaWG и добавить его в Telegram"
            setOnClickListener { startLocalMtProtoAndOpenTelegram() }
        }
        telegramCard.addView(TextView(this).apply {
            text = "TELEGRAM  ·  MTProto"
            textSize = 11f
            letterSpacing = 0.08f
            setTextColor(KszTheme.accentCyan)
        })
        telegramState = TextView(this).apply {
            text = "Нажми, чтобы запустить локальный MTProto"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(KszTheme.textBody)
            setPadding(0, dp(4), 0, dp(2))
        }
        val telegramStatusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        telegramLight = TextView(this).apply {
            text = "●"
            textSize = 17f
            setTextColor(KszTheme.statusError)
            contentDescription = "Состояние MTProto"
        }
        telegramStatusRow.addView(telegramLight, LinearLayout.LayoutParams(dp(22), dp(32)))
        telegramStatusRow.addView(telegramState, LinearLayout.LayoutParams(0, -2, 1f))
        telegramCard.addView(telegramStatusRow)
        content.addView(telegramCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val rotateSecretAction = Button(this).apply {
            text = "Перевыпустить секрет Telegram"
            isAllCaps = false
            textSize = 12f
            setTextColor(KszTheme.textBody)
            background = roundedBackground(KszTheme.surfaceBlueAlt, dp(12), KszTheme.strokeSubtle, dp(1))
            setOnClickListener { showRotateMtProtoSecretDialog() }
        }
        content.addView(rotateSecretAction, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })

        routeModeAction = Button(this).apply {
            text = mtProtoRouteModeLabel()
            isAllCaps = false
            textSize = 13f
            setTextColor(KszTheme.textBody)
            background = roundedBackground(KszTheme.surfaceBlue, dp(14), KszTheme.strokeSubtle, dp(1))
            setOnClickListener { showMtProtoRouteModeDialog() }
        }
        content.addView(routeModeAction, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(7) })

        directTcpAction = Button(this).apply {
            text = mtProtoDirectTcpFallbackLabel()
            isAllCaps = false
            textSize = 12f
            setTextColor(KszTheme.textBody)
            background = roundedBackground(KszTheme.surfaceBlueAlt, dp(14), KszTheme.strokeSubtle, dp(1))
            setOnClickListener { showMtProtoDirectTcpFallbackDialog() }
        }
        content.addView(directTcpAction, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })

        appSplitAction = Button(this).apply {
            text = "Раздельная маршрутизация приложений"
            isAllCaps = false
            textSize = 13f
            setTextColor(KszTheme.textBody)
            background = roundedBackground(KszTheme.surfaceBlueDeep, dp(14), KszTheme.stroke, dp(1))
            setOnClickListener { showAppSplitRoutingDialog() }
        }
        content.addView(appSplitAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })

        savedAction = Button(this).apply {
            text = "Подключить последний успешный конфиг"
            isAllCaps = false
            textSize = 14f
            setTextColor(KszTheme.ink)
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(KszTheme.accentCyanBright, dp(14))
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
            setTextColor(KszTheme.textSupport)
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(KszTheme.surfaceRaised, dp(14), KszTheme.stroke, dp(1))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { startImport() }
        }
        content.addView(importAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })

        profilesAction = Button(this).apply {
            text = "Мои конфиги · ${runCatching { SavedAmneziaProfilesStore.list(applicationContext).size }.getOrDefault(0)}"
            isAllCaps = false
            textSize = 14f
            setTextColor(KszTheme.textSupport)
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(KszTheme.surfaceBlueDeep, dp(14), KszTheme.stroke, dp(1))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { showProfilesDialog() }
        }
        content.addView(profilesAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })

        whitelistAction = Button(this).apply {
            text = whitelistSourcesLabel()
            isAllCaps = false
            textSize = 14f
            setTextColor(KszTheme.textSupport)
            minHeight = dp(48)
            minimumHeight = dp(48)
            stateListAnimator = null
            backgroundTintList = null
            background = roundedBackground(KszTheme.surfaceBlueDeep, dp(14), KszTheme.stroke, dp(1))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { showWhitelistSourcesDialog() }
        }
        content.addView(whitelistAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })

        generatorAction = Button(this).apply {
            text = "Создать конфиг для своего AWG-сервера"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextColor(KszTheme.ink)
            backgroundTintList = null
            background = roundedBackground(KszTheme.accentCyanBright, dp(14))
            setOnClickListener {
                if (AmneziaWgController.isRunning()) {
                    showStatus("Сначала отключи текущий туннель, затем создай новый профиль.")
                } else {
                    showConfigBuilderDialog()
                }
            }
        }
        content.addView(generatorAction, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
        // UI-only navigation grouping: existing workflows and runtime architecture are unchanged.
        // Keep the existing, tested actions as the implementation behind one manager entry.
        // They remain clickable programmatically from the manager dialog but are no longer
        // duplicated as separate top-level controls.
        importAction.visibility = View.GONE
        profilesAction.visibility = View.GONE
        whitelistAction.visibility = View.GONE
        generatorAction.visibility = View.GONE

        managerAction = Button(this).apply {
            text = "Менеджер конфигураций · ${runCatching { SavedAmneziaProfilesStore.list(applicationContext).size }.getOrDefault(0)} профилей"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(50)
            minimumHeight = dp(50)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextColor(KszTheme.ink)
            backgroundTintList = null
            background = roundedBackground(KszTheme.accentCyanBright, dp(14))
            contentDescription = "Импорт, сохранённые конфигурации, белые списки и конструктор"
            setOnClickListener { showConfigManagerDialog() }
        }
        content.addView(managerAction, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })

        val updateHistoryAction = Button(this).apply {
            text = "Версия приложения · История обновлений"
            isAllCaps = false
            textSize = 13f
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextColor(KszTheme.textSupport)
            backgroundTintList = null
            background = roundedBackground(KszTheme.surfaceRaised, dp(14), KszTheme.stroke, dp(1))
            setOnClickListener { showUpdateHistoryDialog() }
        }
        content.addView(updateHistoryAction, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(8) })

        KszTypography.applyRecursively(scroll)
        setContentView(scroll)
        refreshSavedLabel()
        refreshAppSplitLabel()
    }

    /**
     * Unified entry point for the existing config workflows. The underlying actions stay
     * unchanged so this navigation refactor cannot alter import, storage or tunnel startup.
     */
    private fun startImport() {
        if (AmneziaWgController.isRunning()) {
            showStatus("Сначала отключи текущий туннель, затем можно заменить конфиг.")
        } else {
            statusPinned = false
            status.text = "Открываю выбор файла…"
            filePicker.launch(arrayOf("*/*"))
        }
    }

    private fun showConfigManagerDialog() {
        val hasPremiumSubscription = runCatching {
            SavedAmneziaPremiumSubscriptionStore.hasSaved(applicationContext)
        }.getOrDefault(false)
        val actions = mutableListOf(
            "Импортировать конфигурацию (.conf)",
            "Вставить ключ подписки vpn://",
            "Мои сохранённые конфигурации",
            "Белые списки и источники",
            "Создать конфигурацию своего AWG-сервера",
        )
        if (hasPremiumSubscription) actions += "Premium-подписка · сведения / удалить"
        AlertDialog.Builder(this)
            .setTitle("KSZ · Менеджер конфигураций")
            .setItems(actions.toTypedArray()) { dialog, which ->
                when (which) {
                    0 -> startImport()
                    1 -> showPremiumVpnUriImportDialog()
                    2 -> showProfilesDialog()
                    3 -> showWhitelistSourcesDialog()
                    4 -> {
                        if (AmneziaWgController.isRunning()) {
                            showStatus("Сначала отключи текущий туннель, затем создай новый профиль.")
                        } else {
                            showConfigBuilderDialog()
                        }
                    }
                    5 -> showPremiumSubscriptionDetailsDialog()
                }
                dialog.dismiss()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /**
     * Stores a Premium V2 subscription credential only. Gateway retrieval and
     * conversion into a connectable AWG profile are deliberately not implied.
     */
    private fun showPremiumVpnUriImportDialog() {
        if (AmneziaWgController.isRunning()) {
            showStatus("Сначала отключи AWG, затем можно добавить Premium-подписку.")
            return
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(4))
        }
        val uriInput = EditText(this).apply {
            hint = "vpn://…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(false)
            minLines = 3
            maxLines = 5
            textSize = 12f
            setTextColor(KszTheme.white)
            setHintTextColor(KszTheme.slate)
            setSelectAllOnFocus(true)
        }
        form.addView(uriInput, LinearLayout.LayoutParams(-1, dp(112)))
        form.addView(Button(this).apply {
            text = "Вставить из буфера обмена"
            isAllCaps = false
            setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val pasted = runCatching {
                    clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@AmneziaWgActivity)?.toString()
                }.getOrNull()
                if (pasted.isNullOrBlank()) {
                    showStatus("В буфере обмена нет текста со ссылкой vpn://")
                } else {
                    uriInput.setText(pasted)
                    uriInput.setSelection(uriInput.text.length)
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
        form.addView(TextView(this).apply {
            text = "Ключ будет сохранён в Android Keystore + AES-GCM. На этом этапе KSZ проверяет и сохраняет подписку; получение рабочего AWG-конфига через Amnezia Gateway ещё не подключено, туннель не запустится."
            textSize = 11f
            setTextColor(KszTheme.textSecondarySoft)
            setPadding(0, dp(10), 0, dp(2))
        })
        val dialog = AlertDialog.Builder(this)
            .setTitle("Добавить Premium vpn://")
            .setView(form)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Проверить и сохранить", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val rawUri = uriInput.text.toString()
                if (rawUri.isBlank()) {
                    showStatus("Вставь ссылку vpn://")
                    return@setOnClickListener
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val payload = com.kotestrategyz.core.AmneziaVpnUriPayload.decodePremiumAwg(rawUri)
                            SavedAmneziaPremiumSubscriptionStore.save(
                                applicationContext,
                                payload.serviceType,
                                payload.serviceProtocol,
                                payload.userCountryCode,
                                payload.apiKeyForGatewayRequest(),
                            )
                            payload.userCountryCode
                        }
                    }
                    uriInput.setText("")
                    dialog.dismiss()
                    result.onSuccess { country ->
                        KszEventLog.record(applicationContext, "awg_premium_subscription_saved", details = mapOf(
                            "service_type" to "amnezia-premium",
                            "service_protocol" to "awg",
                            "country" to country,
                            "storage" to "android_keystore_aes_gcm",
                        ))
                        showStatus("Premium-подписка проверена и сохранена зашифрованно (страна: $country). Получение конфига через Gateway ещё не подключено; туннель не запускался.")
                    }.onFailure { error ->
                        showStatus("Premium-ссылка не сохранена: ${error.message ?: "ошибка формата"}")
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showPremiumSubscriptionDetailsDialog() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { SavedAmneziaPremiumSubscriptionStore.load(applicationContext) }
            }
            val subscription = result.getOrElse {
                showStatus("Не удалось прочитать Premium-подписку: ${it.message ?: it.javaClass.simpleName}")
                return@launch
            }
            if (subscription == null) {
                showStatus("Сохранённой Premium-подписки нет.")
                return@launch
            }
            AlertDialog.Builder(this@AmneziaWgActivity)
                .setTitle("Premium-подписка AWG")
                .setMessage(
                    "Тип: ${subscription.serviceType}\nПротокол: ${subscription.serviceProtocol.uppercase()}\n" +
                        "Страна: ${subscription.userCountryCode.uppercase()}\n" +
                        "Сохранена: ${java.util.Date(subscription.savedAtMs)}\n\n" +
                        "Секрет хранится зашифрованно. Получение конфигурации через Gateway пока не подключено."
                )
                .setNegativeButton("Закрыть", null)
                .setPositiveButton("Удалить подписку") { _, _ ->
                    lifecycleScope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            SavedAmneziaPremiumSubscriptionStore.delete(applicationContext)
                        }
                        showStatus(if (deleted) "Premium-подписка удалена из зашифрованного хранилища." else "Premium-подписка уже отсутствует.")
                    }
                }
                .show()
        }
    }
    private fun showUpdateHistoryDialog() {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val versionName = packageInfo.versionName ?: "не указана"
        val versionCode = packageInfo.versionCode.toLong()
        val records = KszUpdateAttemptStore.list(applicationContext)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        body.addView(TextView(this).apply {
            text = "Установленная версия: $versionName ($versionCode)"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(KszTheme.textPrimary)
            setPadding(0, dp(4), 0, dp(10))
        })
        val channelLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(KszTheme.textSecondary)
            setPadding(0, 0, 0, dp(4))
        }
        fun refreshChannelLabel() {
            channelLabel.text = "Канал обновлений: " + when (selectedUpdateChannel()) {
                com.kotestrategyz.core.ReleaseChannel.STABLE -> "Stable"
                com.kotestrategyz.core.ReleaseChannel.PREVIEW -> "Preview"
            }
        }
        refreshChannelLabel()
        body.addView(channelLabel)
        body.addView(Button(this).apply {
            text = "Изменить канал обновлений"
            isAllCaps = false
            setOnClickListener {
                val channels = arrayOf("Stable · рекомендуемые стабильные версии", "Preview · предварительные сборки")
                val selected = if (selectedUpdateChannel() == com.kotestrategyz.core.ReleaseChannel.STABLE) 0 else 1
                AlertDialog.Builder(this@AmneziaWgActivity)
                    .setTitle("Канал обновлений")
                    .setSingleChoiceItems(channels, selected) { dialog, which ->
                        val channel = if (which == 0) "STABLE" else "PREVIEW"
                        mainPreferences().edit().putString("ksz_update_channel", channel).apply()
                        refreshChannelLabel()
                        dialog.dismiss()
                        showStatus("Канал обновлений сохранён: " + if (which == 0) "Stable" else "Preview")
                    }
                    .setNegativeButton("Закрыть", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
        body.addView(Button(this).apply {
            text = "Проверить опубликованные релизы"
            isAllCaps = false
            setOnClickListener {
                isEnabled = false
                text = "Загрузка релизов…"
                lifecycleScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            KszGitHubReleaseRepository.fetch(selectedUpdateChannel())
                        }
                    }
                    if (!isFinishing && !isDestroyed) {
                        isEnabled = true
                        text = "Проверить опубликованные релизы"
                        result.onSuccess { releases ->
                            showPublishedReleasesDialog(releases, selectedUpdateChannel())
                        }.onFailure { error ->
                            val reason = (error as? KszReleaseLookupException)?.reasonCode
                                ?: "GITHUB_LOOKUP_FAILED"
                            showStatus("Не удалось получить историю релизов ($reason). Локальная история обновлений сохранена.")
                        }
                    }
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8); bottomMargin = dp(8) })
        if (records.isEmpty()) {
            body.addView(TextView(this).apply {
                text = "История пока пуста. Здесь появятся проверки, загрузки и результаты установки обновлений."
                textSize = 13f
                setTextColor(KszTheme.textBody)
                setPadding(0, dp(8), 0, dp(12))
            })
        } else {
            val dateFormat = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss", java.util.Locale.getDefault())
            records.forEach { record ->
                val stateLabel = when (record.state) {
                    com.kotestrategyz.core.UpdateAttemptState.CHECK_STARTED -> "Проверка начата"
                    com.kotestrategyz.core.UpdateAttemptState.UP_TO_DATE -> "Установлена последняя версия"
                    com.kotestrategyz.core.UpdateAttemptState.UPDATE_AVAILABLE -> "Доступно обновление"
                    com.kotestrategyz.core.UpdateAttemptState.RELEASE_LOOKUP_FAILED -> "Не удалось получить релиз"
                    com.kotestrategyz.core.UpdateAttemptState.ASSET_NOT_FOUND -> "APK не найден"
                    com.kotestrategyz.core.UpdateAttemptState.DOWNLOAD_FAILED -> "Ошибка загрузки"
                    com.kotestrategyz.core.UpdateAttemptState.CHECKSUM_MISMATCH -> "Не совпала контрольная сумма"
                    com.kotestrategyz.core.UpdateAttemptState.SIGNATURE_INVALID -> "Недействительная подпись"
                    com.kotestrategyz.core.UpdateAttemptState.INCOMPATIBLE_PACKAGE -> "Несовместимый пакет"
                    com.kotestrategyz.core.UpdateAttemptState.INSTALLER_LAUNCHED -> "Открыт установщик · ожидается подтверждение"
                    com.kotestrategyz.core.UpdateAttemptState.USER_CANCELLED -> "Установка отменена"
                    com.kotestrategyz.core.UpdateAttemptState.INSTALL_PENDING -> "Ожидается завершение установки"
                    com.kotestrategyz.core.UpdateAttemptState.INSTALL_FAILED -> "Установка не удалась"
                    com.kotestrategyz.core.UpdateAttemptState.INSTALLED_VERIFIED -> "Установка подтверждена"
                    com.kotestrategyz.core.UpdateAttemptState.OUTCOME_UNKNOWN -> "Результат неизвестен"
                }
                val title = record.targetVersionName?.let { " → $it" }.orEmpty()
                val metadata = buildList {
                    record.assetName?.let { add(it) }
                    record.reasonCode?.let { add("Код: $it") }
                    record.downloadedBytes.takeIf { it > 0 }?.let { add("Загружено: ${formatBytes(it)}") }
                }.joinToString(" · ")
                body.addView(TextView(this).apply {
                    text = "$stateLabel$title\n${dateFormat.format(java.util.Date(record.updatedAtEpochMs))}" +
                        if (metadata.isBlank()) "" else "\n$metadata"
                    textSize = 12f
                    setTextColor(KszTheme.textBody)
                    setPadding(0, dp(8), 0, dp(8))
                })
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(body)
            layoutParams = LinearLayout.LayoutParams(-1, dp(360))
        }
        AlertDialog.Builder(this)
            .setTitle("Версия и история обновлений")
            .setView(scroll)
            .setNeutralButton("Экспорт JSON") { _, _ ->
                runCatching { KszUpdateAttemptStore.exportRedacted(applicationContext) }
                    .onSuccess { json ->
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_SUBJECT, "KSZ · История обновлений")
                            putExtra(Intent.EXTRA_TEXT, json)
                        }
                        startActivity(Intent.createChooser(share, "Экспорт истории обновлений"))
                    }
                    .onFailure { showStatus("Не удалось экспортировать историю: ${it.javaClass.simpleName}") }
            }
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Очистить историю") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Очистить историю обновлений?")
                    .setMessage("Будут удалены все сохранённые записи об обновлениях. Это действие нельзя отменить.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Очистить") { _, _ ->
                        runCatching { KszUpdateAttemptStore.clear(applicationContext) }
                            .onSuccess { showStatus("История обновлений очищена.") }
                            .onFailure { showStatus("Не удалось очистить историю: ${it.javaClass.simpleName}") }
                    }
                    .show()
            }
            .show()
    }

    private fun showPublishedReleasesDialog(
        releases: List<KszPublishedRelease>,
        channel: com.kotestrategyz.core.ReleaseChannel,
    ) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        content.addView(TextView(this).apply {
            text = "Канал: " + if (channel == com.kotestrategyz.core.ReleaseChannel.STABLE) "Stable" else "Preview"
            textSize = 13f
            setTextColor(KszTheme.textSecondary)
            setPadding(0, 0, 0, dp(8))
        })
        if (releases.isEmpty()) {
            content.addView(TextView(this).apply {
                text = "Для выбранного канала опубликованных релизов пока нет."
                textSize = 13f
                setTextColor(KszTheme.textBody)
            })
        }
        val dateFormat = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
        releases.forEach { release ->
            val assetSummary = if (release.apkAssets.isEmpty()) {
                "APK-ассеты не найдены"
            } else {
                release.apkAssets.joinToString("\n") { asset ->
                    val checksum = asset.sha256?.let { " · SHA-256 $it" } ?: " · SHA-256 не опубликован"
                    "${asset.name} (${formatBytes(asset.sizeBytes)})$checksum"
                }
            }
            val published = release.publishedAtEpochMs?.let {
                dateFormat.format(java.util.Date(it))
            } ?: "дата не указана"
            val notes = release.notes.trim().take(1_200)
            content.addView(TextView(this).apply {
                text = "${release.title}\n${release.tag} · $published\n$assetSummary" +
                    if (notes.isBlank()) "" else "\n\n$notes"
                textSize = 12f
                setTextColor(KszTheme.textBody)
                setPadding(0, dp(10), 0, dp(10))
                release.releasePageUrl?.let { url ->
                    isClickable = true
                    setOnClickListener {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.onFailure { showStatus("Не удалось открыть страницу релиза.") }
                    }
                }
            })
        }
        val scroll = ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(-1, dp(420))
        }
        AlertDialog.Builder(this)
            .setTitle("Опубликованные релизы KSZ")
            .setMessage("Нажми на запись, чтобы открыть страницу релиза на GitHub.")
            .setView(scroll)
            .setPositiveButton("Закрыть", null)
            .show()
    }
    private fun selectedUpdateChannel(): com.kotestrategyz.core.ReleaseChannel =
        when (mainPreferences().getString("ksz_update_channel", "STABLE")) {
            "PREVIEW" -> com.kotestrategyz.core.ReleaseChannel.PREVIEW
            else -> com.kotestrategyz.core.ReleaseChannel.STABLE
        }

    private fun metricValue(initial: String) = TextView(this).apply {
        text = initial
        textSize = 20f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(KszTheme.textSupportStrong)
        setPadding(0, dp(5), 0, 0)
        maxLines = 1
    }

    private fun metricCard(caption: String, value: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(9), dp(10), dp(8))
        background = roundedBackground(KszTheme.surfaceRaised, dp(16), KszTheme.strokeSubtle, dp(1))
        addView(TextView(this@AmneziaWgActivity).apply {
            text = caption
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(KszTheme.textSecondary)
        })
        addView(value)
    }

    /** The relay service stores its running flag and encrypted secret in default app preferences. */
    private fun mainPreferences() = PreferenceManager.getDefaultSharedPreferences(applicationContext)

    private fun showAppSplitRoutingDialog() {
        val choices = arrayOf("Только выбранные приложения через AWG", "Все через AWG, кроме выбранных", "Сбросить правило")
        AlertDialog.Builder(this)
            .setTitle("Раздельная маршрутизация")
            .setMessage(
                "Важно: правило применяется ко всему приложению, а не к отдельным доменам или соединениям. " +
                    "Android может по-прежнему сообщать приложениям о системном состоянии VPN. " +
                    "KSZ не скрывает и не подменяет системные API VPN."
            )
            .setItems(choices) { dialog, which ->
            dialog.dismiss()
            when (which) {
                0 -> showInstalledAppsForSplit(AwgAppSplitRouting.Mode.INCLUDE_ONLY)
                1 -> showInstalledAppsForSplit(AwgAppSplitRouting.Mode.EXCLUDE_SELECTED)
                2 -> {
                    AwgAppSplitRouting.clear(applicationContext)
                    refreshAppSplitLabel()
                    showStatus("Правило сброшено. Переподключи AWG.")
                }
            }
        }.setNegativeButton("Отмена", null).show()
    }

    private fun showInstalledAppsForSplit(mode: AwgAppSplitRouting.Mode) {
        val apps = AwgAppSplitRouting.installedApps(this)
        if (apps.isEmpty()) {
            showStatus("Android не вернул установленные приложения.")
            return
        }
        val selected = AwgAppSplitRouting.load(applicationContext)
            ?.takeIf { it.mode == mode }?.packages?.toMutableSet() ?: mutableSetOf()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val search = EditText(this).apply { hint = "Поиск приложения или package"; setSingleLine(true) }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val all = Button(this).apply { text = "Выбрать найденные"; isAllCaps = false }
        val none = Button(this).apply { text = "Снять найденные"; isAllCaps = false }
        controls.addView(all, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(none, LinearLayout.LayoutParams(0, -2, 1f))
        val count = TextView(this).apply { setTextColor(KszTheme.textMuted) }
        // Cache normalized search keys once; ListView recycles row views instead of
        // rebuilding every CheckBox whenever the query changes.
        data class SearchableApp(
            val app: AwgAppSplitRouting.AppEntry,
            val labelKey: String,
            val packageKey: String,
        )
        val searchableApps = apps.map { app ->
            SearchableApp(
                app = app,
                labelKey = app.label.lowercase(java.util.Locale.ROOT),
                packageKey = app.packageName.lowercase(java.util.Locale.ROOT),
            )
        }
        var visible = apps
        val list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_NONE
            divider = null
            isVerticalScrollBarEnabled = true
        }
        val countLabel = { "Выбрано: ${selected.size} / найдено: ${visible.size} / всего: ${apps.size}" }
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = visible.size
            override fun getItem(position: Int): AwgAppSplitRouting.AppEntry = visible[position]
            override fun getItemId(position: Int): Long = getItem(position).packageName.hashCode().toLong()
            override fun hasStableIds(): Boolean = true
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val app = getItem(position)
                val row = (convertView as? CheckBox) ?: CheckBox(this@AmneziaWgActivity).apply {
                    setPadding(dp(8), dp(7), dp(8), dp(7))
                    minHeight = dp(48)
                    textSize = 13f
                    setTextColor(KszTheme.textBody)
                    buttonTintList = android.content.res.ColorStateList.valueOf(KszTheme.accentCyan)
                }
                row.setOnCheckedChangeListener(null)
                row.text = app.label + " · " + app.packageName
                row.isChecked = app.packageName in selected
                row.setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(app.packageName) else selected.remove(app.packageName)
                    count.text = countLabel()
                }
                return row
            }
        }
        list.adapter = adapter
        panel.addView(TextView(this).apply {
            text = "Выбор действует на весь пакет приложения. Это не маршрутизация по доменам: смешанные приложения требуют отдельной классификации каждого соединения. Системное состояние VPN Android не скрывается."
            textSize = 12f
            setTextColor(KszTheme.textSecondary)
            setPadding(0, dp(4), 0, dp(8))
        })
        panel.addView(search)
        panel.addView(controls)
        panel.addView(count)
        panel.addView(list, LinearLayout.LayoutParams(-1, dp(400)))
        fun render() {
            val query = search.text.toString().trim().lowercase(java.util.Locale.ROOT)
            visible = if (query.isEmpty()) apps else searchableApps.asSequence()
                .filter { it.labelKey.contains(query) || it.packageKey.contains(query) }
                .map { it.app }
                .toList()
            adapter.notifyDataSetChanged()
            count.text = countLabel()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = render()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        all.setOnClickListener { selected.addAll(visible.map { it.packageName }); adapter.notifyDataSetChanged(); count.text = countLabel() }
        none.setOnClickListener { selected.removeAll(visible.map { it.packageName }.toSet()); adapter.notifyDataSetChanged(); count.text = countLabel() }
        render()
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (mode == AwgAppSplitRouting.Mode.INCLUDE_ONLY) "Через AWG" else "Исключить из AWG")
            .setView(panel).setPositiveButton("Применить", null).setNegativeButton("Отмена", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching {
                    AwgAppSplitRouting.save(applicationContext, AwgAppSplitRouting.Policy(mode, selected.toSet()))
                }.onSuccess {
                    dialog.dismiss()
                    refreshAppSplitLabel()
                    showStatus("Правило сохранено для ${selected.size} приложений. Переподключи AmneziaWG.")
                }.onFailure {
                    showStatus("Не сохранено: ${it.message ?: it.javaClass.simpleName}")
                }
            }
        }
        dialog.show()
    }

    private fun refreshAppSplitLabel() {
        if (!::appSplitAction.isInitialized) return
        appSplitAction.text = when (AwgAppSplitRouting.load(applicationContext)?.mode) {
            AwgAppSplitRouting.Mode.INCLUDE_ONLY -> "Маршрутизация · только выбранные"
            AwgAppSplitRouting.Mode.EXCLUDE_SELECTED -> "Маршрутизация · исключения"
            null -> "Раздельная маршрутизация приложений"
        }
    }

    /**
     * Adds the KSZ loopback relay directly to Telegram. The same encrypted
     * secret is used by AmneziaMtProtoRelayService; users must not copy it by hand.
     */
    private fun mtProtoRouteMode(): String =
        mainPreferences().getString("ksz_mtproto_route_mode", com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name) ?: com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name

    private fun mtProtoRouteModeLabel(): String = when (mtProtoRouteMode()) {
        "AUTO" -> "Маршрут MTProto: Авто (AWG, иначе физическая сеть)"
        "DIRECT_ONLY" -> "Маршрут MTProto: Физическая сеть"
        "DIRECT_WSS" -> "Маршрут MTProto: Прямой WSS (без AWG/TCP)"
        else -> "Маршрут MTProto: Только AmneziaWG"
    }

    private fun mtProtoDirectTcpFallbackEnabled(): Boolean =
        mainPreferences().getBoolean("ksz_mtproto_direct_tcp_fallback_opt_in", false)

    private fun mtProtoDirectTcpFallbackLabel(): String =
        "Прямой TCP fallback: " + if (mtProtoDirectTcpFallbackEnabled()) "включён" else "выключен"

    private fun showMtProtoDirectTcpFallbackDialog() {
        val enabled = mtProtoDirectTcpFallbackEnabled()
        AlertDialog.Builder(this)
            .setTitle("Прямой TCP fallback для Telegram")
            .setMessage(
                "После неудачи WSS разрешает обычное TCP-соединение к Telegram DC. " +
                    "В режиме AmneziaWG сокет остаётся внутри AWG; в режиме физической сети он " +
                    "привязывается к выбранной проверенной Android Network. По умолчанию выключено."
            )
            .setPositiveButton(if (enabled) "Выключить" else "Включить") { dialog, _ ->
                mainPreferences().edit()
                    .putBoolean("ksz_mtproto_direct_tcp_fallback_opt_in", !enabled)
                    .apply()
                directTcpAction.text = mtProtoDirectTcpFallbackLabel()
                runCatching { AmneziaMtProtoRelayService.reconfigure(applicationContext) }
                    .onFailure { showStatus("Не удалось применить MTProto fallback: ${it.message ?: it.javaClass.simpleName}") }
                showStatus(if (enabled) {
                    "Прямой TCP fallback выключен. WSS остаётся основным транспортом."
                } else {
                    "Прямой TCP fallback включён по явному разрешению. Перепроверяю маршрут."
                })
                dialog.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showMtProtoRouteModeDialog() {
        val modes = arrayOf("AUTO", "AWG_ONLY", "DIRECT_ONLY", "DIRECT_WSS")
        val labels = arrayOf(
            "Авто — проверенный AWG, иначе физическая сеть (без обязательного VPN)",
            "Только AmneziaWG — без прямого fallback",
            "Физическая сеть — с разрешённым TCP fallback по настройке",
            "Прямой WSS — физическая сеть, без AWG и TCP fallback",
        )
        val selected = modes.indexOf(mtProtoRouteMode()).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Маршрут MTProto")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                val mode = modes[which]
                val previousMode = mtProtoRouteMode()
                mainPreferences().edit().putString("ksz_mtproto_route_mode", mode).apply()
                routeModeAction.text = mtProtoRouteModeLabel()
                KszEventLog.record(applicationContext, "mtproto_route_mode_changed", details = mapOf(
                    "from" to previousMode,
                    "to" to mode,
                    "reason" to "user_selection",
                ))
                // A route change must explicitly rebind the active relay. START is
                // intentionally ignored while the service is already running.
                runCatching { AmneziaMtProtoRelayService.reconfigure(applicationContext) }
                    .onFailure { showStatus("Не удалось применить маршрут MTProto: ${it.message ?: it.javaClass.simpleName}") }
                showStatus("Режим MTProto изменён: ${labels[which]}. Перестраиваю маршрут.")
                dialog.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showRotateMtProtoSecretDialog() {
        AlertDialog.Builder(this)
            .setTitle("Перевыпустить секрет Telegram?")
            .setMessage(
                "Будет создан новый секрет локального MTProto-прокси. Старая ссылка в Telegram перестанет работать. " +
                    "KSZ перезапустит релей и автоматически откроет новую ссылку для импорта в Telegram."
            )
            .setPositiveButton("Перевыпустить") { _, _ ->
                lifecycleScope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            MtProtoSecretStore(mainPreferences()).rotate()
                        }
                        AmneziaMtProtoRelayService.reconfigure(applicationContext)
                        delay(1_000L)
                        openLocalMtProtoInTelegram()
                        showStatus("Новый секрет создан. Импортируй обновлённую ссылку в Telegram; старую запись прокси удали.")
                    }.onFailure { error ->
                        showStatus("Не удалось перевыпустить секрет: ${error.message ?: error.javaClass.simpleName}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /**
     * Starts the loopback relay on its own foreground-service lifecycle.
     * AUTO uses a verified physical Network when AWG is absent; the Telegram
     * deep link is opened only after the local listener is actually bound.
     */
    private fun startLocalMtProtoAndOpenTelegram() {
        val prefs = mainPreferences()
        val directUnavailableUntil = prefs.getLong("ksz_mtproto_direct_unavailable_until_wall", 0L)
        if (mtProtoRouteMode() == "DIRECT_ONLY" && prefs.getBoolean("ksz_mtproto_direct_unavailable", false) && System.currentTimeMillis() < directUnavailableUntil) {
            if (AmneziaWgController.isTunnelUp()) {
                val message = "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)"
                telegramState.text = message
                AlertDialog.Builder(this)
                    .setTitle("Переключить MTProto на AmneziaWG?")
                    .setMessage("AmneziaWG уже включён. $message Переключение закроет старые upstream-сессии и перепривяжет relay к AWG.")
                    .setPositiveButton("Переключить на AWG_ONLY") { dialog, _ ->
                        val previousMode = mtProtoRouteMode()
                        prefs.edit().putString("ksz_mtproto_route_mode", "AWG_ONLY").apply()
                        routeModeAction.text = mtProtoRouteModeLabel()
                        KszEventLog.record(applicationContext, "mtproto_route_mode_changed", details = mapOf(
                            "from" to previousMode,
                            "to" to "AWG_ONLY",
                            "reason" to "direct_unavailable_awg_tunnel_up",
                        ))
                        AmneziaMtProtoRelayService.reconfigure(applicationContext)
                        showStatus("Переключаю MTProto на AmneziaWG. Проверяю peer и маршрут.")
                        dialog.dismiss()
                    }
                    .setNegativeButton("Позже", null)
                    .show()
            } else {
                val message = "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)"
                telegramState.text = message
                AlertDialog.Builder(this)
                    .setTitle("Прямой маршрут недоступен")
                    .setMessage(message)
                    .setPositiveButton("Настроить MTProxy") { _, _ -> showMtProxyDialog() }
                    .setNegativeButton("Позже", null)
                    .show()
                showStatus(message)
            }
            return
        }
        if (prefs.getBoolean("ksz_mtproto_proxy_running", false)) {
            openLocalMtProtoInTelegram()
            return
        }
        telegramState.text = "Запускаю локальный MTProto без обязательного AmneziaWG…"
        lifecycleScope.launch {
            runCatching {
                AmneziaMtProtoRelayService.start(applicationContext)
                val listenerReady = withTimeoutOrNull(15_000L) {
                    while (!prefs.getBoolean("ksz_mtproto_proxy_running", false)) {
                        val state = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
                        if (state == "ROUTE_ERROR" || state == "FAILED") break
                        delay(100L)
                    }
                    prefs.getBoolean("ksz_mtproto_proxy_running", false)
                } ?: false
                if (listenerReady) {
                    openLocalMtProtoInTelegram()
                } else {
                    val state = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
                    val reason = prefs.getString("ksz_mtproto_proxy_error", "").orEmpty()
                    showStatus("Локальный MTProto не запустился ($state): ${reason.ifBlank { "проверенная физическая сеть или WSS недоступны" }}")
                }
            }.onFailure { error ->
                showStatus("Не удалось запустить локальный MTProto: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun openLocalMtProtoInTelegram() {
        runCatching {
            val prefs = mainPreferences()
            val secretResult = MtProtoSecretStore(prefs).loadOrCreateResult()
            if (secretResult.regenerated) {
                val memoryOnly = secretResult.stage?.startsWith("memory_only:") == true
                prefs.edit().putString(
                    "ksz_mtproto_secret_notice",
                    if (memoryOnly) {
                        "ВНИМАНИЕ: секрет Telegram-прокси временный и хранится только до завершения процесса. После перезапуска потребуется добавить прокси в Telegram заново."
                    } else {
                        "Секрет Telegram-прокси пересоздан, обновите прокси в Telegram по ссылке"
                    }
                ).apply()
                KszEventLog.record(applicationContext, "mtproto_secret_store_recovered", details = mapOf(
                    "store_error_class" to (secretResult.storeErrorClass ?: "unknown"),
                    "stage" to (secretResult.stage ?: "decrypt"),
                ))
                KszEventLog.record(applicationContext, "mtproto_secret_regenerated")
            }
            val settings = MtProtoProxySettings(secretHex = secretResult.secret)
            val state = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
            check(state == "READY" || state == "DEGRADED" || state == "RECOVERING" || state == "STARTING" || state == "WAITING_FOR_NETWORK") {
                "Сначала выбери режим маршрута и дождись запуска локального MTProto-релея."
            }
            val deepLink = settings.telegramDeepLink()
            telegramState.text = "Локальный MTProto: 127.0.0.1:${settings.port}\n$deepLink"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink))
            startActivity(intent)
            showStatus("Открываю Telegram: 127.0.0.1:${settings.port}. Ссылка: $deepLink")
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
            text = "Используется только указанный тобой сервер как предпочтительный upstream. Secret хранится зашифрованно в Android Keystore и не попадает в логи. Владелец MTProxy видит IP и время соединений — добавляй только доверенный сервер. Fake-TLS secret с ee пока не поддерживается. DIRECT_ONLY работает без AmneziaWG."
            textSize = 11f
            setTextColor(KszTheme.textMuted)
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
                    if (mainPreferences().getBoolean("ksz_mtproto_proxy_running", false)) {
                        AmneziaMtProtoRelayService.reconfigure(applicationContext)
                    }
                    showStatus("MTProxy сохранён. Он будет выбран первым upstream; в DIRECT_ONLY работает без AmneziaWG.")
                }.onFailure {
                    showStatus("Не удалось сохранить MTProxy: ${it.message ?: it.javaClass.simpleName}")
                }
            }
            .setNegativeButton("Отмена", null)
        if (saved != null) {
            builder.setNeutralButton("Отключить") { _, _ ->
                runCatching { store.clear() }
                    .onSuccess {
                        if (mainPreferences().getBoolean("ksz_mtproto_proxy_running", false)) {
                            AmneziaMtProtoRelayService.reconfigure(applicationContext)
                        }
                        showStatus("MTProxy отключён. Релей вернётся к Telegram WSS/TCP согласно выбранному режиму.")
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
                    refreshSavedLabel()
                    statusPinned = false
                    val continueImport = {
                        status.text = "Конфиг «$fileName» проверен и сохранён локально. Запрашиваю разрешение VPN…"
                        val permission = AmneziaWgController.authorizationIntent(this@AmneziaWgActivity)
                        if (permission != null) {
                            pendingConfig = config
                            pendingConfigName = fileName
                            vpnPermission.launch(permission)
                        } else {
                            connect(config, fileName)
                        }
                    }
                    if (parsed.warnings.isNotEmpty()) {
                        AlertDialog.Builder(this@AmneziaWgActivity)
                            .setTitle("Конфиг сохранён с предупреждениями")
                            .setMessage(parsed.warnings.joinToString("\\n") { "• $it" } +
                                "\\n\\nНеподдерживаемые параметры могут быть проигнорированы движком.")
                            .setNegativeButton("Позже", null)
                            .setPositiveButton("Продолжить") { _, _ -> continueImport() }
                            .show()
                    } else {
                        continueImport()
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
                val splitConfig = AwgAppSplitRouting.apply(config, AwgAppSplitRouting.load(applicationContext))
                val baselineHandshake = AmneziaWgController.lastHandshakeEpochSeconds()
                val connectStartedAt = System.currentTimeMillis() / 1000L
                AmneziaWgController.connect(this@AmneziaWgActivity, splitConfig)
                var peerConfirmed = waitForPeerHandshake(connectStartedAt, baselineHandshake)
                var handshakeRetryAttempted = false
                if (!peerConfirmed) {
                    handshakeRetryAttempted = true
                    val firstFailure = AmneziaWgController.diagnostics(applicationContext)
                    KszEventLog.record(applicationContext, "awg_peer_handshake_not_confirmed", "WARN", mapOf(
                        "attempt" to "1",
                        "endpoint" to (firstFailure.endpoint ?: "unknown"),
                        "network" to firstFailure.network,
                    ))
                    // Recreate the tunnel exactly once; a fresh TUN/UDP socket
                    // lifecycle is required to distinguish a stale local UP state.
                    try {
                        AmneziaWgController.disconnect(applicationContext)
                        delay(750L)
                        val retryBaseline = AmneziaWgController.lastHandshakeEpochSeconds()
                        val retryStartedAt = System.currentTimeMillis() / 1000L
                        AmneziaWgController.connect(this@AmneziaWgActivity, splitConfig)
                        peerConfirmed = waitForPeerHandshake(retryStartedAt, retryBaseline)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (retryError: Exception) {
                        KszEventLog.record(applicationContext, "awg_peer_handshake_retry_failed", "WARN", mapOf(
                            "error_type" to retryError.javaClass.simpleName,
                        ))
                    }
                }
                var saved = false
                AmneziaWgController.recordPeerHandshakeResult(applicationContext, peerConfirmed)
                if (peerConfirmed) {
                    // Replace last-known-good only after a fresh peer handshake.
                    SavedAmneziaProfilesStore.markSuccessful(applicationContext, config, displayName)
                    SavedAmneziaConfigStore.save(applicationContext, config, displayName)
                    KszEventLog.record(applicationContext, "awg_last_known_good_saved")
                    saved = true
                } else {
                    KszEventLog.record(applicationContext, "awg_connected_without_peer_confirmation", "WARN")
                }
                val finalNetwork = if (peerConfirmed) "" else withContext(Dispatchers.IO) {
                    AmneziaWgController.diagnostics(applicationContext).network
                }
                withContext(Dispatchers.Main) {
                    setBusy(false, if (saved) "Подключено. Конфиг сохранён." else "Туннель запущен, но peer не подтвердил связь.")
                    refreshSavedLabel()
                    refreshState()
                    if (!saved) {
                        statusPinned = true
                        status.text = "Пир не отвечает ($finalNetwork). " +
                            (if (handshakeRetryAttempted) "Повторный запуск не помог. " else "") +
                            "Попробуйте Wi-Fi или другой профиль AmneziaWG. " +
                            "Этот конфиг НЕ сохранён как рабочий; предыдущий сохранённый конфиг не затронут."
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
    private suspend fun waitForPeerHandshake(connectStartedAt: Long, baselineHandshake: Long): Boolean {
        repeat(30) {
            val snapshot = AmneziaWgController.diagnostics(applicationContext)
            val freshHandshake = if (baselineHandshake > 0L) {
                snapshot.handshakeEpochSeconds > baselineHandshake
            } else {
                snapshot.handshakeEpochSeconds >= connectStartedAt
            }
            if (snapshot.running && freshHandshake) return true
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
        refreshAppSplitLabel()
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
            val mtPrefs = mainPreferences()
            val mtState = mtPrefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
            val mtHealthy = mtPrefs.getBoolean("ksz_mtproto_proxy_healthy", false)
            val mtError = mtPrefs.getString("ksz_mtproto_proxy_error", "").orEmpty()
            val secretNotice = mtPrefs.getString("ksz_mtproto_secret_notice", "").orEmpty().takeIf { it.isNotBlank() }
            val fakeTlsNotice = mtPrefs.getString("ksz_mtproto_client_config_error", "")
                ?.takeIf { mtPrefs.getBoolean("ksz_mtproto_client_config_error_active", false) && it.isNotBlank() }
            val directUnavailableNotice = if (
                mtProtoRouteMode() == "DIRECT_ONLY" &&
                mtPrefs.getBoolean("ksz_mtproto_direct_unavailable", false) &&
                System.currentTimeMillis() < mtPrefs.getLong("ksz_mtproto_direct_unavailable_until_wall", 0L)
            ) "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)" else null
            updateMtProtoIndicator(mtState, mtHealthy)
            renderSystemHealthSummary(
                vpnRunning = false,
                handshakeConfirmed = false,
                internetValidated = snapshot.validatedInternet,
                mtState = mtState,
                mtHealthy = mtHealthy,
            )
            telegramState.text = secretNotice ?: fakeTlsNotice ?: directUnavailableNotice ?: (when (mtState) {
                "READY" -> if (mtHealthy) "MTProto · Проверка релея пройдена" else "MTProto · Проверка не завершена"
                "DEGRADED" -> "MTProto · Есть сбой"
                "RECOVERING" -> "MTProto · Восстановление"
                "ROUTE_ERROR" -> "MTProto · Ошибка маршрута"
                "FAILED" -> "MTProto · Ошибка запуска"
                else -> "MTProto · Не запущен"
            } + if (mtError.isNotBlank()) "\n${mtError}" else "")
            savedAction.text = "Подключить последний успешный конфиг"
            savedAction.background = roundedBackground(KszTheme.accentCyanBright, dp(18))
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
            snapshot.handshakeEpochSeconds > 0L -> "Peer ранее отвечал; время последнего handshake показано отдельно."
            snapshot.txBytes > 0L && snapshot.rxBytes == 0L ->
                "За время работы backend зарегистрированы исходящие байты, но входящие не зарегистрированы. По суммарным счётчикам причина не определяется."
            snapshot.txBytes == 0L ->
                "Счётчик исходящих байтов равен нулю; передача данных через туннель пока не подтверждена."
            else -> "Пока нет подтверждения ответа peer. Сравни результат на Wi-Fi и мобильной сети."
        }
        val prefs = mainPreferences()
        val mtState = prefs.getString("ksz_mtproto_proxy_state", "STOPPED") ?: "STOPPED"
        val mtHealthy = prefs.getBoolean("ksz_mtproto_proxy_healthy", false)
        val mtClients = prefs.getInt("ksz_mtproto_proxy_clients", 0)
        val mtError = prefs.getString("ksz_mtproto_proxy_error", "").orEmpty()
        val fakeTlsNotice = prefs.getString("ksz_mtproto_client_config_error", "")
            ?.takeIf { prefs.getBoolean("ksz_mtproto_client_config_error_active", false) && it.isNotBlank() }
        val directUnavailableNotice = if (
            mtProtoRouteMode() == "DIRECT_ONLY" &&
            prefs.getBoolean("ksz_mtproto_direct_unavailable", false) &&
            System.currentTimeMillis() < prefs.getLong("ksz_mtproto_direct_unavailable_until_wall", 0L)
        ) "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)" else null
        updateMtProtoIndicator(mtState, mtHealthy)
        renderSystemHealthSummary(
            vpnRunning = true,
            handshakeConfirmed = snapshot.handshakeEpochSeconds > 0L,
            internetValidated = snapshot.validatedInternet,
            mtState = mtState,
            mtHealthy = mtHealthy,
        )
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
            "READY" -> if (mtHealthy) "Проверка релея пройдена" else "Проверка не завершена"
            "DEGRADED" -> "Есть сбой"
            "RECOVERING" -> "Восстановление"
            "ROUTE_ERROR" -> "Ошибка маршрута"
            "FAILED" -> "Остановлен с ошибкой"
            "STOPPED" -> "Не запущен"
            else -> mtState
        }
        if (!fakeTlsNotice.isNullOrBlank()) {
            telegramState.text = fakeTlsNotice
        } else if (!directUnavailableNotice.isNullOrBlank()) {
            telegramState.text = directUnavailableNotice
        } else {
            telegramState.text = "MTProto · ${mtLabel} · клиентов: ${mtClients}" +
                if (mtError.isNotBlank()) "\n${mtError}" else ""
        }
        status.text = "Туннель активен\n" +
            (if (snapshot.handshakeEpochSeconds > 0L) "Peer ранее отвечал; свежесть связи оценивается по времени последнего handshake." else diagnosis) +
            "\nИнтернет: ${if (snapshot.validatedInternet) "подтверждён" else "не подтверждён"}"
        savedAction.background = roundedBackground(KszTheme.surfaceDanger, dp(18), KszTheme.danger, dp(1))

    }

    private fun renderSystemHealthSummary(
        vpnRunning: Boolean,
        handshakeConfirmed: Boolean,
        internetValidated: Boolean,
        mtState: String,
        mtHealthy: Boolean,
    ) {
        if (!::systemHealthSummary.isInitialized) return
        val vpnLabel = when {
            !vpnRunning -> "отключён"
            handshakeConfirmed -> "туннель активен · handshake получен ранее"
            else -> "туннель запущен · handshake не подтверждён"
        }
        val internetLabel = if (internetValidated) "доступность подтверждена" else "не подтверждена"
        val mtLabel = when {
            mtState == "READY" && mtHealthy -> "проверка релея пройдена"
            mtState == "STARTING" -> "запускается"
            mtState == "RECOVERING" -> "восстанавливается"
            mtState == "DEGRADED" -> "деградирован"
            mtState == "ROUTE_ERROR" -> "ошибка маршрута"
            mtState == "FAILED" -> "ошибка запуска"
            else -> "не запущен или не проверен"
        }
        val awgTransitionReason = mainPreferences()
            .getString("ksz_awg_last_transition_reason", null)
            ?.takeIf { it.isNotBlank() }
            ?: "Причина последнего изменения AWG пока не зарегистрирована."
        val mtTransitionReason = mainPreferences()
            .getString("ksz_mtproto_last_transition_reason", null)
            ?.takeIf { it.isNotBlank() }
            ?: "Смена маршрута пока не зарегистрирована."
        systemHealthSummary.text = "СОСТОЯНИЕ КОМПОНЕНТОВ\n" +
            "VPN / TUN: $vpnLabel\n" +
            "Сеть: $internetLabel\n" +
            "DNS / DoH: состояние не подтверждено — сквозная проверка ещё не подключена\n" +
            "MTProto: $mtLabel\n" +
            "Маршрут MTProto (настройка): ${mtProtoRouteModeLabel().removePrefix("Маршрут MTProto: ")}\n" +
            "Причина изменения AWG: $awgTransitionReason\n" +
            "Причина изменения MTProto: $mtTransitionReason"
    }

    private fun updateMtProtoIndicator(state: String, healthy: Boolean) {
        if (!::telegramLight.isInitialized) return
        val color = when {
            state == "READY" && healthy -> KszTheme.success
            state == "STARTING" || state == "RECOVERING" || state == "READY" -> KszTheme.warning
            else -> KszTheme.statusError
        }
        telegramLight.setTextColor(color)
        telegramLight.contentDescription = when (color) {
            KszTheme.success -> "MTProto: проверка релея пройдена"
            KszTheme.warning -> "MTProto: проверка или восстановление"
            else -> "MTProto: соединение не подтверждено"
        }
    }

    private fun refreshSavedLabel() {
        val count = runCatching { SavedAmneziaProfilesStore.list(applicationContext).size }.getOrDefault(0)
        if (::profilesAction.isInitialized) profilesAction.text = "Мои конфиги · $count"
        if (::managerAction.isInitialized) managerAction.text = "Менеджер конфигураций · $count профилей"
        if (!::savedAction.isInitialized || AmneziaWgController.isRunning()) return
        val saved = runCatching { SavedAmneziaConfigStore.load(applicationContext) }.getOrNull()
        savedAction.text = if (saved != null) {
            "Подключить: ${saved.displayName}"
        } else {
            "Подключить последний успешный конфиг"
        }
        savedAction.isEnabled = saved != null && !busy
    }

    private fun showProfilesDialog() {
        val profiles = try {
            SavedAmneziaProfilesStore.list(applicationContext)
        } catch (error: Exception) {
            showStatus("Не удалось открыть хранилище конфигов: ${error.message ?: error.javaClass.simpleName}")
            return
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        if (profiles.isEmpty()) {
            panel.addView(TextView(this).apply {
                text = "Пока нет сохранённых профилей. Импортируй .conf или создай профиль для своего сервера."
                textSize = 14f
                setTextColor(KszTheme.textBody)
                setPadding(dp(4), dp(18), dp(4), dp(18))
            })
            AlertDialog.Builder(this)
                .setTitle("Мои конфиги AmneziaWG")
                .setView(panel)
                 .setPositiveButton("Добавить файл") { _, _ -> startImport() }
                .setNegativeButton("Закрыть", null)
                .show()
            return
        }

        panel.addView(TextView(this).apply {
            text = "Сохранено: ${profiles.size} / 20 · конфиги зашифрованы локально"
            textSize = 12f
            setTextColor(KszTheme.textSecondary)
            setPadding(dp(2), dp(2), dp(2), dp(10))
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: AlertDialog
        profiles.forEach { profile ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = roundedBackground(KszTheme.surfaceRaised, dp(16), KszTheme.strokeSubtle, dp(1))
            }
            card.addView(TextView(this).apply {
                text = profile.displayName
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(KszTheme.textPrimary)
                maxLines = 2
            })
            val stateLabel = if (profile.lastSuccessfulAtMs > 0L) "Последний успешный запуск сохранён"
                else "Импортирован · ещё не отмечен успешный запуск"
            card.addView(TextView(this).apply {
                text = stateLabel
                textSize = 11f
                setTextColor(KszTheme.textSecondary)
                setPadding(0, dp(4), 0, dp(10))
            })
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(Button(this).apply {
                text = "Подключить"
                isAllCaps = false
                textSize = 12f
                minHeight = dp(44)
                minimumHeight = dp(44)
                setTextColor(KszTheme.ink)
                backgroundTintList = null
                background = roundedBackground(KszTheme.accentCyanBright, dp(12))
                setOnClickListener {
                    if (AmneziaWgController.isRunning()) {
                        showStatus("Сначала отключи текущий туннель.")
                    } else {
                        dialog.dismiss()
                        connect(profile.config, profile.displayName)
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
            actions.addView(Button(this).apply {
                text = "Ещё"
                isAllCaps = false
                textSize = 12f
                minHeight = dp(44)
                minimumHeight = dp(44)
                setTextColor(KszTheme.textBody)
                backgroundTintList = null
                background = roundedBackground(KszTheme.surfaceBlue, dp(12), KszTheme.strokeSubtle, dp(1))
                setOnClickListener {
                    // Rebuild the list after rename/delete instead of leaving a stale card visible.
                    dialog.dismiss()
                    showProfileActions(profile)
                }
            }, LinearLayout.LayoutParams(dp(82), dp(46)))
            card.addView(actions)
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            overScrollMode = android.view.View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(list)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, dp(420)))
        dialog = AlertDialog.Builder(this)
            .setTitle("Мои конфиги AmneziaWG")
            .setView(panel)
            .setNegativeButton("Закрыть", null)
             .setPositiveButton("Добавить файл") { _, _ -> startImport() }
            .create()
        dialog.show()
    }

    private fun showProfileActions(profile: SavedAmneziaProfilesStore.Profile) {
        val actions = arrayOf("Подключить", "Переименовать", "Удалить")
        AlertDialog.Builder(this)
            .setTitle(profile.displayName)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        if (AmneziaWgController.isRunning()) {
                            showStatus("Сначала отключи текущий туннель.")
                        } else {
                            connect(profile.config, profile.displayName)
                        }
                    }
                    1 -> {
                        val editor = EditText(this).apply {
                            setText(profile.displayName)
                            setSelection(text.length)
                            hint = "Название профиля"
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Переименовать конфиг")
                            .setView(editor)
                            .setNegativeButton("Отмена", null)
                            .setPositiveButton("Сохранить") { _, _ ->
                                runCatching {
                                    SavedAmneziaProfilesStore.rename(applicationContext, profile.id, editor.text.toString())
                                }.onSuccess {
                                    refreshSavedLabel()
                                    showProfilesDialog()
                                }.onFailure { showStatus("Не удалось переименовать: ${it.message ?: it.javaClass.simpleName}") }
                            }
                            .show()
                    }
                    2 -> AlertDialog.Builder(this)
                        .setTitle("Удалить профиль?")
                        .setMessage("«${profile.displayName}» будет удалён из зашифрованного хранилища KSZ.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Удалить") { _, _ ->
                            runCatching {
                                val removed = SavedAmneziaProfilesStore.delete(applicationContext, profile.id)
                                check(removed) { "Профиль уже отсутствует в хранилище" }
                                // The legacy quick-connect slot is separate from the profile library.
                                // Clear it only when it points to this exact deleted config.
                                SavedAmneziaConfigStore.clearIfMatches(applicationContext, profile.config)
                            }.onSuccess {
                                refreshSavedLabel()
                                showProfilesDialog()
                            }.onFailure { showStatus("Не удалось удалить: ${it.message ?: it.javaClass.simpleName}") }
                        }
                        .show()
                }
            }
            .show()
    }

    private fun whitelistSourcesLabel(): String {
        val count = runCatching { SavedWhitelistSourcesStore.list(applicationContext).size }.getOrDefault(0)
        return "Белые списки · источники ($count)"
    }

    private fun showWhitelistSourcesDialog() {
        val sources = runCatching { SavedWhitelistSourcesStore.list(applicationContext) }.getOrElse {
            showStatus("Не удалось открыть реестр источников: ${it.message ?: it.javaClass.simpleName}")
            return
        }
        val labels = sources.map { "${it.name} · ${it.format.name} · ${whitelistPurposeLabel(it.purpose)}" }.toTypedArray()
        val builder = AlertDialog.Builder(this)
            .setTitle("Белые списки KSZ")
            .setItems(labels) { _, index -> showWhitelistSourceActions(sources[index]) }
            .setPositiveButton("Добавить источник") { _, _ -> showAddWhitelistSourceDialog() }
            .setNeutralButton("Добавить MTS community feed") { _, _ ->
                val source = com.kotestrategyz.core.WhitelistSource(
                    id = "ru-mts-community-cidr",
                    name = "RU mobile allowlist research · MTS sample",
                    manifestUrl = "https://raw.githubusercontent.com/escapingworm/russia-whitelist/refs/heads/main/ru-whitelist-cidr.txt",
                    maintainer = "escapingworm",
                    license = "MIT",
                    tier = com.kotestrategyz.core.WhitelistSourceTier.COMMUNITY,
                    format = com.kotestrategyz.core.WhitelistSourceFormat.CIDR_TEXT,
                    purpose = com.kotestrategyz.core.WhitelistPurpose.UNCLASSIFIED,
                )
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            SavedWhitelistSourcesStore.upsertCommunity(applicationContext, source)
                        }
                    }
                    result.onFailure {
                        showStatus("Не удалось добавить MTS community feed: ${it.message ?: it.javaClass.simpleName}")
                    }.onSuccess {
                        refreshWhitelistSourcesLabel()
                        showStatus("MTS community feed добавлен. Он остаётся COMMUNITY и UNCLASSIFIED; маршруты не меняются.")
                    }
                }
            }
            .setNegativeButton("Закрыть", null)
        if (sources.isEmpty()) {
            builder.setMessage(
                "Пока нет источников. Добавь HTTPS-ссылку на Amnezia JSON, доменный список, CIDR или манифест KSZ. Все пользовательские источники получают уровень COMMUNITY."
            )
        } else {
            builder.setMessage(
                "Источники: ${sources.size}. Обновление сначала загружает и проверяет данные. Сохранение снимка не меняет маршруты VPN."
            )
        }
        builder.show()
    }

    private fun showWhitelistSourceActions(source: com.kotestrategyz.core.WhitelistSource) {
        AlertDialog.Builder(this)
            .setTitle(source.name)
            .setItems(arrayOf("Обновить и проверить", "Изменить назначение данных", "Предпросмотр AWG-маршрутов", "Удалить источник")) { _, which ->
                when (which) {
                    0 -> refreshWhitelistSource(source)
                    1 -> showWhitelistPurposeDialog(source)
                    2 -> previewAwgRoutes(source)
                    3 -> AlertDialog.Builder(this)
                        .setTitle("Удалить источник?")
                        .setMessage("Источник «${source.name}» и его сохранённый снимок будут удалены. Маршруты VPN не изменятся.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Удалить") { _, _ ->
                            lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    SavedWhitelistSnapshotsStore.delete(applicationContext, source.id)
                                    SavedWhitelistSourcesStore.delete(applicationContext, source.id)
                                }
                                refreshWhitelistSourcesLabel()
                                showStatus("Источник удалён.")
                            }
                        }
                        .show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Build a read-only AllowedIPs diff. This action never restarts or edits the live tunnel. */
    private fun previewAwgRoutes(source: com.kotestrategyz.core.WhitelistSource) {
        if (!AmneziaWgController.isRunning()) {
            showStatus("Для предпросмотра нужен активный AWG-туннель.")
            return
        }
        showStatus("Готовлю предварительный план маршрутов…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val snapshot = SavedWhitelistSnapshotsStore.get(applicationContext, source.id)
                        ?: error("WHITELIST_SNAPSHOT_NOT_FOUND")
                    val active = SavedAmneziaConfigStore.load(applicationContext)?.text
                        ?: error("AWG_LAST_GOOD_CONFIG_NOT_FOUND")
                    com.kotestrategyz.core.WhitelistAwgConfigPlanner.plan(active, snapshot.rules).getOrThrow()
                }
            }
            result.onFailure { error ->
                showStatus("План не построен: ${error.message ?: error.javaClass.simpleName}")
            }.onSuccess { plan ->
                val added = plan.addedCidrs.take(40)
                val message = buildString {
                    append("Источник: ${source.name}\n")
                    append("Назначение: ${whitelistPurposeLabel(source.purpose)}\n")
                    append("Новых CIDR: ${plan.addedCidrs.size}\n")
                    append("Уже присутствуют: ${plan.unchangedCidrs.size}\n\n")
                    if (added.isNotEmpty()) {
                        append("Будут добавлены в AllowedIPs:\n")
                        append(added.joinToString("\n"))
                        if (plan.addedCidrs.size > added.size) append("\n… и ещё ${plan.addedCidrs.size - added.size}")
                    } else {
                        append("Новых CIDR нет: текущий AllowedIPs уже содержит все правила снимка.")
                    }
                    append("\n\nПеред применением KSZ проверит, что пробный IP входит и в новый, и в предыдущий AllowedIPs. После отдельного подтверждения туннель перезапустится, пройдёт handshake и TLS-проверку через AWG; при сбое будет выполнен откат.")
                }
                val previewForm = LinearLayout(this@AmneziaWgActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), dp(4))
                }
                previewForm.addView(TextView(this@AmneziaWgActivity).apply {
                    text = message
                    textSize = 13f
                    setTextColor(KszTheme.textBody)
                })
                previewForm.addView(TextView(this@AmneziaWgActivity).apply {
                    text = "Проверка пробного узла · введи IP, который должен идти через AWG"
                    textSize = 12f
                    setTextColor(KszTheme.textSecondarySoft)
                    setPadding(0, dp(14), 0, dp(4))
                })
                val probeInput = EditText(this@AmneziaWgActivity).apply {
                    hint = "Например: 1.1.1.1 или 2606:4700:4700::1111"
                    setSingleLine(true)
                    inputType = InputType.TYPE_CLASS_TEXT
                    textSize = 14f
                    setTextColor(KszTheme.white)
                    setHintTextColor(KszTheme.slate)
                }
                previewForm.addView(probeInput, LinearLayout.LayoutParams(-1, dp(48)))
                val tlsNameInput = EditText(this@AmneziaWgActivity).apply {
                    hint = "TLS hostname / SNI, например cloudflare-dns.com"
                    setSingleLine(true)
                    setText("cloudflare-dns.com")
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    textSize = 14f
                    setTextColor(KszTheme.white)
                    setHintTextColor(KszTheme.slate)
                }
                previewForm.addView(tlsNameInput, LinearLayout.LayoutParams(-1, dp(48)))
                val probeResult = TextView(this@AmneziaWgActivity).apply {
                    text = "Проверка локальная: DNS-запросы не выполняются, конфиг и туннель не меняются."
                    textSize = 12f
                    setTextColor(KszTheme.textSecondarySoft)
                    setPadding(0, dp(8), 0, dp(2))
                }
                previewForm.addView(probeResult)
                val previewDialog = AlertDialog.Builder(this@AmneziaWgActivity)
                    .setTitle("Предпросмотр AWG · без применения")
                    .setView(ScrollView(this@AmneziaWgActivity).apply { addView(previewForm) })
                    .setPositiveButton("Проверить IP", null)
                    .setNeutralButton("Применить…", null)
                    .setNegativeButton("Закрыть", null)
                    .create()
                previewDialog.setOnShowListener {
                    previewDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        val target = com.kotestrategyz.core.AwgProbeTarget(
                            address = probeInput.text.toString().trim(),
                            tlsServerName = tlsNameInput.text.toString().trim(),
                        )
                        val candidateCovered = com.kotestrategyz.core.WhitelistAwgConfigPlanner
                            .isProbeTargetCovered(plan.configText, target.address).getOrNull() == true
                        val previousText = SavedAmneziaConfigStore.load(applicationContext)?.text
                        val previousCovered = previousText?.let {
                            com.kotestrategyz.core.WhitelistAwgConfigPlanner
                                .isProbeTargetCovered(it, target.address).getOrNull() == true
                        } == true
                        if (!candidateCovered || !previousCovered) {
                            probeResult.text = if (!candidateCovered) {
                                "Применение запрещено: пробный IP не покрывается кандидатным AllowedIPs."
                            } else {
                                "Применение запрещено: пробный IP не покрывается текущим профилем. Выбери адрес, доступный через оба профиля."
                            }
                            probeResult.setTextColor(KszTheme.warningSoft)
                            return@setOnClickListener
                        }
                        AlertDialog.Builder(this@AmneziaWgActivity)
                            .setTitle("Подтвердить замену AWG-конфига?")
                            .setMessage(
                                "KSZ временно перезапустит активный AWG-туннель с новым профилем. Затем проверит handshake и TLS к ${target.address}:${target.port} с именем ${target.tlsServerName} через VPN-интерфейс. При любой ошибке попробует восстановить предыдущий профиль и зависимые MTProto-маршруты. Не отключай приложение во время операции."
                            )
                            .setNegativeButton("Отмена", null)
                            .setPositiveButton("Применить и проверить") { _, _ ->
                                setBusy(true, "Применяю AWG-кандидат и проверяю соединение через туннель…")
                                lifecycleScope.launch {
                                    val applied = withContext(Dispatchers.IO) {
                                        com.kotestrategyz.core.AwgConfigApplyCoordinator(
                                            AndroidAwgConfigRuntime(applicationContext),
                                        ).apply(plan.configText, true, target)
                                    }
                                    val statusText = when (applied.status) {
                                        com.kotestrategyz.core.AwgConfigApplyStatus.APPLIED ->
                                            "AWG-конфиг применён: handshake и TLS через VPN подтверждены."
                                        com.kotestrategyz.core.AwgConfigApplyStatus.CANDIDATE_FAILED_ROLLED_BACK ->
                                            "Новый конфиг не прошёл проверку. Предыдущий профиль восстановлен и проверен. Причина: ${applied.reason ?: "неизвестна"}."
                                        com.kotestrategyz.core.AwgConfigApplyStatus.ROLLBACK_FAILED ->
                                            "КРИТИЧНО: не удалось подтвердить полный откат AWG. Проверь состояние туннеля вручную. Код: ${applied.reason ?: "ROLLBACK_FAILED"}."
                                        com.kotestrategyz.core.AwgConfigApplyStatus.TUNNEL_NOT_UP ->
                                            "Операция отменена: AWG-туннель уже не активен."
                                        com.kotestrategyz.core.AwgConfigApplyStatus.PREVIOUS_CONFIG_UNAVAILABLE ->
                                            "Операция отменена: нет подтверждённого сохранённого профиля для отката."
                                        com.kotestrategyz.core.AwgConfigApplyStatus.APPROVAL_REQUIRED ->
                                            "Операция не подтверждена."
                                        com.kotestrategyz.core.AwgConfigApplyStatus.CANDIDATE_REJECTED ->
                                            "Кандидат отклонён до перезапуска: ${applied.reason ?: "проверка не пройдена"}."
                                    }
                                    setBusy(false, statusText)
                                    refreshSavedLabel()
                                }
                            }
                            .show()
                    }
                    previewDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val target = probeInput.text.toString()
                        val checked = com.kotestrategyz.core.WhitelistAwgConfigPlanner
                            .isProbeTargetCovered(plan.configText, target)
                        val error = checked.exceptionOrNull()?.message
                        probeResult.text = when {
                            checked.isSuccess && checked.getOrThrow() ->
                                "✓ IP покрывается AllowedIPs кандидата. Это только проверка конфигурации, не реальный сетевой probe."
                            checked.isSuccess ->
                                "✕ IP не попадает ни в один AllowedIPs кандидата. Не использовать его для проверки через этот конфиг."
                            error == "AWG_PROBE_TARGET_MUST_BE_LITERAL_IP" ->
                                "✕ Нужен буквальный IPv4 или IPv6-адрес. Домены не разрешаются."
                            else -> "✕ Не удалось проверить адрес: ${error ?: "неверный формат"}"
                        }
                        probeResult.setTextColor(
                            if (checked.isSuccess && checked.getOrThrow()) KszTheme.successBright
                            else KszTheme.warningSoft
                        )
                    }
                }
                previewDialog.show()
            }
        }
    }
    private fun whitelistPurposeLabel(purpose: com.kotestrategyz.core.WhitelistPurpose): String =
        when (purpose) {
            com.kotestrategyz.core.WhitelistPurpose.DIRECT_BYPASS -> "Обход блокировок · DIRECT_BYPASS"
            com.kotestrategyz.core.WhitelistPurpose.ALLOW_ONLY -> "Только разрешённые адреса · ALLOW_ONLY"
            com.kotestrategyz.core.WhitelistPurpose.DPI_BLOCKLIST -> "DPI-блок-лист · DPI_BLOCKLIST"
            com.kotestrategyz.core.WhitelistPurpose.UNCLASSIFIED -> "Не классифицирован · безопасно, без маршрутов"
        }

    private fun showWhitelistPurposeDialog(source: com.kotestrategyz.core.WhitelistSource) {
        val purposes = com.kotestrategyz.core.WhitelistPurpose.values()
        val labels = purposes.map { whitelistPurposeLabel(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Назначение · ${source.name}")
            .setMessage("Изменение назначения удалит прежний сохранённый снимок этого источника. Новый снимок нужно будет загрузить и проверить заново. Никакие маршруты AWG не изменяются.")
            .setSingleChoiceItems(labels, purposes.indexOf(source.purpose).coerceAtLeast(0)) { dialog, which ->
                if (purposes[which] == source.purpose) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                val updated = source.copy(purpose = purposes[which])
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            SavedWhitelistSnapshotsStore.delete(applicationContext, source.id)
                            SavedWhitelistSourcesStore.upsertCommunity(applicationContext, updated)
                        }
                    }
                    result.onSuccess {
                        dialog.dismiss()
                        refreshWhitelistSourcesLabel()
                        showStatus("Назначение обновлено. Старый снимок удалён; загружаю и проверяю новый.")
                        refreshWhitelistSource(updated)
                    }.onFailure { error ->
                        showStatus("Не удалось изменить назначение: ${error.message ?: error.javaClass.simpleName}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun refreshWhitelistSourcesLabel() {
        if (::whitelistAction.isInitialized) whitelistAction.text = whitelistSourcesLabel()
    }

    private fun refreshWhitelistSource(source: com.kotestrategyz.core.WhitelistSource) {
        if (AmneziaWgController.isRunning()) {
            showStatus("Источник можно обновить при активном AWG, но его маршруты не будут изменены.")
        } else {
            showStatus("Загружаю и проверяю источник «${source.name}»…")
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val registry = com.kotestrategyz.core.WhitelistSourceRegistry(
                    SavedWhitelistSourcesStore.list(applicationContext)
                )
                com.kotestrategyz.core.WhitelistRepository(registry)
                    .load(source.id, System.currentTimeMillis())
            }
            val candidate = result.snapshot
            if (!result.isSuccess || candidate == null) {
                showStatus("Источник не прошёл проверку: ${result.error ?: "неизвестная ошибка"}")
                return@launch
            }
            val previousResult = withContext(Dispatchers.IO) {
                runCatching { SavedWhitelistSnapshotsStore.get(applicationContext, source.id) }
            }
            val previous = previousResult.getOrElse {
                showStatus("Не удалось прочитать сохранённый снимок: ${it.message ?: it.javaClass.simpleName}")
                return@launch
            }
            // Up to 50k rules may be compared here. Keep all hashing/counting off
            // the UI thread and avoid intermediate map()/set-subtraction collections.
            val (added, removed) = withContext(Dispatchers.Default) {
                val oldKeys = previous?.rules.orEmpty().mapTo(HashSet()) { it.type to it.value }
                val newKeys = candidate.rules.mapTo(HashSet()) { it.type to it.value }
                newKeys.count { it !in oldKeys } to oldKeys.count { it !in newKeys }
            }
            val message = buildString {
                append("Проверка формата и целостности пройдена.\n")
                append("Назначение: ${whitelistPurposeLabel(candidate.purpose)}\n")
                append("Правил: ${candidate.rules.size}\n")
                append("Новых: $added · удалённых: $removed\n")
                append("Ревизия: ${candidate.revision.take(32)}\n\n")
                append("Источник остаётся COMMUNITY. Проверка доступности реальных сервисов через операторов не выполнялась. Сохранение снимка не применяет и не меняет маршруты AWG.")
            }
            AlertDialog.Builder(this@AmneziaWgActivity)
                .setTitle("Предпросмотр белого списка")
                .setMessage(message)
                .setPositiveButton("Сохранить снимок") { _, _ ->
                    lifecycleScope.launch saveSnapshot@{
                        val saveResult = withContext(Dispatchers.IO) {
                            runCatching { SavedWhitelistSnapshotsStore.upsert(applicationContext, candidate) }
                        }
                        val saved = saveResult.getOrElse {
                            showStatus("Не удалось сохранить снимок: ${it.message ?: it.javaClass.simpleName}")
                            return@saveSnapshot
                        }
                        showStatus(if (saved) {
                            "Снимок источника сохранён зашифрованно. Маршруты не изменены."
                        } else {
                            "Этот снимок уже сохранён или обновление устарело. Маршруты не изменены."
                        })
                    }
                }
                .setNegativeButton("Не сохранять", null)
                .show()
        }
    }

    private fun showAddWhitelistSourceDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(6), dp(20), dp(4))
        }
        fun field(hintText: String, initial: String = "") = EditText(this).apply {
            hint = hintText
            setSingleLine(true)
            setText(initial)
            textSize = 14f
            setTextColor(KszTheme.white)
            setHintTextColor(KszTheme.slate)
        }
        val idInput = field("ID: community-feed")
        val nameInput = field("Название источника")
        val urlInput = field("HTTPS URL без логина и пароля")
        val maintainerInput = field("Автор или сопровождающий")
        val licenseInput = field("Лицензия (например, GPL-3.0)")
        val formats = com.kotestrategyz.core.WhitelistSourceFormat.values()
        val purposes = com.kotestrategyz.core.WhitelistPurpose.values()
        val purposeLabels = purposes.map { whitelistPurposeLabel(it) }.toTypedArray()
        val purposeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@AmneziaWgActivity, android.R.layout.simple_spinner_dropdown_item, purposeLabels)
            setSelection(purposes.indexOf(com.kotestrategyz.core.WhitelistPurpose.UNCLASSIFIED))
        }
        val formatLabels = arrayOf("KSZ JSON-манифест", "Amnezia JSON", "Домены · по строкам", "CIDR · по строкам")
        val formatSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@AmneziaWgActivity,
                android.R.layout.simple_spinner_dropdown_item,
                formatLabels,
            )
        }
        listOf(idInput, nameInput, urlInput, maintainerInput, licenseInput).forEach {
            form.addView(it, LinearLayout.LayoutParams(-1, dp(48)))
        }
        form.addView(TextView(this).apply {
            text = "Формат данных"
            textSize = 12f
            setTextColor(KszTheme.textSecondarySoft)
            setPadding(0, dp(8), 0, dp(3))
        })
        form.addView(formatSpinner, LinearLayout.LayoutParams(-1, dp(48)))
        form.addView(TextView(this).apply {
            text = "Назначение данных (не формат файла)"
            textSize = 12f
            setTextColor(KszTheme.textSecondarySoft)
            setPadding(0, dp(8), 0, dp(3))
        })
        form.addView(purposeSpinner, LinearLayout.LayoutParams(-1, dp(48)))
        form.addView(TextView(this).apply {
            text = "Назначение определяет смысл данных, но пока не меняет маршруты AWG. Для обхода допускается только DIRECT_BYPASS после отдельной проверки и подтверждения."
            textSize = 11f
            setTextColor(KszTheme.textSecondarySoft)
            setPadding(0, dp(7), 0, 0)
        })
        form.addView(TextView(this).apply {
            text = "Новый источник всегда получает уровень COMMUNITY. Повысить его до KSZ_VERIFIED можно только после отдельной проверки KSZ."
            textSize = 11f
            setTextColor(KszTheme.textSecondarySoft)
            setPadding(0, dp(8), 0, 0)
        })
        val scroll = ScrollView(this).apply { addView(form) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Добавить источник белого списка")
            .setView(scroll)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val source = com.kotestrategyz.core.WhitelistSource(
                        id = idInput.text.toString().trim(),
                        name = nameInput.text.toString().trim(),
                        manifestUrl = urlInput.text.toString().trim(),
                        maintainer = maintainerInput.text.toString().trim(),
                        license = licenseInput.text.toString().trim(),
                        tier = com.kotestrategyz.core.WhitelistSourceTier.COMMUNITY,
                        format = formats[formatSpinner.selectedItemPosition],
                        purpose = purposes[purposeSpinner.selectedItemPosition],
                    )
                    com.kotestrategyz.core.WhitelistSourceRegistry(listOf(source))
                    SavedWhitelistSourcesStore.upsertCommunity(applicationContext, source)
                    refreshWhitelistSourcesLabel()
                    dialog.dismiss()
                    showStatus("Источник добавлен как COMMUNITY. Загружаю его для проверки.")
                    refreshWhitelistSource(source)
                } catch (error: Exception) {
                    showStatus("Не удалось добавить источник: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
        dialog.show()
    }

    private fun showConfigBuilderDialog() {
        val fields = LinkedHashMap<String, EditText>()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun addField(key: String, label: String, hint: String, initial: String = "", numeric: Boolean = false) {
            form.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(KszTheme.textSecondarySoft)
                setPadding(0, dp(8), 0, dp(3))
            })
            val edit = EditText(this).apply {
                setSingleLine(true)
                setText(initial)
                this.hint = hint
                textSize = 14f
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
                setTextColor(KszTheme.white)
                setHintTextColor(KszTheme.slate)
            }
            fields[key] = edit
            form.addView(edit, LinearLayout.LayoutParams(-1, dp(46)))
        }
        addField("name", "Название профиля", "Например: Мой сервер", "Новый профиль")
        addField("endpoint", "Сервер · адрес:порт", "vpn.example.com:51820")
        addField("server_key", "Публичный ключ сервера", "Base64 public key")
        addField("psk", "PresharedKey · необязательно", "Base64 PSK", "")
        addField("address", "Адрес клиента", "10.8.0.2/32")
        addField("dns", "DNS", "1.1.1.1")
        addField("allowed", "Разрешённые IP", "0.0.0.0/0, ::/0", "0.0.0.0/0, ::/0")
        addField("jc", "Jc", "1–128", "5", true)
        addField("jmin", "Jmin", "1–1279", "64", true)
        addField("jmax", "Jmax", "больше Jmin, максимум 1280", "1024", true)
        addField("s1", "S1", "0–1132", "64", true)
        addField("s2", "S2", "0–1188; не равно S1 + 56", "64", true)
        addField("h1", "H1", "Уникальное число", "", true)
        addField("h2", "H2", "Уникальное число", "", true)
        addField("h3", "H3", "Уникальное число", "", true)
        addField("h4", "H4", "Уникальное число", "", true)
        addField("mtu", "MTU", "576–9000", "1280", true)
        addField("keepalive", "PersistentKeepalive", "0–65535", "25", true)

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(form)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Создать клиентский AWG-конфиг")
            .setView(scroll)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Создать", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val generated = AmneziaWgConfigGenerator.generate(
                        AmneziaWgConfigGenerator.Input(
                            endpoint = fields.getValue("endpoint").text.toString(),
                            serverPublicKey = fields.getValue("server_key").text.toString(),
                            clientAddress = fields.getValue("address").text.toString(),
                            dns = fields.getValue("dns").text.toString(),
                            allowedIps = fields.getValue("allowed").text.toString(),
                            presharedKey = fields.getValue("psk").text.toString(),
                            jc = fields.getValue("jc").text.toString(),
                            jmin = fields.getValue("jmin").text.toString(),
                            jmax = fields.getValue("jmax").text.toString(),
                            s1 = fields.getValue("s1").text.toString(),
                            s2 = fields.getValue("s2").text.toString(),
                            h1 = fields.getValue("h1").text.toString(),
                            h2 = fields.getValue("h2").text.toString(),
                            h3 = fields.getValue("h3").text.toString(),
                            h4 = fields.getValue("h4").text.toString(),
                            mtu = fields.getValue("mtu").text.toString(),
                            persistentKeepalive = fields.getValue("keepalive").text.toString(),
                        )
                    )
                    val profileName = fields.getValue("name").text.toString().ifBlank { "Новый AWG-профиль" }
                    val profile = SavedAmneziaProfilesStore.upsert(applicationContext, generated.config, profileName)
                    KszEventLog.record(applicationContext, "awg_profile_generated", details = mapOf(
                        "profile_id" to profile.id,
                        "storage" to "encrypted_local",
                        "generator" to "client_awg_v1",
                    ))
                    refreshSavedLabel()
                    dialog.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle("Ключ клиента создан")
                        .setMessage(
                            "Профиль сохранён зашифрованным на телефоне. Сначала добавь этот публичный ключ на своём AWG-сервере, назначь адресу клиента доступ и только потом подключай профиль.\n\nПубличный ключ клиента:\n${generated.clientPublicKey}\n\nГенератор создаёт базовый профиль AmneziaWG 1.x (Jc/Jmin/Jmax/S1/S2/H1-H4). Параметры S/H должны совпадать с сервером. Для AWG 2.x/3.x с S3/S4, I1-I5 или HeaderProtectionKey пока импортируй готовый серверный .conf."
                        )
                        .setPositiveButton("Скопировать public key") { _, _ ->
                            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("AmneziaWG client public key", generated.clientPublicKey))
                            showStatus("Публичный ключ скопирован. Добавь его на сервере.")
                        }
                        .setNegativeButton("Готово", null)
                        .show()
                } catch (error: Exception) {
                    showStatus("Не удалось создать конфиг: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
        dialog.show()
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

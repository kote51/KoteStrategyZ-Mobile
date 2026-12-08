package com.kotestrategyz.android

import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** KSZ screen for importing and controlling a real AmneziaWG tunnel. */
class AmneziaWgActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private var pendingConfig: String? = null
    private var busy = false
    private var statusRefreshJob: Job? = null
    private var statusPinned = false

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            statusPinned = false
            readAndAuthorize(uri)
        } else {
            showStatus("Файл не выбран. Нажми «Импортировать конфиг», чтобы повторить.")
        }
    }

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            pendingConfig?.let { config ->
                pendingConfig = null
                connect(config)
            } ?: showStatus("Конфигурация потеряна. Импортируй файл ещё раз.")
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
            setPadding(24, 28, 24, 24)
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        val eyebrow = TextView(this).apply {
            text = "KOTESTRATEGYZ  /  VPN TUNNEL"
            textSize = 11f
            setTextColor(Color.rgb(50, 216, 244))
        }
        val heading = TextView(this).apply {
            text = "AmneziaWG"
            textSize = 27f
            setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 12)
        }
        status = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.rgb(174, 193, 214))
            gravity = Gravity.CENTER
            text = "Выбери конфигурацию AmneziaWG в формате .conf"
        }
        action = Button(this).apply {
            text = "Импортировать конфиг (.conf)"
            isAllCaps = false
            setOnClickListener {
                if (AmneziaWgController.isRunning()) {
                    statusPinned = false
                    disconnect()
                } else {
                    statusPinned = false
                    status.text = "Открываю выбор файла…"
                    filePicker.launch(arrayOf("*/*"))
                }
            }
        }
        root.addView(eyebrow)
        root.addView(heading)
        root.addView(status, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(action, LinearLayout.LayoutParams(-1, 56))
        setContentView(root)
    }

    private fun readAndAuthorize(uri: Uri) {
        status.text = "Файл выбран. Читаю и проверяю конфигурацию…"
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val fileName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    } ?: "выбранный файл"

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
                    status.text = "Конфиг «$fileName» прочитан и проверен. Запрашиваю разрешение VPN…"
                    val permission = AmneziaWgController.authorizationIntent(this@AmneziaWgActivity)
                    if (permission != null) {
                        pendingConfig = config
                        vpnPermission.launch(permission)
                    } else {
                        connect(config)
                    }
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    showStatus("Импорт не выполнен: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun connect(config: String) {
        statusPinned = false
        setBusy(true, "Конфиг проверен. Запускаю AmneziaWG…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.connect(this@AmneziaWgActivity, config)
                withContext(Dispatchers.Main) {
                    setBusy(false, "AmneziaWG запущен")
                    refreshState()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    setBusy(false, "Ошибка запуска")
                    refreshState()
                    showStatus("Не удалось запустить AmneziaWG: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun disconnect() {
        statusPinned = false
        setBusy(true, "Отключаю AmneziaWG…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.disconnect()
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
        val state = withContext(Dispatchers.IO) {
            val connected = AmneziaWgController.isRunning()
            connected to if (connected) AmneziaWgController.lastHandshakeEpochSeconds() else -3L
        }
        if (busy || statusPinned) return
        val (connected, handshake) = state
        if (!connected || handshake == -3L) {
            status.text = "Туннель отключён. Импортируй свой файл конфигурации .conf."
            action.text = "Импортировать конфиг (.conf)"
            return
        }
        action.text = "Отключить AmneziaWG"
        status.text = when {
            handshake == 0L -> "Туннель поднят. Ожидаю первый handshake от peer…"
            handshake == -1L -> "Туннель поднят. Время handshake пока недоступно."
            handshake == -2L -> "Туннель поднят, но backend не смог прочитать handshake."
            handshake > 0L -> {
                val age = (System.currentTimeMillis() / 1000L - handshake).coerceAtLeast(0L)
                "AmneziaWG активен · последний handshake $age сек. назад"
            }
            else -> "Туннель активен. Статус peer неизвестен."
        }
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        status.text = message
        action.isEnabled = !value
        if (value) action.text = "Подожди…"
    }

    private fun showStatus(value: String) {
        statusPinned = true
        status.text = value
        action.isEnabled = true
        action.text = "Импортировать конфиг (.conf)"
    }
}

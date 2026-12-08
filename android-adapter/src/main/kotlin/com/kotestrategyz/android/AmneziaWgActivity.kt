package com.kotestrategyz.android

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Minimal KSZ screen for importing and controlling a real AmneziaWG tunnel. */
class AmneziaWgActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private var pendingConfig: String? = null
    private var busy = false
    private var statusRefreshJob: Job? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readAndAuthorize(uri)
    }

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            pendingConfig?.let { config ->
                pendingConfig = null
                connect(config)
            }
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
            text = "Импортируй конфигурацию AmneziaWG (.conf)"
        }
        action = Button(this).apply {
            text = "Выбрать .conf"
            isAllCaps = false
            setOnClickListener {
                if (AmneziaWgController.isRunning()) disconnect()
                else filePicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
            }
        }
        root.addView(eyebrow)
        root.addView(heading)
        root.addView(status, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(action, LinearLayout.LayoutParams(-1, 56))
        setContentView(root)
    }

    private fun readAndAuthorize(uri: android.net.Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val config = contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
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
                    result.toString()
                } ?: throw IllegalStateException("Не удалось открыть файл")
                val permission = withContext(Dispatchers.Main) { AmneziaWgController.authorizationIntent(this@AmneziaWgActivity) }
                withContext(Dispatchers.Main) {
                    if (permission != null) {
                        pendingConfig = config
                        vpnPermission.launch(permission)
                    } else {
                        connect(config)
                    }
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    showStatus("Ошибка импорта: ${error.message}")
                }
            }
        }
    }

    private fun connect(config: String) {
        setBusy(true, "Проверяю конфигурацию и запускаю AWG…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.connect(this@AmneziaWgActivity, config)
                withContext(Dispatchers.Main) {
                    setBusy(false, "AmneziaWG подключён")
                    refreshState()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    setBusy(false, "Не удалось подключить: ${error.message}")
                    refreshState()
                }
            }
        }
    }

    private fun disconnect() {
        setBusy(true, "Отключаю…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.disconnect()
                withContext(Dispatchers.Main) {
                    setBusy(false, "AmneziaWG отключён")
                    renderState()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    setBusy(false, "Ошибка отключения: ${error.message}")
                    renderState()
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
        if (!::status.isInitialized || busy) return
        val state = withContext(Dispatchers.IO) {
            val connected = AmneziaWgController.isRunning()
            connected to if (connected) AmneziaWgController.lastHandshakeEpochSeconds() else -3L
        }
        if (busy) return
        val (connected, handshake) = state
        if (!connected || handshake == -3L) {
            status.text = "Туннель отключён. Импортируй свой файл конфигурации .conf."
            action.text = "Выбрать .conf"
            return
        }
        action.text = "Отключить"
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
        status.text = value
    }
}

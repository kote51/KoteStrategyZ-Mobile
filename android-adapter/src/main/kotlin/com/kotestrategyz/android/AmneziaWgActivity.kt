package com.kotestrategyz.android

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Minimal KSZ screen for importing and controlling a real AmneziaWG tunnel. */
class AmneziaWgActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private var pendingConfig: String? = null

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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(32, 48, 32, 32)
            setBackgroundColor(android.graphics.Color.rgb(7, 17, 31))
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(android.graphics.Color.WHITE)
            text = if (AmneziaWgController.isRunning()) "AmneziaWG подключён" else "Импортируй конфигурацию AmneziaWG (.conf)"
            gravity = Gravity.CENTER
        }
        action = Button(this).apply {
            text = if (AmneziaWgController.isRunning()) "Отключить" else "Выбрать .conf"
            setOnClickListener {
                if (AmneziaWgController.isRunning()) disconnect()
                else filePicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
            }
        }
        root.addView(status, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(action, LinearLayout.LayoutParams(-1, 56))
        setContentView(root)
    }

    private fun readAndAuthorize(uri: android.net.Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val config = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("Не удалось открыть файл")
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
        showStatus("Проверяю конфигурацию и запускаю AWG…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.connect(this@AmneziaWgActivity, config)
                withContext(Dispatchers.Main) {
                    showStatus("AmneziaWG подключён")
                    action.text = "Отключить"
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    showStatus("Не удалось подключить: ${error.message}")
                    action.text = "Выбрать .conf"
                }
            }
        }
    }

    private fun disconnect() {
        showStatus("Отключаю…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                AmneziaWgController.disconnect()
                withContext(Dispatchers.Main) {
                    showStatus("AmneziaWG отключён")
                    action.text = "Выбрать .conf"
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    showStatus("Ошибка отключения: ${error.message}")
                }
            }
        }
    }

    private fun showStatus(value: String) {
        status.text = value
        Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
    }
}

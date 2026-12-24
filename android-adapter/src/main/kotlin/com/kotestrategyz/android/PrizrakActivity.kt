package com.kotestrategyz.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Experimental Prizrak profile and lifecycle screen. */
class PrizrakActivity : Activity() {
    private lateinit var profileStatus: TextView
    private val preferences by lazy { getSharedPreferences(PREFERENCES, MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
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
            text = "Экспериментальный сетевой движок KSZ"
            textSize = 14f
            setTextColor(0xFF9FB2C8.toInt())
            setPadding(0, dp(8), 0, dp(18))
        }, matchWrap())
        profileStatus = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFF4F8FC.toInt())
            setPadding(0, 0, 0, dp(18))
        }
        root.addView(profileStatus, matchWrap())
        addButton(root, "Импортировать JSON-профиль") { chooseConfig() }
        addButton(root, "Запустить Prizrak") { requestVpnPermissionAndStart() }
        addButton(root, "Остановить Prizrak") { stopPrizrak() }
        root.addView(TextView(this).apply {
            text = "Prizrak пока проходит интеграционную проверку. Не запускай его одновременно с AmneziaWG или DPI. При проблеме вернись к предыдущему методу."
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
        root.addView(button, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { bottomMargin = dp(10) })
    }

    private fun chooseConfig() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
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
                    Toast.makeText(this, "Профиль Prizrak сохранён", Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(this, "Не удалось импортировать JSON: " + (it.message ?: "ошибка файла"), Toast.LENGTH_LONG).show()
                }
        } else if (requestCode == REQUEST_VPN_PERMISSION && resultCode == RESULT_OK) {
            startPrizrak()
        }
    }

    private fun readAndStoreConfig(uri: Uri) {
        val input = contentResolver.openInputStream(uri) ?: error("Файл недоступен")
        val bytes = input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_CONFIG_BYTES) { "Размер профиля превышает 1 MiB" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val json = String(bytes, Charsets.UTF_8)
        val root = JSONObject(json)
        require(root.length() > 0) { "Пустая конфигурация" }
        val tun = root.optJSONObject("tun")
        require(tun == null || !tun.has("file-descriptor")) {
            "Профиль не должен содержать системный TUN file-descriptor"
        }
        check(preferences.edit().putString(KEY_CONFIG, json).commit()) {
            "Не удалось сохранить профиль"
        }
        val displayName = uri.lastPathSegment?.substringAfterLast('/')?.take(64)
            ?.takeIf { it.isNotBlank() } ?: "JSON-профиль"
        preferences.edit().putString(KEY_NAME, displayName).apply()
    }

    private fun requestVpnPermissionAndStart() {
        if (preferences.getString(KEY_CONFIG, null).isNullOrBlank()) {
            Toast.makeText(this, "Сначала импортируй JSON-профиль", Toast.LENGTH_SHORT).show()
            return
        }
        val consent = VpnService.prepare(this)
        if (consent != null) startActivityForResult(consent, REQUEST_VPN_PERMISSION)
        else startPrizrak()
    }

    private fun startPrizrak() {
        val config = preferences.getString(KEY_CONFIG, null)
        if (config.isNullOrBlank()) {
            Toast.makeText(this, "Сначала импортируй JSON-профиль", Toast.LENGTH_SHORT).show()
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
            "Сохранённый профиль: " + name + "\nКонфигурация хранится в приватном хранилище приложения."
        }
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFERENCES = "ksz_prizrak"
        private const val KEY_CONFIG = "config_json"
        private const val KEY_NAME = "config_name"
        private const val REQUEST_CONFIG = 7301
        private const val REQUEST_VPN_PERMISSION = 7302
        private const val MAX_CONFIG_BYTES = 1 shl 20
    }
}

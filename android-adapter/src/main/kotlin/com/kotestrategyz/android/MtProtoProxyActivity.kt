package com.kotestrategyz.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.graphics.Color
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MtProtoProxyActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var share: Button
    private val prefs by lazy { getSharedPreferences(MtProtoProxyService.PREFS, Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 10, 20)
        window.navigationBarColor = Color.rgb(5, 10, 20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(22))
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        setContentView(root)
        root.addView(TextView(this).apply {
            text = "KOTESTRATEGYZ  /  TELEGRAM"
            textSize = 12f
            setTextColor(Color.rgb(50, 216, 244))
        })
        root.addView(TextView(this).apply {
            text = "Локальный MTProto"
            textSize = 25f
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, dp(12))
        })
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(159, 178, 200))
        }
        root.addView(status)
        action = Button(this).apply {
            isAllCaps = false
            text = "Запустить и проверить"
            setOnClickListener { startProxy() }
        }
        root.addView(action, match(dp(54)))
        share = Button(this).apply {
            isAllCaps = false
            text = "Добавить прокси в Telegram"
            isEnabled = false
            setOnClickListener { openTelegram() }
        }
        root.addView(share, match(dp(54)))
        refresh()
    }

    private fun startProxy() {
        if (MtProtoProxyService.state == MtProtoProxyService.STATE_RUNNING) {
            refresh()
            return
        }
        action.isEnabled = false
        status.text = "Запускаю сервер и проверяю настоящий MTProto handshake…"
        val intent = Intent(this, MtProtoProxyService::class.java).setAction(MtProtoProxyService.ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ContextCompat.startForegroundService(this, intent)
            else startService(intent)
        } catch (error: Exception) {
            action.isEnabled = true
            status.text = "Не удалось запустить службу: " + error.message
            return
        }
        lifecycleScope.launch {
            repeat(40) {
                delay(500)
                refresh()
                if (MtProtoProxyService.state == MtProtoProxyService.STATE_RUNNING ||
                    MtProtoProxyService.state == MtProtoProxyService.STATE_FAILED) return@launch
            }
            if (MtProtoProxyService.state == MtProtoProxyService.STATE_STARTING) {
                status.text = "Проверка ещё выполняется. Обнови состояние через повторный вход."
                action.isEnabled = true
            }
        }
    }

    private fun refresh() {
        when (MtProtoProxyService.state) {
            MtProtoProxyService.STATE_RUNNING -> {
                status.text = "Локальный сервер запущен. Внешний relay прошёл проверку MTProto handshake."
                action.text = "Остановить MTProto"
                action.isEnabled = true
                action.setOnClickListener { stopProxy() }
                share.isEnabled = true
            }
            MtProtoProxyService.STATE_STARTING -> {
                status.text = "Запуск и проверка MTProto relay…"
                action.text = "Проверяю…"
                action.isEnabled = false
                share.isEnabled = false
            }
            MtProtoProxyService.STATE_FAILED -> {
                status.text = "Не удалось запустить: " + (MtProtoProxyService.failure ?: "неизвестная ошибка")
                action.text = "Повторить запуск"
                action.isEnabled = true
                action.setOnClickListener { startProxy() }
                share.isEnabled = false
            }
            else -> {
                status.text = "Сервер остановлен. Для запуска сначала включи основной KSZ VPN."
                action.text = "Запустить и проверить"
                action.isEnabled = true
                action.setOnClickListener { startProxy() }
                share.isEnabled = false
            }
        }
    }

    private fun stopProxy() {
        startService(Intent(this, MtProtoProxyService::class.java).setAction(MtProtoProxyService.ACTION_STOP))
        lifecycleScope.launch { delay(300); refresh() }
    }

    private fun openTelegram() {
        val secret = MtProtoSecretStore(prefs).loadOrCreate()
        val link = MtProtoProxySettings(secretHex = secret).telegramDeepLink()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        } catch (_: Exception) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, link)
            }
            startActivity(Intent.createChooser(send, "Добавить MTProto в Telegram"))
        }
    }

    private fun match(height: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, height
    ).apply { topMargin = dp(14) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onResume() { super.onResume(); refresh() }
}

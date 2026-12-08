package com.kotestrategyz.android

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.kotestrategyz.core.IpFamilyAutoController
import com.kotestrategyz.core.IpFamilyMode
import java.util.concurrent.Executors

/**
 * On-device network diagnostics. Probes are explicitly bound to validated
 * physical networks and never use a TRANSPORT_VPN network.
 */
class NetworkDiagnosticsActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView
    private lateinit var modeGroup: RadioGroup
    private val prefs by lazy {
        getSharedPreferences("ksz_network_settings", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 10, 20)
        window.navigationBarColor = Color.rgb(5, 10, 20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        root.addView(text("KSZ / NETWORK LAB", 12, Color.rgb(50, 216, 244), true))
        root.addView(text("Сеть и диагностика", 26, Color.WHITE, true).apply {
            setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(text(
            "Проверки DNS, TCP и TLS выполняются отдельно для IPv4 и IPv6 через физическую сеть. VPN-транспорт исключён.",
            14, Color.rgb(159, 178, 200), false
        ))

        root.addView(text("РЕЖИМ IP-СЕМЕЙСТВА", 11, Color.rgb(255, 181, 71), true).apply {
            setPadding(0, dp(24), 0, dp(8))
        })
        modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modes = listOf(
            "auto_failover" to "Авто + переключение при сбое",
            "auto" to "Авто по задержке",
            "ipv4" to "Только IPv4",
            "ipv6" to "Только IPv6",
        )
        modes.forEach { (value, label) ->
            modeGroup.addView(RadioButton(this).apply {
                id = ViewGroup.generateViewId()
                tag = value
                text = label
                textSize = 14f
                setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(50, 216, 244))
                isChecked = prefs.getString("ksz_ip_family_mode", "auto_failover") == value
            })
        }
        modeGroup.setOnCheckedChangeListener { group, checkedId ->
            val selected = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            prefs.edit().putString("ksz_ip_family_mode", selected.tag as String).apply()
            output.text = "Режим сохранён: ${selected.text}\nЗапусти диагностику, чтобы проверить доступность."
        }
        root.addView(modeGroup)

        val run = Button(this).apply {
            text = "Запустить диагностику"
            isAllCaps = false
            setTextColor(Color.rgb(7, 17, 31))
            setBackgroundColor(Color.rgb(50, 216, 244))
            setOnClickListener { runDiagnostics() }
        }
        root.addView(run, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(18) })

        output = text("Ожидаю запуска проверки…", 13, Color.WHITE, false).apply {
            setPadding(0, dp(20), 0, 0)
            gravity = Gravity.START
        }
        root.addView(output)
    }

    private fun runDiagnostics() {
        output.text = "Проверяю физические сети…"
        executor.execute {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val networks = cm.allNetworks.filter { network ->
                val caps = cm.getNetworkCapabilities(network)
                caps != null &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            if (networks.isEmpty()) {
                show("Нет подтверждённой физической сети с доступом в Интернет.")
                return@execute
            }
            val mode = when (prefs.getString("ksz_ip_family_mode", "auto_failover")) {
                "auto" -> IpFamilyMode.AUTO
                "ipv4" -> IpFamilyMode.IPV4_ONLY
                "ipv6" -> IpFamilyMode.IPV6_ONLY
                else -> IpFamilyMode.AUTO_FAILOVER
            }
            val targets = listOf("www.youtube.com", "discord.com", "api.telegram.org")
            val report = StringBuilder()
            networks.forEachIndexed { index, network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@forEachIndexed
                val snapshot = NetworkSnapshot.from(network, caps, cm.getLinkProperties(network))
                    ?: return@forEachIndexed
                report.append("\nСЕТЬ ${index + 1}: ${snapshot.kind}")
                    .append("\nIPv4: ${snapshot.hasIpv4} · IPv6: ${snapshot.hasIpv6} · Проверена Android: ${snapshot.validated}\n")
                val result = NetworkFamilyAutoProbe.probeServices(
                    network = network,
                    hosts = targets,
                    controller = IpFamilyAutoController(),
                    mode = mode,
                    timeoutMillis = 2500,
                    minimumSuccessfulHosts = 2,
                )
                report.append("\nIPv4 — ${result.ipv4.count { it.success }}/${targets.size} узла")
                result.ipv4.forEach { report.append("\n  ${it.host}: DNS ${it.dns.detail}; TCP ${it.tcp.detail}; TLS ${it.tls.detail}") }
                report.append("\nIPv6 — ${result.ipv6.count { it.success }}/${targets.size} узла")
                result.ipv6.forEach { report.append("\n  ${it.host}: DNS ${it.dns.detail}; TCP ${it.tcp.detail}; TLS ${it.tls.detail}") }
                report.append("\nРекомендация: ${result.decision.selected ?: "нет доступного семейства"}")
                    .append(" · ${result.decision.reason}\n")
            }
            show(report.toString().ifBlank { "Не удалось получить сведения о физических сетях." })
        }
    }

    private fun show(value: String) {
        runOnUiThread { output.text = value }
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}

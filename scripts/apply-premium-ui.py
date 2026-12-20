#!/usr/bin/env python3
"""Replace the generated upstream dashboard with the KSZ premium dashboard."""
from pathlib import Path
import sys
root=Path(sys.argv[1]) if len(sys.argv)>1 else Path("engine/ByeDPIAndroid")
res=root/"app/src/main/res"
layout=res/"layout/activity_main.xml"
activity=root/"app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt"
if not layout.is_file() or not activity.is_file():
    raise SystemExit("Generated MainActivity/layout missing; refusing partial UI patch")
layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<ScrollView xmlns:android="http://schemas.android.com/apk/res/android"
 xmlns:app="http://schemas.android.com/apk/res-auto" xmlns:tools="http://schemas.android.com/tools"
 android:layout_width="match_parent" android:layout_height="match_parent"
 android:background="@drawable/ksz_screen_background" android:fillViewport="true"
 android:clipToPadding="false" tools:context=".activities.MainActivity">
 <LinearLayout android:id="@+id/dashboard_content" android:layout_width="match_parent"
  android:layout_height="wrap_content" android:orientation="vertical"
  android:paddingStart="22dp" android:paddingTop="28dp" android:paddingEnd="22dp" android:paddingBottom="32dp">
  <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content"
   android:gravity="center_vertical" android:orientation="horizontal">
   <LinearLayout android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1" android:orientation="vertical">
    <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:letterSpacing="0.16"
     android:text="KOTESTRATEGYZ  /  NETWORK CONTROL" android:textColor="#61DDF5" android:textSize="10sp" android:textStyle="bold"/>
    <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="7dp"
     android:text="KSZ" android:textColor="#F4F8FF" android:textSize="34sp" android:fontFamily="sans-serif-black"/>
    <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="2dp"
     android:text="Сеть под твоим контролем" android:textColor="#9CB1C9" android:textSize="14sp"/>
   </LinearLayout>
   <ImageView android:id="@+id/ksz_cyber_cat_mascot" android:layout_width="64dp" android:layout_height="64dp"
    android:src="@drawable/ksz_cyber_cat_idle" android:contentDescription="Cyber Cat — маскот KSZ"
    android:importantForAccessibility="yes" android:scaleType="fitCenter"/>
  </LinearLayout>
  <com.google.android.material.card.MaterialCardView android:id="@+id/status_panel"
   android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="26dp"
   app:cardBackgroundColor="#101F32" app:cardCornerRadius="26dp" app:cardElevation="0dp"
   app:strokeColor="#29445D" app:strokeWidth="1dp">
   <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content"
    android:orientation="vertical" android:padding="22dp">
    <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
     <View android:id="@+id/connection_orb" android:layout_width="9dp" android:layout_height="9dp" android:background="@drawable/ksz_status_dot"/>
     <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="9dp"
      android:letterSpacing="0.12" android:text="СОСТОЯНИЕ СИСТЕМЫ" android:accessibilityHeading="true" android:textColor="#9CB1C9" android:textSize="10sp" android:textStyle="bold"/>
    </LinearLayout>
    <TextView android:id="@+id/status_text" android:layout_width="match_parent" android:layout_height="wrap_content" android:accessibilityLiveRegion="polite"
     android:layout_marginTop="19dp" android:text="Защита отключена" android:textColor="#F4F8FF" android:textSize="21sp" android:textStyle="bold"
     tools:text="@string/vpn_disconnected"/>
    <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="5dp"
     android:text="Локальная обработка трафика и сетевые инструменты" android:textColor="#8FA6BF" android:textSize="12sp"/>
    <com.google.android.material.button.MaterialButton android:id="@+id/status_button"
     android:layout_width="match_parent" android:layout_height="58dp" android:layout_marginTop="22dp"
     android:text="Включить защиту" android:textAllCaps="false" android:textColor="#06111D"
     android:textSize="15sp" android:textStyle="bold" app:backgroundTint="#52D9F2"
     app:cornerRadius="18dp" app:rippleColor="#66FFFFFF" tools:text="@string/vpn_connect"/>
    <TextView android:id="@+id/proxy_address" android:layout_width="match_parent" android:layout_height="wrap_content"
     android:layout_marginTop="15dp" android:gravity="center" android:textColor="#9CB1C9" android:textSize="12sp" tools:text="127.0.0.1:1080"/>
   </LinearLayout>
  </com.google.android.material.card.MaterialCardView>
  <com.google.android.material.card.MaterialCardView android:id="@+id/network_status_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="12dp" app:cardBackgroundColor="#101F32"
   app:cardCornerRadius="20dp" app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:orientation="vertical" android:padding="16dp">
    <LinearLayout android:id="@+id/network_status_toggle" android:layout_width="match_parent" android:layout_height="wrap_content"
     android:gravity="center_vertical" android:orientation="horizontal" android:clickable="true" android:focusable="true"
     android:background="?attr/selectableItemBackground" android:contentDescription="Свернуть или развернуть раздел сети">
     <LinearLayout android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1" android:orientation="vertical">
      <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:text="СЕТЬ В РЕАЛЬНОМ ВРЕМЕНИ"
       android:accessibilityHeading="true" android:letterSpacing="0.10" android:textColor="#61DDF5" android:textSize="10sp" android:textStyle="bold"/>
      <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="4dp"
       android:text="Физическая сеть · туннель · прокси" android:textColor="#829BB4" android:textSize="11sp"/>
     </LinearLayout>
     <TextView android:id="@+id/network_status_chevron" android:layout_width="32dp" android:layout_height="32dp"
      android:gravity="center" android:text="⌃" android:textColor="#61DDF5" android:textSize="20sp"/>
    </LinearLayout>
    <LinearLayout android:id="@+id/network_status_content" android:layout_width="match_parent" android:layout_height="wrap_content"
     android:orientation="vertical" android:layout_marginTop="12dp">
     <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:orientation="horizontal">
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_physical_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginEnd="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_physical_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="ФИЗИЧЕСКАЯ СЕТЬ" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_underlay_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Проверка…" android:textColor="#F4F8FF" android:textSize="12sp" android:textStyle="bold"/>
        <TextView android:id="@+id/network_ip_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="5dp" android:text="IP: проверка…" android:textColor="#AFC3D8" android:textSize="11sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_dns_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginStart="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_dns_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="DNS" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_dns_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Не определён" android:textColor="#F4F8FF" android:textSize="12sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
     </LinearLayout>
     <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="10dp" android:orientation="horizontal">
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_awg_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginEnd="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_awg_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="AMNEZIAWG" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_awg_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Неизвестно" android:textColor="#F4F8FF" android:textSize="12sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_mtproto_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginStart="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_mtproto_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="MTPROTO" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_mtproto_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Неизвестно" android:textColor="#F4F8FF" android:textSize="12sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
     </LinearLayout>
     <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp"
      android:text="DNS показывает настройки физической сети, а не подтверждение DoH или отсутствия утечек."
      android:textColor="#7189A2" android:textSize="10sp"/>
    </LinearLayout>
   </LinearLayout>
  </com.google.android.material.card.MaterialCardView>
  <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="28dp"
   android:letterSpacing="0.14" android:text="ИНСТРУМЕНТЫ" android:accessibilityHeading="true" android:textColor="#8EA6BF" android:textSize="10sp" android:textStyle="bold"/>
  <com.google.android.material.card.MaterialCardView android:id="@+id/awg_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="13dp" app:cardBackgroundColor="#11243A"
   app:cardCornerRadius="20dp" app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <com.google.android.material.button.MaterialButton android:id="@+id/awg_button" android:layout_width="match_parent"
    android:layout_height="76dp" android:gravity="center_vertical" android:insetTop="0dp" android:insetBottom="0dp"
    android:paddingStart="19dp" android:paddingEnd="19dp" android:text="◈    AmneziaWG\n       VPN-туннель и Telegram MTProto"
    android:textAllCaps="false" android:textColor="#F1F6FC" android:textSize="14sp" android:textStyle="bold"
    android:lineSpacingExtra="4dp" app:backgroundTint="#11243A" app:cornerRadius="20dp" app:rippleColor="#334FD8F2"/>
  </com.google.android.material.card.MaterialCardView>
  <com.google.android.material.card.MaterialCardView android:id="@+id/diagnostics_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="11dp" app:cardBackgroundColor="#11243A"
   app:cardCornerRadius="20dp" app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <com.google.android.material.button.MaterialButton android:id="@+id/diagnostics_button" android:layout_width="match_parent"
    android:layout_height="76dp" android:gravity="center_vertical" android:insetTop="0dp" android:insetBottom="0dp"
    android:paddingStart="19dp" android:paddingEnd="19dp" android:text="⌁    Network Lab\n       Диагностика сети и маршрутов"
    android:textAllCaps="false" android:textColor="#F1F6FC" android:textSize="14sp" android:textStyle="bold"
    android:lineSpacingExtra="4dp" app:backgroundTint="#11243A" app:cornerRadius="20dp" app:rippleColor="#334FD8F2"/>
  </com.google.android.material.card.MaterialCardView>
  <com.google.android.material.button.MaterialButton android:id="@+id/support_author_button"
   android:layout_width="match_parent" android:layout_height="52dp" android:layout_marginTop="18dp"
   android:text="Поддержать разработчика  ↗" android:textAllCaps="false" android:textColor="#D8E9F8"
   android:textSize="13sp" app:backgroundTint="#1A3048" app:cornerRadius="16dp"
   app:strokeColor="#35546D" app:strokeWidth="1dp"/>
  <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="22dp"
   android:gravity="center" android:text="KSZ  ·  NETWORK CONTROL" android:textColor="#526D87" android:textSize="10sp" android:letterSpacing="0.12"/>
 </LinearLayout>
</ScrollView>
""",encoding="utf-8")
d=res/"drawable"; d.mkdir(parents=True,exist_ok=True)
(d/"ksz_screen_background.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android"><gradient android:angle="270" android:startColor="#081321" android:centerColor="#0A1727" android:endColor="#07101C"/></shape>""",encoding="utf-8")
(d/"ksz_brand_orb.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval"><gradient android:angle="135" android:startColor="#70E7F7" android:endColor="#2BAFCF"/><stroke android:width="1dp" android:color="#9AFFFFFF"/></shape>""",encoding="utf-8")
(d/"ksz_status_dot.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval"><solid android:color="#8295A8"/></shape>""",encoding="utf-8")
(d/"ksz_network_metric.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle"><solid android:color="#142940"/><corners android:radius="12dp"/><stroke android:width="1dp" android:color="#29445D"/></shape>""",encoding="utf-8")
(d/"ksz_cyber_cat_mascot.xml").write_text("""<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">
 <path android:fillColor="#142B3B" android:strokeColor="#61DDF5" android:strokeWidth="1.5" android:pathData="M8,25 L8,7 L23,17 Q32,13 41,17 L56,7 L56,25 Q61,34 56,45 Q50,57 32,58 Q14,57 8,45 Q3,34 8,25 Z"/>
 <path android:fillColor="#61DDF5" android:pathData="M16,31 Q22,25 28,31 Q22,37 16,31 Z M36,31 Q42,25 48,31 Q42,37 36,31 Z"/>
 <path android:fillColor="#B5A5FF" android:pathData="M29,41 L35,41 L32,45 Z"/>
 <path android:strokeColor="#61DDF5" android:strokeWidth="1.4" android:strokeLineCap="round" android:pathData="M12,39 L24,41 M52,39 L40,41 M13,46 L24,44 M51,46 L40,44"/>
</vector>""",encoding="utf-8")
# State-specific Cyber Cat expressions: visuals only; state selection is driven by observed service/network facts.
mascot_states = {
    "idle": ("#61DDF5", "M16,31 Q22,25 28,31 Q22,37 16,31 Z M36,31 Q42,25 48,31 Q42,37 36,31 Z", "#B5A5FF"),
    "connecting": ("#B5A5FF", "M16,31 Q22,28 28,31 Q22,34 16,31 Z M36,31 Q42,28 48,31 Q42,34 36,31 Z", "#B5A5FF"),
    "protected": ("#55E5B0", "M16,31 Q22,25 28,31 Q22,37 16,31 Z M36,31 Q42,25 48,31 Q42,37 36,31 Z", "#55E5B0"),
    "degraded": ("#F3C969", "M16,32 Q22,29 28,32 Q22,35 16,32 Z M36,32 Q42,29 48,32 Q42,35 36,32 Z", "#F3C969"),
    "error": ("#FF7185", "M16,32 L28,32 M36,32 L48,32", "#FF7185"),
}
for state_name, (eye_color, eye_path, accent_color) in mascot_states.items():
    (d/f"ksz_cyber_cat_{state_name}.xml").write_text(f"""<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">
 <path android:fillColor="#142B3B" android:strokeColor="{accent_color}" android:strokeWidth="1.5" android:pathData="M8,25 L8,7 L23,17 Q32,13 41,17 L56,7 L56,25 Q61,34 56,45 Q50,57 32,58 Q14,57 8,45 Q3,34 8,25 Z"/>
 <path android:fillColor="{eye_color}" android:pathData="{eye_path}"/>
 <path android:fillColor="{accent_color}" android:pathData="M29,41 L35,41 L32,45 Z"/>
 <path android:strokeColor="{accent_color}" android:strokeWidth="1.4" android:strokeLineCap="round" android:pathData="M12,39 L24,41 M52,39 L40,41 M13,46 L24,44 M51,46 L40,44"/>
</vector>""", encoding="utf-8")

motion=root/"app/src/main/java/io/github/dovecoteescapee/byedpi/activities/KszPremiumMotion.kt"
motion.write_text("""package io.github.dovecoteescapee.byedpi.activities

import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator

/** Presentation-only entrance motion; VPN state remains owned by the service. */
object KszPremiumMotion {
    fun apply(root: View) {
        val id = root.resources.getIdentifier("dashboard_content", "id", root.context.packageName)
        val content = root.findViewById<ViewGroup>(id) ?: return
        val easing = DecelerateInterpolator(1.7f)
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            child.alpha = 0f
            child.translationY = 22f
            child.animate().alpha(1f).translationY(0f)
                .setStartDelay(index * 65L).setDuration(420L)
                .setInterpolator(easing).start()
        }
    }
}
""",encoding="utf-8")
src=activity.read_text(encoding="utf-8")
anchor="        setContentView(binding.root)"
if src.count(anchor)!=1:
    raise SystemExit("MainActivity setContentView anchor changed; refusing animation injection")
field_anchor = "    override fun onCreate(savedInstanceState: Bundle?) {"
if field_anchor not in src:
    raise SystemExit("MainActivity onCreate anchor changed; refusing lifecycle observer injection")
field_decl = "    private var kszDashboardNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null\n\n"
if "kszDashboardNetworkCallback" not in src:
    src = src.replace(field_anchor, field_decl + field_anchor, 1)

if "KszPremiumMotion.apply(binding.root)" not in src:
    src=src.replace(anchor,anchor+"\n        KszPremiumMotion.apply(binding.root)
        KszDashboardStatus.bindCollapse(binding.root)",1)
activity.write_text(src,encoding="utf-8")
# Add a live, read-only network snapshot to the dashboard. It is refreshed on resume.
status_helper = activity.parent / "KszDashboardStatus.kt"
status_helper.write_text("""package io.github.dovecoteescapee.byedpi.activities

import android.content.Context
import android.os.Build
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.widget.TextView
import androidx.preference.PreferenceManager
import com.kotestrategyz.android.AmneziaWgController
import io.github.dovecoteescapee.byedpi.R

object KszDashboardStatus {
    /**
     * Observe internet-capable network changes only while the dashboard is resumed.
     * Every callback refreshes a read-only snapshot; VPN networks are filtered by refresh().
     */
    fun observe(context: Context, root: View): ConnectivityManager.NetworkCallback? {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val request = android.net.NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                root.post { refresh(context, root) }
            }
            override fun onLost(network: android.net.Network) {
                root.post { refresh(context, root) }
            }
            override fun onCapabilitiesChanged(
                network: android.net.Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                root.post { refresh(context, root) }
            }
            override fun onLinkPropertiesChanged(
                network: android.net.Network,
                linkProperties: android.net.LinkProperties,
            ) {
                root.post { refresh(context, root) }
            }
        }
        return runCatching {
            manager.registerNetworkCallback(request, callback)
            callback
        }.getOrNull()
    }

    fun stop(context: Context, callback: ConnectivityManager.NetworkCallback?) {
        if (callback == null) return
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { manager?.unregisterNetworkCallback(callback) }
    }

    fun bindCollapse(root: View) {
        val toggle = root.findViewById<View>(R.id.network_status_toggle) ?: return
        val content = root.findViewById<View>(R.id.network_status_content) ?: return
        val chevron = root.findViewById<TextView>(R.id.network_status_chevron)
        toggle.setOnClickListener {
            val expand = content.visibility != View.VISIBLE
            if (expand) {
                content.alpha = 0f
                content.visibility = View.VISIBLE
                content.animate().alpha(1f).setDuration(220L).start()
            } else {
                content.animate().alpha(0f).setDuration(180L).withEndAction {
                    content.visibility = View.GONE
                    content.alpha = 1f
                }.start()
            }
            chevron?.text = if (expand) "⌃" else "⌄"
            toggle.contentDescription = if (expand) "Свернуть раздел сети" else "Развернуть раздел сети"
        }
    }

    fun stopAnimations(root: View) {
        listOf(R.id.network_physical_dot, R.id.network_dns_dot, R.id.network_awg_dot, R.id.network_mtproto_dot)
            .forEach { root.findViewById<View>(it)?.clearAnimation() }
    }

    fun refresh(context: Context, root: View) {
        val underlay = root.findViewById<TextView>(R.id.network_underlay_status) ?: return
        val ip = root.findViewById<TextView>(R.id.network_ip_status) ?: return
        val dns = root.findViewById<TextView>(R.id.network_dns_status) ?: return
        val awg = root.findViewById<TextView>(R.id.network_awg_status) ?: return
        val mtproto = root.findViewById<TextView>(R.id.network_mtproto_status) ?: return
        val mascot = root.findViewById<android.widget.ImageView>(R.id.ksz_cyber_cat_mascot) ?: return
        listOf(R.id.network_physical_dot, R.id.network_dns_dot, R.id.network_awg_dot, R.id.network_mtproto_dot)
            .forEach { id ->
                root.findViewById<View>(id)?.let { dot ->
                    if (dot.animation == null) {
                        dot.startAnimation(AlphaAnimation(0.35f, 1f).apply {
                            duration = 1100L
                            repeatMode = Animation.REVERSE
                            repeatCount = Animation.INFINITE
                        })
                    }
                }
            }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        // activeNetwork may be the VPN itself. Inspect visible non-VPN networks to
        // report the physical Wi-Fi/cellular/Ethernet underlay instead.
        val physical = cm?.allNetworks.orEmpty().mapNotNull { candidate ->
            val candidateCaps = cm?.getNetworkCapabilities(candidate) ?: return@mapNotNull null
            if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            Triple(candidate, candidateCaps, cm?.getLinkProperties(candidate))
        }.maxByOrNull { (_, candidateCaps, _) ->
            (if (candidateCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 100 else 0) +
                (if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 30 else 0) +
                (if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) 20 else 0) +
                (if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) 10 else 0)
        }
        val caps = physical?.second
        val link = physical?.third
        val transport = when {
            caps == null -> "физическая сеть не найдена"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "другая физическая сеть"
        }
        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        underlay.text = if (caps == null) "Физическая сеть: не определена" else
            "Физическая сеть: $transport · " + if (validated) "интернет подтверждён" else "интернет не подтверждён"
        val v4 = link?.linkAddresses?.any { it.address is java.net.Inet4Address } == true
        val v6 = link?.linkAddresses?.any { it.address is java.net.Inet6Address } == true
        ip.text = "IP: " + listOfNotNull(if (v4) "IPv4" else null, if (v6) "IPv6" else null).ifEmpty { listOf("не определён") }.joinToString(" + ")
        val dnsServers = link?.dnsServers.orEmpty().map { it.hostAddress ?: "" }.filter { it.isNotBlank() }
        dns.text = "DNS физической сети: " + dnsServers.ifEmpty { listOf("не определён") }.joinToString(", ")
        val tunnelUp = runCatching { AmneziaWgController.isRunning() }.getOrDefault(false)
        awg.text = "AmneziaWG: " + if (tunnelUp) "туннель поднят" else "отключён"
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val state = prefs.getString("ksz_mtproto_proxy_state", "UNKNOWN") ?: "UNKNOWN"
        val running = prefs.getBoolean("ksz_mtproto_proxy_running", false)
        val label = when (state) {
            "READY" -> if (running) "готов" else "состояние не подтверждено"
            "STARTING" -> "запускается"
            "RECOVERING" -> "восстанавливается"
            "DEGRADED" -> "работает с ограничениями"
            "FAILED", "ROUTE_ERROR" -> "ошибка"
            "STOPPED" -> "остановлен"
            else -> "неизвестно"
        }
        mtproto.text = "MTProto: $label"
        // Select the mascot expression only from observed network/tunnel/relay state.
        val mascotState = when {
            state == "FAILED" || state == "ROUTE_ERROR" -> "error"
            state == "DEGRADED" || state == "RECOVERING" || (caps != null && !validated) -> "degraded"
            state == "STARTING" -> "connecting"
            tunnelUp || (state == "READY" && running) -> "protected"
            else -> "idle"
        }
        val mascotResource = when (mascotState) {
            "connecting" -> R.drawable.ksz_cyber_cat_connecting
            "protected" -> R.drawable.ksz_cyber_cat_protected
            "degraded" -> R.drawable.ksz_cyber_cat_degraded
            "error" -> R.drawable.ksz_cyber_cat_error
            else -> R.drawable.ksz_cyber_cat_idle
        }
        mascot.setImageResource(mascotResource)
        mascot.contentDescription = when (mascotState) {
            "connecting" -> "Cyber Cat: подключение"
            "protected" -> "Cyber Cat: защита активна"
            "degraded" -> "Cyber Cat: сеть работает с ограничениями"
            "error" -> "Cyber Cat: ошибка подключения"
            else -> "Cyber Cat: ожидание"
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) underlay.text = "Сеть: API ниже 23 — статус ограничен"
    }
}
""", encoding="utf-8")
anchor = "        KszPremiumMotion.apply(binding.root)"
if anchor not in src:
    raise SystemExit("Premium motion anchor missing for dashboard refresh")
if "KszDashboardStatus.refresh(this, binding.root)" not in src:
    src = src.replace(anchor, anchor + "\n        KszDashboardStatus.refresh(this, binding.root)", 1)
resume = """    override fun onResume() {
        super.onResume()
        updateStatus()
    }"""
if resume not in src:
    raise SystemExit("MainActivity onResume contract changed")
src = src.replace(
    resume,
    resume.replace(
        "        updateStatus()",
        "        updateStatus()\n        KszDashboardStatus.refresh(this, binding.root)\n" +
        "        kszDashboardNetworkCallback?.let { KszDashboardStatus.stop(this, it) }\n" +
        "        kszDashboardNetworkCallback = KszDashboardStatus.observe(this, binding.root)",
    ),
    1,
)
pause_header = "    override fun onPause() {"
if pause_header in src:
    pause_start = src.index(pause_header)
    pause_end = src.find("\n    }", pause_start)
    if pause_end < 0:
        raise SystemExit("MainActivity onPause block could not be located")
    pause_block = src[pause_start:pause_end]
    cleanup = (
        "#!/usr/bin/env python3
"""Replace the generated upstream dashboard with the KSZ premium dashboard."""
from pathlib import Path
import sys
root=Path(sys.argv[1]) if len(sys.argv)>1 else Path("engine/ByeDPIAndroid")
res=root/"app/src/main/res"
layout=res/"layout/activity_main.xml"
activity=root/"app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt"
if not layout.is_file() or not activity.is_file():
    raise SystemExit("Generated MainActivity/layout missing; refusing partial UI patch")
layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<ScrollView xmlns:android="http://schemas.android.com/apk/res/android"
 xmlns:app="http://schemas.android.com/apk/res-auto" xmlns:tools="http://schemas.android.com/tools"
 android:layout_width="match_parent" android:layout_height="match_parent"
 android:background="@drawable/ksz_screen_background" android:fillViewport="true"
 android:clipToPadding="false" tools:context=".activities.MainActivity">
 <LinearLayout android:id="@+id/dashboard_content" android:layout_width="match_parent"
  android:layout_height="wrap_content" android:orientation="vertical"
  android:paddingStart="22dp" android:paddingTop="28dp" android:paddingEnd="22dp" android:paddingBottom="32dp">
  <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content"
   android:gravity="center_vertical" android:orientation="horizontal">
   <LinearLayout android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1" android:orientation="vertical">
    <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:letterSpacing="0.16"
     android:text="KOTESTRATEGYZ  /  NETWORK CONTROL" android:textColor="#61DDF5" android:textSize="10sp" android:textStyle="bold"/>
    <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="7dp"
     android:text="KSZ" android:textColor="#F4F8FF" android:textSize="34sp" android:fontFamily="sans-serif-black"/>
    <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="2dp"
     android:text="Сеть под твоим контролем" android:textColor="#9CB1C9" android:textSize="14sp"/>
   </LinearLayout>
   <ImageView android:id="@+id/ksz_cyber_cat_mascot" android:layout_width="64dp" android:layout_height="64dp"
    android:src="@drawable/ksz_cyber_cat_idle" android:contentDescription="Cyber Cat — маскот KSZ"
    android:importantForAccessibility="yes" android:scaleType="fitCenter"/>
  </LinearLayout>
  <com.google.android.material.card.MaterialCardView android:id="@+id/status_panel"
   android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="26dp"
   app:cardBackgroundColor="#101F32" app:cardCornerRadius="26dp" app:cardElevation="0dp"
   app:strokeColor="#29445D" app:strokeWidth="1dp">
   <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content"
    android:orientation="vertical" android:padding="22dp">
    <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
     <View android:id="@+id/connection_orb" android:layout_width="9dp" android:layout_height="9dp" android:background="@drawable/ksz_status_dot"/>
     <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="9dp"
      android:letterSpacing="0.12" android:text="СОСТОЯНИЕ СИСТЕМЫ" android:accessibilityHeading="true" android:textColor="#9CB1C9" android:textSize="10sp" android:textStyle="bold"/>
    </LinearLayout>
    <TextView android:id="@+id/status_text" android:layout_width="match_parent" android:layout_height="wrap_content" android:accessibilityLiveRegion="polite"
     android:layout_marginTop="19dp" android:text="Защита отключена" android:textColor="#F4F8FF" android:textSize="21sp" android:textStyle="bold"
     tools:text="@string/vpn_disconnected"/>
    <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="5dp"
     android:text="Локальная обработка трафика и сетевые инструменты" android:textColor="#8FA6BF" android:textSize="12sp"/>
    <com.google.android.material.button.MaterialButton android:id="@+id/status_button"
     android:layout_width="match_parent" android:layout_height="58dp" android:layout_marginTop="22dp"
     android:text="Включить защиту" android:textAllCaps="false" android:textColor="#06111D"
     android:textSize="15sp" android:textStyle="bold" app:backgroundTint="#52D9F2"
     app:cornerRadius="18dp" app:rippleColor="#66FFFFFF" tools:text="@string/vpn_connect"/>
    <TextView android:id="@+id/proxy_address" android:layout_width="match_parent" android:layout_height="wrap_content"
     android:layout_marginTop="15dp" android:gravity="center" android:textColor="#9CB1C9" android:textSize="12sp" tools:text="127.0.0.1:1080"/>
   </LinearLayout>
  </com.google.android.material.card.MaterialCardView>
  <com.google.android.material.card.MaterialCardView android:id="@+id/network_status_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="12dp" app:cardBackgroundColor="#101F32"
   app:cardCornerRadius="20dp" app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:orientation="vertical" android:padding="16dp">
    <LinearLayout android:id="@+id/network_status_toggle" android:layout_width="match_parent" android:layout_height="wrap_content"
     android:gravity="center_vertical" android:orientation="horizontal" android:clickable="true" android:focusable="true"
     android:background="?attr/selectableItemBackground" android:contentDescription="Свернуть или развернуть раздел сети">
     <LinearLayout android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1" android:orientation="vertical">
      <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:text="СЕТЬ В РЕАЛЬНОМ ВРЕМЕНИ"
       android:accessibilityHeading="true" android:letterSpacing="0.10" android:textColor="#61DDF5" android:textSize="10sp" android:textStyle="bold"/>
      <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="4dp"
       android:text="Физическая сеть · туннель · прокси" android:textColor="#829BB4" android:textSize="11sp"/>
     </LinearLayout>
     <TextView android:id="@+id/network_status_chevron" android:layout_width="32dp" android:layout_height="32dp"
      android:gravity="center" android:text="⌃" android:textColor="#61DDF5" android:textSize="20sp"/>
    </LinearLayout>
    <LinearLayout android:id="@+id/network_status_content" android:layout_width="match_parent" android:layout_height="wrap_content"
     android:orientation="vertical" android:layout_marginTop="12dp">
     <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:orientation="horizontal">
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_physical_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginEnd="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_physical_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="ФИЗИЧЕСКАЯ СЕТЬ" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_underlay_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Проверка…" android:textColor="#F4F8FF" android:textSize="12sp" android:textStyle="bold"/>
        <TextView android:id="@+id/network_ip_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="5dp" android:text="IP: проверка…" android:textColor="#AFC3D8" android:textSize="11sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_dns_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginStart="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_dns_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="DNS" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_dns_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Не определён" android:textColor="#F4F8FF" android:textSize="12sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
     </LinearLayout>
     <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="10dp" android:orientation="horizontal">
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_awg_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginEnd="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_awg_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="AMNEZIAWG" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_awg_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Неизвестно" android:textColor="#F4F8FF" android:textSize="12sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
      <com.google.android.material.card.MaterialCardView android:id="@+id/network_mtproto_tile" android:layout_width="0dp" android:layout_height="wrap_content" android:layout_weight="1"
       android:layout_marginStart="5dp" app:cardBackgroundColor="#142940" app:cardCornerRadius="14dp" app:cardElevation="0dp" app:strokeColor="#29445D" app:strokeWidth="1dp">
       <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical" android:padding="12dp">
        <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:gravity="center_vertical" android:orientation="horizontal">
         <View android:id="@+id/network_mtproto_dot" android:layout_width="7dp" android:layout_height="7dp" android:background="@drawable/ksz_status_dot"/>
         <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginStart="7dp" android:text="MTPROTO" android:textColor="#61DDF5" android:textSize="9sp" android:textStyle="bold"/>
        </LinearLayout>
        <TextView android:id="@+id/network_mtproto_status" android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp" android:text="Неизвестно" android:textColor="#F4F8FF" android:textSize="12sp"/>
       </LinearLayout>
      </com.google.android.material.card.MaterialCardView>
     </LinearLayout>
     <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="9dp"
      android:text="DNS показывает настройки физической сети, а не подтверждение DoH или отсутствия утечек."
      android:textColor="#7189A2" android:textSize="10sp"/>
    </LinearLayout>
   </LinearLayout>
  </com.google.android.material.card.MaterialCardView>
  <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="28dp"
   android:letterSpacing="0.14" android:text="ИНСТРУМЕНТЫ" android:accessibilityHeading="true" android:textColor="#8EA6BF" android:textSize="10sp" android:textStyle="bold"/>
  <com.google.android.material.card.MaterialCardView android:id="@+id/awg_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="13dp" app:cardBackgroundColor="#11243A"
   app:cardCornerRadius="20dp" app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <com.google.android.material.button.MaterialButton android:id="@+id/awg_button" android:layout_width="match_parent"
    android:layout_height="76dp" android:gravity="center_vertical" android:insetTop="0dp" android:insetBottom="0dp"
    android:paddingStart="19dp" android:paddingEnd="19dp" android:text="◈    AmneziaWG\n       VPN-туннель и Telegram MTProto"
    android:textAllCaps="false" android:textColor="#F1F6FC" android:textSize="14sp" android:textStyle="bold"
    android:lineSpacingExtra="4dp" app:backgroundTint="#11243A" app:cornerRadius="20dp" app:rippleColor="#334FD8F2"/>
  </com.google.android.material.card.MaterialCardView>
  <com.google.android.material.card.MaterialCardView android:id="@+id/diagnostics_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="11dp" app:cardBackgroundColor="#11243A"
   app:cardCornerRadius="20dp" app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <com.google.android.material.button.MaterialButton android:id="@+id/diagnostics_button" android:layout_width="match_parent"
    android:layout_height="76dp" android:gravity="center_vertical" android:insetTop="0dp" android:insetBottom="0dp"
    android:paddingStart="19dp" android:paddingEnd="19dp" android:text="⌁    Network Lab\n       Диагностика сети и маршрутов"
    android:textAllCaps="false" android:textColor="#F1F6FC" android:textSize="14sp" android:textStyle="bold"
    android:lineSpacingExtra="4dp" app:backgroundTint="#11243A" app:cornerRadius="20dp" app:rippleColor="#334FD8F2"/>
  </com.google.android.material.card.MaterialCardView>
  <com.google.android.material.button.MaterialButton android:id="@+id/support_author_button"
   android:layout_width="match_parent" android:layout_height="52dp" android:layout_marginTop="18dp"
   android:text="Поддержать разработчика  ↗" android:textAllCaps="false" android:textColor="#D8E9F8"
   android:textSize="13sp" app:backgroundTint="#1A3048" app:cornerRadius="16dp"
   app:strokeColor="#35546D" app:strokeWidth="1dp"/>
  <TextView android:layout_width="match_parent" android:layout_height="wrap_content" android:layout_marginTop="22dp"
   android:gravity="center" android:text="KSZ  ·  NETWORK CONTROL" android:textColor="#526D87" android:textSize="10sp" android:letterSpacing="0.12"/>
 </LinearLayout>
</ScrollView>
""",encoding="utf-8")
d=res/"drawable"; d.mkdir(parents=True,exist_ok=True)
(d/"ksz_screen_background.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android"><gradient android:angle="270" android:startColor="#081321" android:centerColor="#0A1727" android:endColor="#07101C"/></shape>""",encoding="utf-8")
(d/"ksz_brand_orb.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval"><gradient android:angle="135" android:startColor="#70E7F7" android:endColor="#2BAFCF"/><stroke android:width="1dp" android:color="#9AFFFFFF"/></shape>""",encoding="utf-8")
(d/"ksz_status_dot.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval"><solid android:color="#8295A8"/></shape>""",encoding="utf-8")
(d/"ksz_network_metric.xml").write_text("""<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle"><solid android:color="#142940"/><corners android:radius="12dp"/><stroke android:width="1dp" android:color="#29445D"/></shape>""",encoding="utf-8")
(d/"ksz_cyber_cat_mascot.xml").write_text("""<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">
 <path android:fillColor="#142B3B" android:strokeColor="#61DDF5" android:strokeWidth="1.5" android:pathData="M8,25 L8,7 L23,17 Q32,13 41,17 L56,7 L56,25 Q61,34 56,45 Q50,57 32,58 Q14,57 8,45 Q3,34 8,25 Z"/>
 <path android:fillColor="#61DDF5" android:pathData="M16,31 Q22,25 28,31 Q22,37 16,31 Z M36,31 Q42,25 48,31 Q42,37 36,31 Z"/>
 <path android:fillColor="#B5A5FF" android:pathData="M29,41 L35,41 L32,45 Z"/>
 <path android:strokeColor="#61DDF5" android:strokeWidth="1.4" android:strokeLineCap="round" android:pathData="M12,39 L24,41 M52,39 L40,41 M13,46 L24,44 M51,46 L40,44"/>
</vector>""",encoding="utf-8")
# State-specific Cyber Cat expressions: visuals only; state selection is driven by observed service/network facts.
mascot_states = {
    "idle": ("#61DDF5", "M16,31 Q22,25 28,31 Q22,37 16,31 Z M36,31 Q42,25 48,31 Q42,37 36,31 Z", "#B5A5FF"),
    "connecting": ("#B5A5FF", "M16,31 Q22,28 28,31 Q22,34 16,31 Z M36,31 Q42,28 48,31 Q42,34 36,31 Z", "#B5A5FF"),
    "protected": ("#55E5B0", "M16,31 Q22,25 28,31 Q22,37 16,31 Z M36,31 Q42,25 48,31 Q42,37 36,31 Z", "#55E5B0"),
    "degraded": ("#F3C969", "M16,32 Q22,29 28,32 Q22,35 16,32 Z M36,32 Q42,29 48,32 Q42,35 36,32 Z", "#F3C969"),
    "error": ("#FF7185", "M16,32 L28,32 M36,32 L48,32", "#FF7185"),
}
for state_name, (eye_color, eye_path, accent_color) in mascot_states.items():
    (d/f"ksz_cyber_cat_{state_name}.xml").write_text(f"""<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">
 <path android:fillColor="#142B3B" android:strokeColor="{accent_color}" android:strokeWidth="1.5" android:pathData="M8,25 L8,7 L23,17 Q32,13 41,17 L56,7 L56,25 Q61,34 56,45 Q50,57 32,58 Q14,57 8,45 Q3,34 8,25 Z"/>
 <path android:fillColor="{eye_color}" android:pathData="{eye_path}"/>
 <path android:fillColor="{accent_color}" android:pathData="M29,41 L35,41 L32,45 Z"/>
 <path android:strokeColor="{accent_color}" android:strokeWidth="1.4" android:strokeLineCap="round" android:pathData="M12,39 L24,41 M52,39 L40,41 M13,46 L24,44 M51,46 L40,44"/>
</vector>""", encoding="utf-8")

motion=root/"app/src/main/java/io/github/dovecoteescapee/byedpi/activities/KszPremiumMotion.kt"
motion.write_text("""package io.github.dovecoteescapee.byedpi.activities

import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator

/** Presentation-only entrance motion; VPN state remains owned by the service. */
object KszPremiumMotion {
    fun apply(root: View) {
        val id = root.resources.getIdentifier("dashboard_content", "id", root.context.packageName)
        val content = root.findViewById<ViewGroup>(id) ?: return
        val easing = DecelerateInterpolator(1.7f)
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            child.alpha = 0f
            child.translationY = 22f
            child.animate().alpha(1f).translationY(0f)
                .setStartDelay(index * 65L).setDuration(420L)
                .setInterpolator(easing).start()
        }
    }
}
""",encoding="utf-8")
src=activity.read_text(encoding="utf-8")
anchor="        setContentView(binding.root)"
if src.count(anchor)!=1:
    raise SystemExit("MainActivity setContentView anchor changed; refusing animation injection")
field_anchor = "    override fun onCreate(savedInstanceState: Bundle?) {"
if field_anchor not in src:
    raise SystemExit("MainActivity onCreate anchor changed; refusing lifecycle observer injection")
field_decl = "    private var kszDashboardNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null\n\n"
if "kszDashboardNetworkCallback" not in src:
    src = src.replace(field_anchor, field_decl + field_anchor, 1)

if "KszPremiumMotion.apply(binding.root)" not in src:
    src=src.replace(anchor,anchor+"\n        KszPremiumMotion.apply(binding.root)
        KszDashboardStatus.bindCollapse(binding.root)",1)
activity.write_text(src,encoding="utf-8")
# Add a live, read-only network snapshot to the dashboard. It is refreshed on resume.
status_helper = activity.parent / "KszDashboardStatus.kt"
status_helper.write_text("""package io.github.dovecoteescapee.byedpi.activities

import android.content.Context
import android.os.Build
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.widget.TextView
import androidx.preference.PreferenceManager
import com.kotestrategyz.android.AmneziaWgController
import io.github.dovecoteescapee.byedpi.R

object KszDashboardStatus {
    /**
     * Observe internet-capable network changes only while the dashboard is resumed.
     * Every callback refreshes a read-only snapshot; VPN networks are filtered by refresh().
     */
    fun observe(context: Context, root: View): ConnectivityManager.NetworkCallback? {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val request = android.net.NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                root.post { refresh(context, root) }
            }
            override fun onLost(network: android.net.Network) {
                root.post { refresh(context, root) }
            }
            override fun onCapabilitiesChanged(
                network: android.net.Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                root.post { refresh(context, root) }
            }
            override fun onLinkPropertiesChanged(
                network: android.net.Network,
                linkProperties: android.net.LinkProperties,
            ) {
                root.post { refresh(context, root) }
            }
        }
        return runCatching {
            manager.registerNetworkCallback(request, callback)
            callback
        }.getOrNull()
    }

    fun stop(context: Context, callback: ConnectivityManager.NetworkCallback?) {
        if (callback == null) return
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { manager?.unregisterNetworkCallback(callback) }
    }

    fun bindCollapse(root: View) {
        val toggle = root.findViewById<View>(R.id.network_status_toggle) ?: return
        val content = root.findViewById<View>(R.id.network_status_content) ?: return
        val chevron = root.findViewById<TextView>(R.id.network_status_chevron)
        toggle.setOnClickListener {
            val expand = content.visibility != View.VISIBLE
            if (expand) {
                content.alpha = 0f
                content.visibility = View.VISIBLE
                content.animate().alpha(1f).setDuration(220L).start()
            } else {
                content.animate().alpha(0f).setDuration(180L).withEndAction {
                    content.visibility = View.GONE
                    content.alpha = 1f
                }.start()
            }
            chevron?.text = if (expand) "⌃" else "⌄"
            toggle.contentDescription = if (expand) "Свернуть раздел сети" else "Развернуть раздел сети"
        }
    }

    fun stopAnimations(root: View) {
        listOf(R.id.network_physical_dot, R.id.network_dns_dot, R.id.network_awg_dot, R.id.network_mtproto_dot)
            .forEach { root.findViewById<View>(it)?.clearAnimation() }
    }

    fun refresh(context: Context, root: View) {
        val underlay = root.findViewById<TextView>(R.id.network_underlay_status) ?: return
        val ip = root.findViewById<TextView>(R.id.network_ip_status) ?: return
        val dns = root.findViewById<TextView>(R.id.network_dns_status) ?: return
        val awg = root.findViewById<TextView>(R.id.network_awg_status) ?: return
        val mtproto = root.findViewById<TextView>(R.id.network_mtproto_status) ?: return
        val mascot = root.findViewById<android.widget.ImageView>(R.id.ksz_cyber_cat_mascot) ?: return
        listOf(R.id.network_physical_dot, R.id.network_dns_dot, R.id.network_awg_dot, R.id.network_mtproto_dot)
            .forEach { id ->
                root.findViewById<View>(id)?.let { dot ->
                    if (dot.animation == null) {
                        dot.startAnimation(AlphaAnimation(0.35f, 1f).apply {
                            duration = 1100L
                            repeatMode = Animation.REVERSE
                            repeatCount = Animation.INFINITE
                        })
                    }
                }
            }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        // activeNetwork may be the VPN itself. Inspect visible non-VPN networks to
        // report the physical Wi-Fi/cellular/Ethernet underlay instead.
        val physical = cm?.allNetworks.orEmpty().mapNotNull { candidate ->
            val candidateCaps = cm?.getNetworkCapabilities(candidate) ?: return@mapNotNull null
            if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            Triple(candidate, candidateCaps, cm?.getLinkProperties(candidate))
        }.maxByOrNull { (_, candidateCaps, _) ->
            (if (candidateCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 100 else 0) +
                (if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 30 else 0) +
                (if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) 20 else 0) +
                (if (candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) 10 else 0)
        }
        val caps = physical?.second
        val link = physical?.third
        val transport = when {
            caps == null -> "физическая сеть не найдена"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "другая физическая сеть"
        }
        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        underlay.text = if (caps == null) "Физическая сеть: не определена" else
            "Физическая сеть: $transport · " + if (validated) "интернет подтверждён" else "интернет не подтверждён"
        val v4 = link?.linkAddresses?.any { it.address is java.net.Inet4Address } == true
        val v6 = link?.linkAddresses?.any { it.address is java.net.Inet6Address } == true
        ip.text = "IP: " + listOfNotNull(if (v4) "IPv4" else null, if (v6) "IPv6" else null).ifEmpty { listOf("не определён") }.joinToString(" + ")
        val dnsServers = link?.dnsServers.orEmpty().map { it.hostAddress ?: "" }.filter { it.isNotBlank() }
        dns.text = "DNS физической сети: " + dnsServers.ifEmpty { listOf("не определён") }.joinToString(", ")
        val tunnelUp = runCatching { AmneziaWgController.isRunning() }.getOrDefault(false)
        awg.text = "AmneziaWG: " + if (tunnelUp) "туннель поднят" else "отключён"
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val state = prefs.getString("ksz_mtproto_proxy_state", "UNKNOWN") ?: "UNKNOWN"
        val running = prefs.getBoolean("ksz_mtproto_proxy_running", false)
        val label = when (state) {
            "READY" -> if (running) "готов" else "состояние не подтверждено"
            "STARTING" -> "запускается"
            "RECOVERING" -> "восстанавливается"
            "DEGRADED" -> "работает с ограничениями"
            "FAILED", "ROUTE_ERROR" -> "ошибка"
            "STOPPED" -> "остановлен"
            else -> "неизвестно"
        }
        mtproto.text = "MTProto: $label"
        // Select the mascot expression only from observed network/tunnel/relay state.
        val mascotState = when {
            state == "FAILED" || state == "ROUTE_ERROR" -> "error"
            state == "DEGRADED" || state == "RECOVERING" || (caps != null && !validated) -> "degraded"
            state == "STARTING" -> "connecting"
            tunnelUp || (state == "READY" && running) -> "protected"
            else -> "idle"
        }
        val mascotResource = when (mascotState) {
            "connecting" -> R.drawable.ksz_cyber_cat_connecting
            "protected" -> R.drawable.ksz_cyber_cat_protected
            "degraded" -> R.drawable.ksz_cyber_cat_degraded
            "error" -> R.drawable.ksz_cyber_cat_error
            else -> R.drawable.ksz_cyber_cat_idle
        }
        mascot.setImageResource(mascotResource)
        mascot.contentDescription = when (mascotState) {
            "connecting" -> "Cyber Cat: подключение"
            "protected" -> "Cyber Cat: защита активна"
            "degraded" -> "Cyber Cat: сеть работает с ограничениями"
            "error" -> "Cyber Cat: ошибка подключения"
            else -> "Cyber Cat: ожидание"
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) underlay.text = "Сеть: API ниже 23 — статус ограничен"
    }
}
""", encoding="utf-8")
anchor = "        KszPremiumMotion.apply(binding.root)"
if anchor not in src:
    raise SystemExit("Premium motion anchor missing for dashboard refresh")
if "KszDashboardStatus.refresh(this, binding.root)" not in src:
    src = src.replace(anchor, anchor + "\n        KszDashboardStatus.refresh(this, binding.root)", 1)
resume = """    override fun onResume() {
        super.onResume()
        updateStatus()
    }"""
if resume not in src:
    raise SystemExit("MainActivity onResume contract changed")
src = src.replace(
    resume,
    resume.replace(
        "        updateStatus()",
        "        updateStatus()\n        KszDashboardStatus.refresh(this, binding.root)\n" +
        "        kszDashboardNetworkCallback?.let { KszDashboardStatus.stop(this, it) }\n" +
        "        kszDashboardNetworkCallback = KszDashboardStatus.observe(this, binding.root)",
    ),
    1,
)
pause_header = "    override fun onPause() {"
if pause_header in src:
    pause_start = src.index(pause_header)
    pause_end = src.find("\n    }", pause_start)
    if pause_end < 0:
        raise SystemExit("MainActivity onPause block could not be located")
    pause_block = src[pause_start:pause_end]
    cleanup = (
        "        KszDashboardStatus.stopAnimations(binding.root)
        kszDashboardNetworkCallback?.let { KszDashboardStatus.stop(this, it) }\n" +
        "        kszDashboardNetworkCallback = null\n"
    )
    if "KszDashboardStatus.stop(this, it)" not in pause_block:
        super_pause = "        super.onPause()"
        if super_pause in pause_block:
            src = src.replace(super_pause, cleanup + super_pause, 1)
        else:
            src = src.replace(pause_header, pause_header + "\n" + cleanup.rstrip("\n"), 1)
else:
    on_resume_anchor = "    override fun onResume() {"
    if on_resume_anchor not in src:
        raise SystemExit("MainActivity lifecycle anchor missing")
    pause_method = (
        "    override fun onPause() {\n" +
        "        kszDashboardNetworkCallback?.let { KszDashboardStatus.stop(this, it) }\n" +
        "        kszDashboardNetworkCallback = null\n" +
        "        super.onPause()\n" +
        "    }\n\n"
    )
    src = src.replace(on_resume_anchor, pause_method + on_resume_anchor, 1)
activity.write_text(src, encoding="utf-8")

print("KSZ premium dashboard and staggered entrance motion applied")

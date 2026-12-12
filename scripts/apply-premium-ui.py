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
   <TextView android:layout_width="48dp" android:layout_height="48dp" android:background="@drawable/ksz_brand_orb"
    android:gravity="center" android:text="K" android:textColor="#06111D" android:textSize="23sp" android:textStyle="bold"/>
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
      android:letterSpacing="0.12" android:text="СОСТОЯНИЕ СИСТЕМЫ" android:textColor="#9CB1C9" android:textSize="10sp" android:textStyle="bold"/>
    </LinearLayout>
    <TextView android:id="@+id/status_text" android:layout_width="match_parent" android:layout_height="wrap_content"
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
  <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:layout_marginTop="28dp"
   android:letterSpacing="0.14" android:text="ИНСТРУМЕНТЫ" android:textColor="#8EA6BF" android:textSize="10sp" android:textStyle="bold"/>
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
if "KszPremiumMotion.apply(binding.root)" not in src:
    src=src.replace(anchor,anchor+"\n        KszPremiumMotion.apply(binding.root)",1)
activity.write_text(src,encoding="utf-8")
print("KSZ premium dashboard and staggered entrance motion applied")

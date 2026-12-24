#!/usr/bin/env python3
"""Give the DPI/settings destination a branded, accessible shell."""
from pathlib import Path
import sys

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
layout = root / "app/src/main/res/layout/activity_settings.xml"
if not layout.is_file():
    raise SystemExit(f"Settings layout missing: {layout}")

layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:orientation="vertical"
    android:background="@drawable/ksz_screen_background"
    android:clipToPadding="false">

    <View
        android:layout_width="match_parent"
        android:layout_height="2dp"
        android:background="@color/ksz_cyan"
        android:importantForAccessibility="no" />

    <LinearLayout
        android:id="@+id/ksz_settings_header"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:orientation="vertical"
        android:paddingStart="22dp"
        android:paddingTop="18dp"
        android:paddingEnd="22dp"
        android:paddingBottom="16dp">

        <TextView
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:text="KSZ · СЕТЕВЫЕ ИНСТРУМЕНТЫ"
            android:textColor="@color/ksz_cyan"
            android:textSize="10sp"
            android:textStyle="bold"
            android:letterSpacing="0.08" />

        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="7dp"
            android:text="Настройки DPI"
            android:textColor="@color/ksz_text_primary"
            android:textSize="25sp"
            android:fontFamily="sans-serif-black"
            android:accessibilityHeading="true" />

        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="4dp"
            android:text="Параметры обхода блокировок и сетевого поведения"
            android:textColor="@color/ksz_text_secondary"
            android:textSize="12sp" />
    </LinearLayout>

    <androidx.fragment.app.FragmentContainerView
        android:id="@+id/settings"
        android:layout_width="match_parent"
        android:layout_height="0dp"
        android:layout_weight="1" />
</LinearLayout>
""", encoding="utf-8")

# Keep AndroidX Preference's upstream row/category layouts untouched.
# Custom Preference layouts caused an app-start crash on some AndroidX/Material
# combinations; the branded settings shell above is sufficient and preserves
# the FragmentContainerView host expected by SettingsActivity.
print("KSZ DPI settings shell installed; accessible heading + semantic tokens; upstream Preference rows retained")

#!/usr/bin/env python3
"""Give the DPI/settings destination a branded shell without changing preference keys."""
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

    <LinearLayout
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
            android:text="K S Z   /   NETWORK LAB"
            android:textColor="#61DDF5"
            android:textSize="10sp"
            android:textStyle="bold"
            android:letterSpacing="0.14" />

        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="7dp"
            android:text="Настройки DPI"
            android:textColor="#F4F8FF"
            android:textSize="25sp"
            android:fontFamily="sans-serif-black" />

        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="4dp"
            android:text="Параметры обхода блокировок и сетевого поведения"
            android:textColor="#9CB1C9"
            android:textSize="12sp" />
    </LinearLayout>

    <androidx.fragment.app.FragmentContainerView
        android:id="@+id/settings"
        android:layout_width="match_parent"
        android:layout_height="0dp"
        android:layout_weight="1" />
</LinearLayout>
""", encoding="utf-8")

# Replace the upstream flat preference rows with consistent compact KSZ cards.
# Preference keys and fragment destinations are intentionally left untouched.
import xml.etree.ElementTree as ET

resource_root = root / "app/src/main/res"
card_layout = resource_root / "layout/ksz_preference_card.xml"
card_layout.parent.mkdir(parents=True, exist_ok=True)
card_layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<com.google.android.material.card.MaterialCardView xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:layout_marginStart="16dp"
    android:layout_marginTop="5dp"
    android:layout_marginEnd="16dp"
    android:layout_marginBottom="5dp"
    android:clickable="false"
    android:focusable="false"
    app:cardBackgroundColor="#102238"
    app:cardCornerRadius="16dp"
    app:cardElevation="0dp"
    app:strokeColor="#203D56"
    app:strokeWidth="1dp">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:gravity="center_vertical"
        android:minHeight="68dp"
        android:orientation="horizontal"
        android:paddingStart="15dp"
        android:paddingTop="12dp"
        android:paddingEnd="12dp"
        android:paddingBottom="12dp">

        <FrameLayout
            android:id="@+id/icon_frame"
            android:layout_width="36dp"
            android:layout_height="36dp"
            android:layout_marginEnd="12dp"
            android:background="#183A52"
            android:visibility="gone">
            <ImageView
                android:id="@android:id/icon"
                android:layout_width="22dp"
                android:layout_height="22dp"
                android:layout_gravity="center"
                android:contentDescription="@null" />
        </FrameLayout>

        <LinearLayout
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:orientation="vertical">
            <TextView
                android:id="@android:id/title"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:textColor="#F2F7FC"
                android:textSize="14sp"
                android:textStyle="bold" />
            <TextView
                android:id="@android:id/summary"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_marginTop="4dp"
                android:textColor="#91A9C0"
                android:textSize="12sp"
                android:visibility="gone" />
        </LinearLayout>

        <FrameLayout
            android:id="@android:id/widget_frame"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginStart="10dp" />
    </LinearLayout>
</com.google.android.material.card.MaterialCardView>
""", encoding="utf-8")

category_layout = resource_root / "layout/ksz_preference_category.xml"
category_layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:orientation="vertical"
    android:paddingStart="20dp"
    android:paddingTop="22dp"
    android:paddingEnd="20dp"
    android:paddingBottom="8dp">
    <TextView
        android:id="@android:id/title"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:textColor="#61DDF5"
        android:textSize="11sp"
        android:textStyle="bold"
        android:letterSpacing="0.08" />
    <TextView
        android:id="@android:id/summary"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:layout_marginTop="4dp"
        android:textColor="#7893AD"
        android:textSize="11sp"
        android:visibility="gone" />
</LinearLayout>
""", encoding="utf-8")

for filename in ("main_settings.xml", "byedpi_ui_settings.xml", "byedpi_cmd_settings.xml"):
    target = resource_root / "xml" / filename
    if not target.is_file():
        raise SystemExit(f"Expected DPI preference screen missing: {target}")
    tree = ET.parse(target)
    screen = tree.getroot()
    app_layout = "{http://schemas.android.com/apk/res-auto}layout"
    android_key = "{http://schemas.android.com/apk/res/android}key"
    touched = 0
    for node in screen.iter():
        tag = node.tag.rsplit("}", 1)[-1]
        if tag == "PreferenceScreen":
            continue
        if tag.endswith("PreferenceCategory"):
            node.set(app_layout, "@layout/ksz_preference_category")
            continue
        if tag.endswith("Preference"):
            node.set(app_layout, "@layout/ksz_preference_card")
            touched += 1
    if touched == 0:
        raise SystemExit(f"No preference rows found in {filename}; refusing an empty redesign")
    tree.write(target, encoding="utf-8", xml_declaration=True)

print("KSZ DPI visual system installed: branded screen shell + card-based preference rows; preference keys preserved")


#!/usr/bin/env python3
"""Add the Prizrak profile screen and entry point to the generated Android app.

ADR-0012: keep the profile UI separate from the existing DPI/AWG VPN owners.
"""
from pathlib import Path
import re
import sys

root = Path(sys.argv[1])
layout = root / "app/src/main/res/layout/activity_main.xml"
source = layout.read_text(encoding="utf-8")
if 'android:id="@+id/prizrak_button"' not in source:
    # The diagnostics button is nested inside diagnostics_card. Inserting after
    # the button's XML tag puts Prizrak INSIDE that card and visually overlays
    # the following content. Insert after the containing card instead.
    match = re.search(
        r'<com\.google\.android\.material\.button\.MaterialButton\b'
        r'(?:(?!/>).)*android:id="@\+id/diagnostics_button"(?:(?!/>).)*/>',
        source, re.S,
    )
    if not match:
        raise SystemExit("Prizrak UI: could not locate the diagnostics button")

    if "<ScrollView" in source:
        # Place Prizrak after the diagnostics card, not merely after its
        # button. The button can be nested in a MaterialCardView; inserting
        # after the button would nest Prizrak inside that card.
        card_open = source.rfind("<com.google.android.material.card.MaterialCardView", 0, match.start())
        card_close = source.find("</com.google.android.material.card.MaterialCardView>", match.end())
        if card_open >= 0 and card_close >= 0:
            previous_close = source.rfind("</com.google.android.material.card.MaterialCardView>", 0, match.start())
            if previous_close < card_open:
                insert_at = card_close + len("</com.google.android.material.card.MaterialCardView>")
            else:
                insert_at = match.end()
        else:
            insert_at = match.end()
        button = """
  <com.google.android.material.card.MaterialCardView
   android:id="@+id/prizrak_card" android:layout_width="match_parent"
   android:layout_height="wrap_content" android:layout_marginTop="11dp"
   app:cardBackgroundColor="#11243A" app:cardCornerRadius="20dp"
   app:cardElevation="0dp" app:strokeColor="#29465F" app:strokeWidth="1dp">
   <com.google.android.material.button.MaterialButton
    android:id="@+id/prizrak_button" android:layout_width="match_parent"
    android:layout_height="76dp" android:gravity="center_vertical|start"
    android:insetTop="0dp" android:insetBottom="0dp"
    android:paddingStart="20dp" android:paddingEnd="20dp"
    android:textAlignment="viewStart"
    android:text="Prizrak Core · импорт / подключить"
    android:textAllCaps="false" android:textColor="#F1F6FC"
    android:textSize="14sp" android:textStyle="bold"
    app:backgroundTint="#11243A" app:cornerRadius="20dp"
    app:rippleColor="#334FD8F2" />
  </com.google.android.material.card.MaterialCardView>
"""
    else:
        # Legacy ConstraintLayout dashboard: keep the button as a sibling,
        # anchored below diagnostics and above the footer.
        button = """
    <com.google.android.material.button.MaterialButton
        android:id="@+id/prizrak_button"
        android:layout_width="0dp"
        android:layout_height="52dp"
        android:layout_marginBottom="16dp"
        android:text="Prizrak Core · импорт / подключить"
        android:textAllCaps="false"
        android:textColor="#FFFFFFFF"
        android:textSize="14sp"
        android:textStyle="bold"
        app:backgroundTint="#24415A"
        app:cornerRadius="16dp"
        app:layout_constraintTop_toBottomOf="@id/diagnostics_button"
        app:layout_constraintBottom_toTopOf="@id/footer_note"
        app:layout_constraintVertical_bias="0.0"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintEnd_toEndOf="parent" />"""
        diagnostics_start = source.find('android:id="@+id/diagnostics_button"')
        diagnostics_end = source.find("/>", diagnostics_start)
        diagnostics_block = source[diagnostics_start:diagnostics_end]
        if 'app:layout_constraintBottom_toTopOf="@id/footer_note"' in diagnostics_block:
            diagnostics_block = diagnostics_block.replace(
                'app:layout_constraintBottom_toTopOf="@id/footer_note"',
                'app:layout_constraintBottom_toTopOf="@id/prizrak_button"', 1
            )
            if 'app:layout_constraintVertical_bias=' not in diagnostics_block:
                diagnostics_block += '\n        app:layout_constraintVertical_bias="0.0"'
            source = source[:diagnostics_start] + diagnostics_block + source[diagnostics_end:]
            match = re.search(
                r'(<com\.google\.android\.material\.button\.MaterialButton\b'
                r'(?:(?!/>).)*android:id="@\+id/diagnostics_button"(?:(?!/>).)*/>)',
                source, re.S,
            )
            if not match:
                raise SystemExit("Prizrak UI: diagnostics button disappeared while patching constraints")
        insert_at = match.end()

    source = source[:insert_at] + button + source[insert_at:]
    layout.write_text(source, encoding="utf-8")

main = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt"
kotlin = main.read_text(encoding="utf-8")
anchor = "        binding.awgButton.setOnClickListener {"
if "binding.prizrakButton.setOnClickListener" not in kotlin:
    if anchor not in kotlin:
        raise SystemExit("Prizrak UI: could not locate MainActivity AWG listener")
    listener = """        binding.prizrakButton.setOnClickListener {
            startActivity(Intent(this, com.kotestrategyz.android.PrizrakActivity::class.java))
        }

"""
    kotlin = kotlin.replace(anchor, listener + anchor, 1)
main.write_text(kotlin, encoding="utf-8")

manifest = root / "app/src/main/AndroidManifest.xml"
xml = manifest.read_text(encoding="utf-8")
if "com.kotestrategyz.android.PrizrakActivity" not in xml:
    activity = '        <activity android:name="com.kotestrategyz.android.PrizrakActivity" android:exported="false" />\\n'
    xml = xml.replace("</application>", activity + "    </application>", 1)
if "com.kotestrategyz.android.PrizrakControlService" not in xml:
    control_service = '        <service android:name="com.kotestrategyz.android.PrizrakControlService" android:process=":prizrak" android:exported="false" />\\n'
    xml = xml.replace("</application>", control_service + "    </application>", 1)
manifest.write_text(xml, encoding="utf-8")

# Keep the Go Core library outside NDK_LIBS_OUT: runNdkBuild owns and may
# replace app/src/main/jniLibs. Gradle merges this dedicated directory into APKs.
gradle = root / "app/build.gradle.kts"
gradle_source = gradle.read_text(encoding="utf-8")
if 'jniLibs.srcDir("src/main/prizrakJniLibs")' not in gradle_source:
    marker = "android {\n"
    if marker not in gradle_source:
        raise SystemExit("Prizrak packaging: could not locate android block in app/build.gradle.kts")
    gradle_source = gradle_source.replace(
        marker,
        marker + '    sourceSets {\n        getByName("main") {\n            jniLibs.srcDir("src/main/prizrakJniLibs")\n        }\n    }\n\n',
        1,
    )
    gradle.write_text(gradle_source, encoding="utf-8")

print("Prizrak profile import/start/stop screen and main-menu entry point integrated.")

#!/usr/bin/env python3
"""Apply KSZ Cyber Cat launcher vector assets to the generated Android app."""
from pathlib import Path
import sys
if len(sys.argv) != 2:
    raise SystemExit("usage: apply-cyber-cat-icon.py <ByeDPIAndroid checkout>")
root=Path(sys.argv[1]).resolve()
res=root/"app/src/main/res"
manifest=root/"app/src/main/AndroidManifest.xml"
if not manifest.is_file():
    raise SystemExit(f"Generated manifest not found: {manifest}")
manifest_text=manifest.read_text(encoding="utf-8")
# Upstream manifest formatting can vary between tags. Patch the actual
# application element instead of requiring pre-existing icon attributes.
import re
app_match=re.search(r"<application\\b[^>]*>", manifest_text, flags=re.S)
if not app_match:
    raise SystemExit("AndroidManifest.xml has no application element")
app_tag=app_match.group(0)
for attr, value in (("icon", "@mipmap/ic_launcher"), ("roundIcon", "@mipmap/ic_launcher_round")):
    pattern=rf'android:{attr}\\s*=\\s*"[^"]*"'
    if re.search(pattern, app_tag):
        app_tag=re.sub(pattern, f'android:{attr}="{value}"', app_tag, count=1)
    else:
        app_tag=app_tag[:-1] + f' android:{attr}="{value}">'
manifest_text=manifest_text[:app_match.start()] + app_tag + manifest_text[app_match.end():]
manifest.write_text(manifest_text, encoding="utf-8")
drawable=res/"drawable"; drawable.mkdir(parents=True,exist_ok=True)
shape='''<path android:fillColor="#111B35" android:pathData="M8,45 L17,12 L39,27 Q54,19 69,27 L91,12 L100,45 Q104,68 91,83 Q77,98 54,99 Q31,98 17,83 Q4,68 8,45Z"/>
<path android:fillColor="#263B63" android:pathData="M14,44 L20,20 L39,34 Q54,27 69,34 L88,20 L94,44 Q97,65 84,78 Q71,91 54,92 Q37,91 24,78 Q11,65 14,44Z"/>
<path android:fillColor="#070D1D" android:pathData="M22,52 Q34,39 48,51 Q36,64 22,57Z M86,52 Q74,39 60,51 Q72,64 86,57Z"/>
<path android:fillColor="#00E5FF" android:pathData="M26,53 Q36,44 45,52 Q36,61 26,56Z M82,53 Q72,44 63,52 Q72,61 82,56Z"/>
<path android:fillColor="#081226" android:pathData="M35,48 L37,58 L39,48Z M73,48 L75,58 L77,48Z"/>
<path android:fillColor="#D9F8FF" android:pathData="M29,51 L32,49 L33,52Z M75,51 L78,49 L79,52Z"/>
<path android:fillColor="#B7C9E8" android:pathData="M48,69 Q54,64 60,69 L54,75Z"/>
<path android:fillColor="#8A5CFF" android:pathData="M50,70 L54,72 L58,70 L54,76Z"/>
<path android:fillColor="#00D9F5" android:pathData="M53,6 L55,6 L55,24 L64,32 L62,34 L53,26Z M22,31 L34,38 L33,40 L20,33Z M86,31 L74,38 L75,40 L88,33Z M53,79 L55,79 L55,89 L53,89Z M31,82 L40,88 L39,90 L29,84Z M77,82 L68,88 L69,90 L79,84Z"/>
<path android:fillColor="#8A5CFF" android:pathData="M8,45 L18,49 L17,51 L7,48Z M100,45 L90,49 L91,51 L101,48Z"/>
<path android:fillColor="#00D9F5" android:pathData="M12,62 L26,66 L25,68 L11,64Z M96,62 L82,66 L83,68 L97,64Z M52,84 L56,84 L56,88 L52,88Z"/>'''
def vector(bg, safe=False):
    art = f'<group android:scaleX="0.72" android:scaleY="0.72" android:translateX="15.12" android:translateY="15.12">{shape}</group>' if safe else shape
    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
{bg}{art}
</vector>
'''
(drawable/"ksz_cyber_cat_foreground.xml").write_text(vector("", safe=True),encoding="utf-8")
(drawable/"ksz_cyber_cat_full.xml").write_text(vector('<path android:fillColor="#030817" android:pathData="M0,0h108v108h-108z"/>\n<path android:fillColor="#10203C" android:pathData="M54,4 A50,50 0,1 0,54 104 A50,50 0,1 0,54 4"/>\n'),encoding="utf-8")
mipmap=res/"mipmap"; mipmap.mkdir(parents=True,exist_ok=True)
for n in ("ic_launcher.xml","ic_launcher_round.xml"): (mipmap/n).write_text(vector('<path android:fillColor="#030817" android:pathData="M0,0h108v108h-108z"/>\\n<path android:fillColor="#10203C" android:pathData="M54,4 A50,50 0,1 0,54 104 A50,50 0,1 0,54 4"/>\\n'),encoding="utf-8")
adaptive=res/"mipmap-anydpi-v26"; adaptive.mkdir(parents=True,exist_ok=True)
xml='''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
<background android:drawable="@color/ic_launcher_background"/>
<foreground android:drawable="@drawable/ksz_cyber_cat_foreground"/>
</adaptive-icon>
'''
for n in ("ic_launcher.xml","ic_launcher_round.xml"): (adaptive/n).write_text(xml,encoding="utf-8")
values=res/"values"; values.mkdir(parents=True,exist_ok=True)
(values/"ic_launcher_background.xml").write_text('<?xml version="1.0" encoding="utf-8"?>\n<resources><color name="ic_launcher_background">#030817</color></resources>\n',encoding="utf-8")
print("KSZ Cyber Cat vector launcher icon applied (legacy + adaptive, API 24+).")

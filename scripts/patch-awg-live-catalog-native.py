#!/usr/bin/env python3
"""Add the bounded live GeoIP/GeoSite snapshot JNI entry point to pinned AWG."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch-awg-live-catalog-native.py <awg tunnel root>")

root = Path(sys.argv[1])
backend_path = root / "src/main/java/org/amnezia/awg/backend/GoBackend.java"
facade_path = root / "src/main/java/org/amnezia/awg/GoBackend.java"
api_path = root / "tools/libwg-go/api-android.go"
jni_path = root / "tools/libwg-go/jni.c"
for path in (backend_path, facade_path, api_path, jni_path):
    if not path.is_file():
        raise SystemExit(f"Required pinned AWG source is missing: {path}")

def add_once(source, marker, anchor, replacement, label):
    if marker in source:
        return source
    count = source.count(anchor)
    if count != 1:
        raise SystemExit(f"Expected exactly one {label} anchor, found {count}")
    return source.replace(anchor, replacement, 1)

backend = backend_path.read_text(encoding="utf-8")
facade = facade_path.read_text(encoding="utf-8")
api = api_path.read_text(encoding="utf-8")
jni = jni_path.read_text(encoding="utf-8")

backend = add_once(
    backend,
    "public int replaceLiveCatalogSnapshot(final Tunnel tunnel, final String snapshot)",
    "    public void setStatusCallback(@Nullable final StatusCallback callback) {",
    """    /**
     * Replace the live KSZ GeoIP/GeoSite snapshot without restarting the tunnel.
     * The caller must verify the catalog publisher signature before calling.
     */
    public int replaceLiveCatalogSnapshot(final Tunnel tunnel, final String snapshot) {
        if (snapshot == null || snapshot.isEmpty() || snapshot.length() > (16 * 1024 * 1024))
            return -1;
        // JNI GetStringUTFChars uses modified UTF-8. Require ASCII JSON at
        // this boundary; non-ASCII values must be represented with JSON escapes.
        for (int i = 0; i < snapshot.length(); ++i) {
            if (snapshot.charAt(i) > 0x7f)
                return -1;
        }
        if (tunnel != currentTunnel || currentTunnelHandle < 0)
            return -2;
        return awgReplaceLiveCatalogSnapshot(currentTunnelHandle, snapshot);
    }

    public void setStatusCallback(@Nullable final StatusCallback callback) {""",
    "backend catalog entry point",
)
facade = add_once(
    facade,
    "public static native int awgReplaceLiveCatalogSnapshot(int handle, String snapshot);",
    "    public static native void awgTurnOff(int handle);",
    "    public static native void awgTurnOff(int handle);\n\n    public static native int awgReplaceLiveCatalogSnapshot(int handle, String snapshot);",
    "Java JNI catalog declaration",
)
api = add_once(
    api,
    "func awgReplaceLiveCatalogSnapshot(tunnelHandle int32, snapshot string) int32",
    "//export awgGetSocketV4",
    """//export awgReplaceLiveCatalogSnapshot
func awgReplaceLiveCatalogSnapshot(tunnelHandle int32, snapshot string) int32 {
    tunnelHandlesMu.RLock()
    defer tunnelHandlesMu.RUnlock()
    handle, ok := tunnelHandles[tunnelHandle]
    if !ok { return -2 }
    if err := handle.device.KSZReplaceLiveCatalogSnapshot([]byte(snapshot)); err != nil { return -1 }
    return 0
}

//export awgGetSocketV4""",
    "Go catalog export",
)
jni = add_once(
    jni,
    "Java_org_amnezia_awg_GoBackend_awgReplaceLiveCatalogSnapshot",
    "extern void awgTurnOff(int handle);",
    "extern void awgTurnOff(int handle);\nextern int awgReplaceLiveCatalogSnapshot(int handle, struct go_string snapshot);",
    "JNI catalog native declaration",
)
jni = add_once(
    jni,
    "Java_org_amnezia_awg_GoBackend_awgReplaceLiveCatalogSnapshot(JNIEnv",
    "JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)",
    """JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgReplaceLiveCatalogSnapshot(JNIEnv *env, jclass c, jint handle, jstring snapshot)
{
    if (snapshot == NULL) return -1;
    const char *snapshot_str = (*env)->GetStringUTFChars(env, snapshot, 0);
    if (snapshot_str == NULL) return -1;
    size_t snapshot_len = (*env)->GetStringUTFLength(env, snapshot);
    int ret = awgReplaceLiveCatalogSnapshot(handle, (struct go_string){
        .str = snapshot_str,
        .n = snapshot_len
    });
    (*env)->ReleaseStringUTFChars(env, snapshot, snapshot_str);
    return ret;
}

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)""",
    "JNI catalog bridge",
)
backend_path.write_text(backend, encoding="utf-8")
facade_path.write_text(facade, encoding="utf-8")
api_path.write_text(api, encoding="utf-8")
jni_path.write_text(jni, encoding="utf-8")
print("KSZ live catalog snapshot JNI entry point patched into the existing AWG backend.")

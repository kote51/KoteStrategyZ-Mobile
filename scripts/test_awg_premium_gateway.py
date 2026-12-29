#!/usr/bin/env python3
"""Verify the Premium Gateway transport is attached to the existing AWG Go runtime."""
# Architecture contract: ADR-0013.
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
go_root = root / "tools/libwg-go/amneziawg-go"
go_mod = (go_root / "go.mod").read_text(encoding="utf-8")
go = (go_root / "premium_gateway.go").read_text(encoding="utf-8")
jni = (root / "tools/libwg-go/jni.c").read_text(encoding="utf-8")
java = (root / "src/main/java/org/amnezia/awg/GoBackend.java").read_text(encoding="utf-8")

checks = {
    "pinned official libagw v1.0.8 dependency": "github.com/amnezia-vpn/libagw v1.0.8" in go_mod,
    "uses the pure-Go Gateway package": '"github.com/amnezia-vpn/libagw/gateway"' in go,
    "exports the JNI transport entry point": "//export kszPremiumGatewayPost" in go,
    "limits request to v1/config": 'endpoint != "v1/config"' in go,
    "fails closed without trusted Gateway environment": "gateway_environment_not_provisioned" in go,
    "restricts Gateway host to the official Amnezia host": 'strings.EqualFold(parsed.Hostname(), "gw.amnezia.org")' in go,
    "rejects arbitrary endpoint paths and URL credentials": "parsed.User != nil" in go and "parsed.RawQuery != \"\"" in go,
    "requires Premium AWG API-key payload": 'request.ServiceProtocol != "awg"' in go and 'request.AuthData.APIKey == ""' in go,
    "uses bounded request context": "context.WithTimeout(context.Background(), 45*time.Second)" in go,
    "passes only Amnezia Premium failover context": 'opts.ServiceType != "amnezia-premium"' in go,
    "returns Gateway trace without raw endpoint logging": "response.Trace.String()" in go,
    "JNI bridge calls the Go export": "Java_org_amnezia_awg_GoBackend_kszPremiumGatewayPost" in jni and "kszPremiumGatewayPost(" in jni,
    "Java native declaration matches JNI bridge": "kszPremiumGatewayPost(String configJson, String endpoint, String payloadJson, String optionsJson)" in java,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("OK   " if ok else "FAIL ") + name)
if failed:
    raise SystemExit("Premium Gateway bridge contract failed: " + "; ".join(failed))

# Do not introduce a second c-shared library: this transport is compiled into
# the existing AmneziaWG userspace engine and its existing JNI library.
if (root / "tools/libwg-go/libagw.so").exists():
    raise SystemExit("Unexpected standalone libagw.so: duplicate Go runtime is forbidden")
print("Premium Gateway bridge contract: OK (single existing AWG Go runtime)")

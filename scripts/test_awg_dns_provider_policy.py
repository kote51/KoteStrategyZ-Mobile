#!/usr/bin/env python3
"""Source guard for selecting classic DNS endpoints in AmneziaWG profiles."""
from pathlib import Path

activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
policy = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AwgDnsProviderPolicy.kt").read_text(encoding="utf-8")
catalog = Path("core/src/main/kotlin/com/kotestrategyz/core/DnsProviderCatalog.kt").read_text(encoding="utf-8")
editor = Path("core/src/main/kotlin/com/kotestrategyz/core/AwgInterfaceConfigEditor.kt").read_text(encoding="utf-8")

checks = {
    "DNS provider control is visible": 'text = "DNS-провайдер для AmneziaWG"' in activity,
    "provider selection is persisted": "AwgDnsProviderPolicy.select" in activity and "putString(PROVIDER_ID" in policy,
    "source profile is retained when resetting": "AwgDnsProviderPolicy.clear" in activity and "if (providerId == null) return configText" in policy,
    "provider endpoints come from shared catalog": "DnsProviderCatalog.get(providerId)" in policy and "dnsServerAddresses" in policy,
    "catalog explicitly exposes classic DNS endpoints": "dnsServerAddresses: List<String>" in catalog,
    "DNS directive uses the tested Interface editor": "AwgInterfaceConfigEditor.replaceDnsServers" in policy and "Regex" in editor and "keysToReplace" in editor,
    "selected DNS policy is applied before AWG config parsing": "AwgDnsProviderPolicy.apply(" in activity and activity.index("AwgDnsProviderPolicy.apply(") < activity.index("AmneziaWgController.connect("),
    "endpoint count and values are bounded": "servers.size <= 4" in policy and "DNS_PROVIDER_ENDPOINTS_INVALID" in policy,
}
missing = [label for label, ok in checks.items() if not ok]
if missing:
    raise SystemExit("AWG DNS provider policy regression: " + ", ".join(missing))
print("AWG DNS provider policy source checks passed (real DNS reachability still requires device tests)")

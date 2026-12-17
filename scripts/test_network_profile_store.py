#!/usr/bin/env python3
"""Source-contract checks for versioned, privacy-preserving network profile persistence."""
from pathlib import Path

source = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkProfileStore.kt"
).read_text(encoding="utf-8")

required = [
    "enum class NetworkProfileSlot { HOME_WIFI, MOBILE, PUBLIC_WIFI, CUSTOM }",
    'private const val KEY = "ksz_network_profiles_v1"',
    "private const val SCHEMA_VERSION = 1",
    'root.getInt("version") == SCHEMA_VERSION',
    '"strategy_profile_id"',
    '"ip_family_mode"',
    '"network_kind"',
    '"network_identity_hash"',
    '"auto_switch_enabled"',
    '"pinned_slot"',
    "fun load(): NetworkProfileSettings?",
    "fun save(settings: NetworkProfileSettings): Boolean",
    "fun clear(): Boolean",
    "StrategyCatalog.isAndroidV013FamilyId(strategyId)",
    'storedId == "balanced"',
    'NetworkProfile("bbdpi-v013-1", IpFamilyMode.AUTO)',
    "}.getOrNull()",
    "}.getOrDefault(false)",
    "NetworkProfileSlot.HOME_WIFI",
    "NetworkProfileSlot.PUBLIC_WIFI",
    "NetworkKind.CELLULAR",
    "NetworkKind.WIFI",
    'Regex("(?i)[0-9a-f]{64}")',
]
missing = [token for token in required if token not in source]
if missing:
    raise SystemExit("Network profile persistence contract missing: " + ", ".join(missing))

activity = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt"
).read_text(encoding="utf-8")
for token in (
    "val lastProfileEvent = java.util.concurrent.atomic.AtomicReference<String?>(null)",
    "active.networkId",
    "lastProfileEvent.getAndSet(signature) != signature",
    "lastProfileEvent.set(null)",
):
    if token not in activity:
        raise SystemExit(f"Network profile event deduplication contract missing: {token}")

for forbidden in ['.put("ssid"', '.put("bssid"', '.put("network_name"']:
    if forbidden in source.lower():
        raise SystemExit(f"Raw network identifier persistence is forbidden: {forbidden}")


runtime = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkProfileRuntime.kt"
).read_text(encoding="utf-8")
runtime_required = [
    "fun rememberCurrentNetwork(",
    "fun evaluate(snapshot: NetworkSnapshot)",
    "snapshot.validated",
    "snapshot.hasInternetCapability",
    "identityHash(snapshot)",
    "MessageDigest.getInstance(\"SHA-256\")",
    "NetworkProfileSelector.select(",
    "previousNetworkKind = previousNetworkKind",
    "settings.pinnedSlot",
    "settings.autoSwitchEnabled",
    "singleOrNull()",
    "fun currentSettings(): NetworkProfileSettings",
    "fun setAutomaticSelection(enabled: Boolean): Boolean",
    "fun pinProfile(slot: NetworkProfileSlot): Boolean",
    "fun clearPinAndEnableAutomaticSelection(): Boolean",
    "fun updateProfilePolicy(",
    "fun resolveServiceProfiles(",
    "StrategyCatalog.resolveAndroidV013Family(family, service)",
    "fallbackByService[service]",
]
missing_runtime = [token for token in runtime_required if token not in runtime]
if missing_runtime:
    raise SystemExit("Network profile runtime contract missing: " + ", ".join(missing_runtime))

activity = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt"
).read_text(encoding="utf-8")
activity_required = [
    "KoteNetworkMonitor(",
    "startNetworkProfileMonitor()",
    "connectivity.activeNetwork?.hashCode()",
    "saveCurrentNetworkProfile()",
    "profileRuntime.rememberCurrentNetwork(snapshot, slot)",
    '"apply" to "selection_only_no_route_change"',
    "StrategyCatalog.androidV013FamilyIds()",
    '"Стратегия ByeDPI · ${slotLabel(slot)}"',
    '"apply" to "selection_only_no_engine_restart"',
    'text = "Автоматически выбирать профиль по активной сети"',
    'text = "Закрепить профиль вручную"',
    'text = "Настроить IP-режим профиля"',
    'text = "Снять закрепление · включить Авто"',
    "choosePinnedNetworkProfile()",
    "editNetworkProfilePolicy()",
    "profileRuntime.pinProfile(slot)",
    "profileRuntime.updateProfilePolicy(",
    "networkMonitor?.close()",
    "val diagnosticProfileRuntime = NetworkProfileRuntime(this)",
    "val profileDecision = diagnosticProfileRuntime.evaluate(snapshot)",
    "val mode = profileDecision?.profile?.ipFamilyMode ?: fallbackMode",
    '"network_diagnostics_profile_mode"',
    '"diagnostics_only_no_route_change"',
    '"source" to modeSource',
]
missing_activity = [token for token in activity_required if token not in activity]
if missing_activity:
    raise SystemExit("Network profile activity integration missing: " + ", ".join(missing_activity))

 
# Saved AmneziaWG profiles are presented as compact KSZ cards without changing
# encrypted storage or the existing connect/rename/delete actions.
awg_activity = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt"
).read_text(encoding="utf-8")
profile_ui_required = [
    "private fun showProfilesDialog()",
    "SavedAmneziaProfilesStore.list(applicationContext)",
    "SavedAmneziaProfilesStore.rename(applicationContext, profile.id",
    "SavedAmneziaProfilesStore.delete(applicationContext, profile.id)",
    "background = roundedBackground(KszTheme.surfaceRaised, dp(16), KszTheme.strokeSubtle, dp(1))",
    'text = "Подключить"',
    'text = "Ещё"',
    'text = "Сохранено: ${profiles.size} / 20 · конфиги зашифрованы локально"',
    "dialog.dismiss()",
    "showProfileActions(profile)",
]
missing_profile_ui = [token for token in profile_ui_required if token not in awg_activity]
if missing_profile_ui:
    raise SystemExit("Saved AmneziaWG profile card UI missing: " + ", ".join(missing_profile_ui))


engine_patch = Path("scripts/prepare-native-routing.py").read_text(encoding="utf-8")
engine_required = [
    "NetworkProfileRuntime(this)",
    "profileRuntime.resolveServiceProfiles(physicalSnapshot, services, fallbackProfiles)",
    "NetworkSnapshot.from(network, capabilities, connectivity.getLinkProperties(network))",
    "KSZServiceEngineManager.startAndVerify(this, profiles)",
    "network_profile_startup_rollback_started",
    "KSZServiceEngineManager.startAndVerify(this, rollbackProfiles)",
    "network_profile_startup_rollback_verified",
    "safeStrategyController.adoptVerifiedProfiles(actualProfiles)",
    "network_profile_controller_baseline_synced",
    "return verified + restored",
]
missing_engine = [token for token in engine_required if token not in engine_patch]
if missing_engine:
    raise SystemExit("Engine startup profile application/rollback missing: " + ", ".join(missing_engine))

print("KSZ versioned profile persistence, saved-config card UI, supported strategy selection and safe wiring: OK")

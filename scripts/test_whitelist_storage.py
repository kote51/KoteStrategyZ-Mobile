#!/usr/bin/env python3
from pathlib import Path

source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedWhitelistSnapshotsStore.kt").read_text(encoding="utf-8")
source_registry = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedWhitelistSourcesStore.kt").read_text(encoding="utf-8")

required = [
    "AES/GCM/NoPadding",
    "AndroidKeyStore",
    "KeyGenParameterSpec",
    "AtomicFile",
    "noBackupFilesDir",
    "MAX_FILE_BYTES",
    "MAX_SNAPSHOTS",
    "MAX_RULES_PER_SNAPSHOT",
    "MAX_TOTAL_RULES",
    "WhitelistNormalizer.normalize",
    "WhitelistPurpose",
    ".put(\"purpose\", snapshot.purpose.name)",
    "rule.purpose == snapshot.purpose",
    "WHITELIST_TIER_CHANGE_REQUIRES_REVIEW",
    "WHITELIST_PURPOSE_CHANGE_REQUIRES_REVIEW",
    "WHITELIST_STORE_DUPLICATE_SOURCE",
    "sourceIds.add(sourceId)",
    "cipher.doFinal(packed, IV_LENGTH, packed.size - IV_LENGTH)",
    "GCMParameterSpec(TAG_BITS, packed, 0, IV_LENGTH)",
    "sourceIdPattern.matches(snapshot.sourceId)",
    "contentSha256Pattern.matches(snapshot.contentSha256)",
    "HashSet<Pair<WhitelistRuleType, String>>(snapshot.rules.size)",
    "ruleKeys.add(rule.type to rule.value)",
    "atomic.finishWrite(output)",
    "atomic.failWrite(output)",
]
missing = [item for item in required if item not in source]
if missing:
    raise SystemExit("Encrypted whitelist snapshot storage contract missing: " + ", ".join(missing))

if "packed.copyOfRange(0, IV_LENGTH)" in source:
    raise SystemExit("Whitelist decryption must pass the IV slice without copying it")

if "sources.map { it.id }.distinct()" in source_registry:
    raise SystemExit("Whitelist source duplicate validation must not allocate mapped and distinct lists")

if "packed.copyOfRange(IV_LENGTH, packed.size)" in source:
    raise SystemExit("Whitelist decryption must not allocate a second ciphertext-sized byte array")
if 'snapshot.rules.map { "${it.type}:${it.value}" }.distinct()' in source:
    raise SystemExit("Whitelist duplicate validation must not allocate mapped and distinct intermediate lists")

for forbidden in ("SharedPreferences", "Log.d(", "Log.i(", "KszEventLog.record"):
    if forbidden in source:
        raise SystemExit("Whitelist snapshot store must not persist to preferences or log feed contents: " + forbidden)


activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")

for item in ("WhitelistSourceTier.COMMUNITY", "WhitelistSourceRegistry", "WhitelistPurpose", "AtomicFile", "noBackupFilesDir", "source.purpose.name", "val sourceIds = HashSet<String>(json.length())", 'require(sourceIds.add(source.id)) { "WHITELIST_SOURCE_DUPLICATE" }'):
    if item not in source_registry:
        raise SystemExit("Community whitelist source registry contract missing: " + item)
if "WhitelistSourceTier.KSZ_VERIFIED" in source_registry:
    raise SystemExit("User-managed sources must never self-promote to KSZ_VERIFIED")
for item in ("showWhitelistSourcesDialog", "refreshWhitelistSource", "showWhitelistPurposeDialog", "WhitelistPurpose.values()", "purpose = purposes[purposeSpinner.selectedItemPosition]", "Изменить назначение данных", "Назначение: ${whitelistPurposeLabel(candidate.purpose)}", "Сохранить снимок", "Маршруты не изменены"):
    if item not in activity:
        raise SystemExit("Whitelist source-manager UI contract missing: " + item)

activity_required = (
    'Добавить MTS community feed',
    'ru-mts-community-cidr',
    'https://raw.githubusercontent.com/escapingworm/russia-whitelist/refs/heads/main/ru-whitelist-cidr.txt',
    'WhitelistSourceFormat.CIDR_TEXT',
    'WhitelistPurpose.UNCLASSIFIED',
    'WhitelistSourceTier.COMMUNITY',
)
for item in activity_required:
    if item not in activity:
        raise SystemExit("Recommended MTS community feed contract missing: " + item)

print("Encrypted whitelist storage and community source-manager contracts passed.")

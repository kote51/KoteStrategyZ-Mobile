#!/usr/bin/env python3
"""Regression guards for IPv4/IPv6 diagnostics, bounded retry, and ByeDPI strategy trials."""
from pathlib import Path

root = Path(".")
read = lambda path: (root / path).read_text(encoding="utf-8")

diagnostics = read("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt")
activity = read("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt")
recovery = read("core/src/main/kotlin/com/kotestrategyz/core/ConnectionRecoveryPolicy.kt")
engine_host = read("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineHost.kt")
breaker = read("core/src/main/kotlin/com/kotestrategyz/core/MtProtoCircuitBreaker.kt")
breaker_test = read("core/src/test/kotlin/com/kotestrategyz/core/MtProtoCircuitBreakerTest.kt")
candidate = read("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZStrategyTestService.kt")
catalog = read("core/src/main/kotlin/com/kotestrategyz/core/StrategyCatalog.kt")
catalog_test = read("core/src/test/kotlin/com/kotestrategyz/core/StrategyCatalogTest.kt")
safe = read("core/src/main/kotlin/com/kotestrategyz/core/SafeStrategyController.kt")
safe_test = read("core/src/test/kotlin/com/kotestrategyz/core/SafeStrategyControllerTest.kt")
retry_test = read("core/src/test/kotlin/com/kotestrategyz/core/ConnectionRecoveryPolicyTest.kt")

# DNS resolution and absence of an A/AAAA record are different outcomes.
for token in [
    "network.getAllByName(host).toList()",
    "val resolved = allResolved.filter",
    "DiagnosticStage.ADDRESS_FAMILY",
    'tcp.detail == "NO_ADDRESS_FOR_FAMILY" -> DiagnosticStage.ADDRESS_FAMILY',
    'dns = DiagnosticStep(true, dnsElapsed, "RESOLVED_" + allResolved.size',
    'tcp = DiagnosticStep(false, 0L, "NO_ADDRESS_FOR_FAMILY")',
]:
    if token not in diagnostics:
        raise SystemExit(f"IPv4/IPv6 diagnostic distinction missing: {token}")
for token in ["IPv4-адреса:", "IPv6-адреса:", "item.resolvedAddresses.joinToString", "item.otherFamilyAddresses", "item.failedStage"]:
    if token not in activity:
        raise SystemExit(f"Network Lab does not expose family evidence: {token}")

# Engine retry timestamps are monotonic and bounded, not tied to wall-clock changes.
for token in ["nextAttemptAtMs", "healthySinceMs", "maxRetries", "maxDelayMs", "isRetryDue"]:
    if token not in recovery:
        raise SystemExit(f"Bounded recovery policy missing: {token}")
if "recoveryPolicy.onFailure(recoveryState, android.os.SystemClock.elapsedRealtime())" not in engine_host:
    raise SystemExit("Engine retry policy must receive monotonic elapsedRealtime")
if "recoveryPolicy.onFailure(recoveryState, System.currentTimeMillis())" in engine_host:
    raise SystemExit("Engine retry policy still uses wall-clock time")
if "retryDeadlineIsIndependentOfWallClockEpoch" not in retry_test:
    raise SystemExit("Monotonic retry-deadline regression test missing")

# Circuit breaker must admit one half-open probe only after the open wait expires.
for token in ["State.OPEN", "State.HALF_OPEN", "halfOpenInFlight", "openedAtMs + waitMs", "minimumHalfOpenIntervalMs"]:
    if token not in breaker:
        raise SystemExit(f"Circuit-breaker half-open invariant missing: {token}")
for token in ["sixFailuresDoNotProbeAt29SecondsButAllowExactlyOneAt31Seconds", "onlyOneHalfOpenProbeIsAllowedAndFailedProbeReopensCircuit"]:
    if token not in breaker_test:
        raise SystemExit(f"Circuit-breaker regression test missing: {token}")

# Candidate ByeDPI tests must pass exact argv tokens just like the live engine host.
if "ByeDpiProxyCmdPreferences(commandArgs)" not in candidate:
    raise SystemExit("Candidate ByeDPI engine must use the argv constructor")
if 'joinToString(" ")' in candidate or "ByeDpiProxyCmdPreferences(command)" in candidate:
    raise SystemExit("Candidate strategy path reparses arguments through a command string")
if "token.replace(\"{sni}\"" not in candidate:
    raise SystemExit("Candidate strategy must resolve the service SNI placeholder per token")
for token in ["CompletableDeferred<Int>()", "-1001 -> \"NATIVE_ARGS_REJECTED\"", "-1002 -> \"NATIVE_LISTENER_FAILED\"", '"strategy_candidate_native_exit"', '"strategy_candidate_failed"']:
    if token not in candidate:
        raise SystemExit(f"Candidate native failure stage is not observable: {token}")
if "error.message?.take(96)" in candidate or 'Log.w(TAG, "Candidate test failed: $profileId ($reason)", error)' in candidate:
    raise SystemExit("Candidate diagnostics must not write arbitrary exception messages or stack traces to logs")

# Keep the entire bounded source catalog available; only actually tested profiles are eligible to commit.
if "DEFAULT_MAX_PROFILES_PER_SERVICE = 64" not in catalog:
    raise SystemExit("ByeDPI catalog still truncates the default profile set at 24")
if "defaultLimitIncludesMoreThanTheOldTwentyFourPresetCap" not in catalog_test:
    raise SystemExit("ByeDPI catalog expansion regression test missing")
for token in ["confirmationsToCommit", "cooldownUntil", "trial.protectedServices + service", "ALL_REQUIRED_SERVICES_PASSED"]:
    if token not in safe:
        raise SystemExit(f"Safe strategy promotion guard missing: {token}")
for token in ["candidateMustPassTargetAndAllHealthyGuardServicesTwice", "healthyGuardFailureRejectsCandidateWithoutChangingLiveProfile", "rejectedByeDpiCandidateIsCooledDownAndNextProfileCanBeTested"]:
    if token not in safe_test:
        raise SystemExit(f"Safe strategy regression test missing: {token}")

print("KSZ IPv4/IPv6 diagnostics, monotonic retry, circuit breaker, and ByeDPI strategy guards: OK")

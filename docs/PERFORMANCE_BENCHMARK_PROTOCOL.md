# KSZ battery and runtime performance benchmark protocol

This protocol compares a baseline APK with an optimized APK. A battery improvement is not accepted from source inspection or a single battery-percentage reading.

## Test controls

For every baseline/optimized pair, keep constant:

- The same physical Android device, OS build, SIM, Wi-Fi access point, and test location.
- Similar battery starting level and device temperature; allow the phone to cool between runs.
- Battery Saver, adaptive battery, screen brightness, refresh rate, and background app load.
- Screen off during background/idle measurements; use the same screen-on procedure for interactive diagnostics.
- The same AWG profile, MTProto settings, DPI strategy, Telegram account/session, and test destinations.
- The same test duration and network signal quality. Record whether the test is Wi-Fi or cellular.

Run each scenario at least three times per APK and compare medians. Do not mix Wi-Fi and cellular results.

## Scenarios

Run a fixed 30-minute window for each scenario unless a longer window is needed to overcome battery-statistics noise.

1. **App stopped:** force-stop KSZ; control measurement for device/network baseline.
2. **Relay stopped:** open KSZ, leave MTProto relay stopped, screen off.
3. **MTProto idle:** start the relay, leave it running with zero Telegram clients, screen off.
4. **MTProto active:** keep one Telegram client connected and exchange a controlled amount of traffic.
5. **AWG idle:** connect AmneziaWG with no deliberate user traffic.
6. **TUN/DPI active:** run a repeatable service traffic workload and record bytes/duration.
7. **Handover:** while the relay/AWG is active, switch Wi-Fi to cellular or cellular to Wi-Fi and record recovery time, failed requests, and battery stats.

Do not run several scenarios concurrently.

## Android collection commands

Replace the package placeholder with the installed application ID and the output placeholder with a host-side output directory.

~~~sh
adb shell dumpsys batterystats --reset
adb shell dumpsys battery
adb shell dumpsys connectivity
adb shell dumpsys power
~~~

At the end of each run:

~~~sh
mkdir -p OUT
adb shell dumpsys batterystats --charged > OUT/batterystats.txt
adb shell dumpsys battery > OUT/battery-end.txt
adb shell dumpsys cpuinfo > OUT/cpuinfo.txt
adb shell dumpsys netstats detail > OUT/netstats.txt
adb shell dumpsys power > OUT/power.txt
adb shell dumpsys activity services PACKAGE > OUT/services.txt
adb bugreport OUT/bugreport.zip
~~~

If Perfetto is available on the device, collect a bounded trace during the same scenario:

~~~sh
adb shell perfetto -o /data/misc/perfetto-traces/ksz-perfetto.trace -t 10m sched freq idle am wm power
adb pull /data/misc/perfetto-traces/ksz-perfetto.trace OUT/ksz-perfetto.trace
~~~

Keep raw bugreports and traces private; inspect/export only the minimum fields needed for comparison.

## Metrics to compare

- Battery charge/energy deltas from batterystats, not only the rounded percentage.
- CPU time, wakeups, wakelocks, process/service lifetime, and thread count.
- Network bytes, packet/request counts, and radio-active time where the device exposes it.
- Heap/native memory, allocation rate, and GC pauses.
- MTProto DC2/DC4 probe cadence and client-session success.
- AWG handshake/readiness, route-switch time, and DNS success.
- TUN/DPI throughput and service-level success.

For APK size, retain the universal and each ABI APK, SHA-256, compressed/uncompressed category report, and release dependency tree from the same source commit.

## Acceptance

- Compare at least three equivalent runs and report median plus spread.
- Separate idle savings from active-traffic cost; do not claim idle improvement if active operation regresses materially.
- Preserve AWG readiness, MTProto protocol success, DNS/DoH routing, TUN/DPI behavior, and Wi-Fi/mobile recovery.
- Keep unknown or unavailable platform metrics explicitly marked UNKNOWN.
- Record device model/OS build, APK hash, source commit, network type, signal conditions, test duration, and scenario.
- Do not mark the roadmap benchmark task complete until the same protocol has been run on both baseline and optimized builds.

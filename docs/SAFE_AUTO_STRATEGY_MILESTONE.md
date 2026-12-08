# Safe automatic strategy selection milestone

## Candidate test without touching the live tunnel

The Android adapter starts `KSZStrategyTestService` in the dedicated
`:ksz_strategy_test` process. That process has its own native ByeDPI globals
and starts a candidate SOCKS5 listener on loopback port 18080. The main VPN
process and its live listener remain untouched while the candidate is tested.

The candidate is tested through hostname-based SOCKS5 CONNECT, verified TLS,
and small HTTP health requests to YouTube, Discord and the Telegram Bot API.
The Telegram check is explicitly labelled API-only; it does not certify MTProto.
Automatic trials triggered by Telegram are therefore paused until an MTProto-
specific probe/transport is integrated. For YouTube or Discord trials, Telegram
is still included as a required guard endpoint. The strategy
catalog is sourced from romanvht/ByeByeDPI and filtered for known Linux-only
flags.

## Guard conditions

- A service must first become DEGRADED through the two-failure health policy.
- At most three candidates are attempted per automatic trial cycle.
- Each candidate must pass two consecutive full test rounds.
- The target service and every other service must pass; no other service is
  silently excluded from the guard set. A candidate that breaks a previously healthy service is rejected.
- Rejected candidates receive a five-minute cooldown.
- The live profile is not changed during candidate testing.

## Apply and rollback

After isolated tests pass, KSZ applies the candidate to the live ByeDPI
listener, briefly restarting the local tunnel. It then repeats all three
service probes through the live tunnel. If any check fails, the previous
command-mode setting and arguments are restored and the previous engine
configuration is restarted. The original user configuration is saved once as
an auto-mode backup.

## Important limits

The current ByeDPI transport still has one global live strategy. A candidate
triggered by Telegram health therefore changes the shared live profile only
after YouTube and Discord guard tests pass; it is not yet a truly independent
Telegram-only transport. Per-service independent live strategies still depend
on the native engine isolation / routing work.

The test and rollback flow is implemented in source and must pass CI plus
real-device testing before it should be considered production-stable. The
brief tunnel restart during a committed profile change can interrupt existing
connections. A rollback is automatic on failed live probes, but no software
can guarantee zero packet loss during a transport restart.


## Telegram-specific restriction

The current Telegram HTTP probe reaches `api.telegram.org` only. Telegram's
Android app uses MTProto to Telegram data centers, so API reachability is not
a valid substitute for checking chats, media or calls. KSZ does not
automatically change the global live strategy in response to Telegram-only
failures yet. Flowseal's tg-ws-proxy is the basis for the separate MTProto
transport investigation.

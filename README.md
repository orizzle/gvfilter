# Google Voice — contacts-only calls

Rejects incoming Google Voice calls from numbers that are not in your contacts.

**Status: working and installed.** Delivered as an Xposed module (`xposed/`). Google Voice itself is
completely unmodified — stock Play Store build, original Google signature, updates land normally.

## Why an Xposed module and not call screening

Google Voice receives VoIP calls through a **self-managed** telecom ConnectionService:

```
com.google.android.apps.voice.voip.telephony.connectionservice.selfmanaged.VoipConnectionService
```

declared with `BIND_TELECOM_CONNECTION_SERVICE`, and the app holds `MANAGE_OWN_CALLS`. Self-managed
calls are **invisible to `CallScreeningService`** — the platform only routes calls owned by the
default dialer through the screening role. A companion screening app cannot filter a single Google
Voice call. Hooking the connection service is the only route.

Note this also rules out the Google Phone app's "Block unknown numbers", which only blocks withheld
caller ID, not numbers absent from contacts.

## How it works

The module hooks two things inside Google Voice's process:

**1. The filter.** `onCreateIncomingConnection(PhoneAccountHandle, ConnectionRequest)` — an
`android.telecom.ConnectionService` override. Looks the caller up in `ContactsContract.PhoneLookup`;
on a miss it short-circuits the method with
`Connection.createFailedConnection(DisconnectCause.REJECTED)`.

**2. The pre-call icon.** Voice posts a placeholder foreground-service notification ("Voice is
preparing for an internet call", channel `ONGOING_CALL_V2`) about **1.8 seconds before** telecom asks
whether to accept, which is what puts a call icon in the status bar. It carries no caller
information, so there is nothing to filter on — but it is identical for every call, so the module
rebuilds it with `setForegroundServiceBehavior(FOREGROUND_SERVICE_DEFERRED)`. Android withholds it
for up to 10s; a rejected call resolves in under two, so no icon ever appears. Allowed calls get
their real `INCOMING_CALL` notification moments later and ring normally.

Verified end to end:

```
19:33:34.878  deferred placeholder call notification (ONGOING_CALL_V2)
19:33:36.711  incoming call known=false      <- blocked, no icon shown
19:34:35.621  deferred placeholder call notification (ONGOING_CALL_V2)
19:34:37.462  incoming call known=true       <- allowed, rang normally
```

## Resilience

`onCreateIncomingConnection` is a **framework override**. The platform invokes it virtually through
`ConnectionService`, so R8 cannot rename it or change its signature however obfuscated the rest of
the app is. The filter therefore survives Google Voice updates.

Two things are app-specific and could change:

| Thing | If it changes | Mitigation |
|---|---|---|
| `VoipConnectionService` class name | Xposed looks classes up by name | The module also hooks `ConnectionService`'s **constructor** and hooks whatever concrete subclass appears at runtime — a rename degrades to a log line, not silent failure |
| `ONGOING_CALL_V2` channel id | Icon deferral stops applying | Cosmetic only; filtering is unaffected. Set `DEBUG_NOTIFICATIONS = true` to see the new channel |

## Settings

App **GV Call Filter**, plus a Quick Settings tile ("Contacts only" / "All calls"). Changes apply on
the next call — no restart.

- **Block non-contacts** — master switch
- **Block withheld numbers** — also reject callers with no caller ID
- **Hide the pre-call icon** — the deferral above
- **Allow numbers in call history** — off by default; best-effort, depends on Voice writing to the
  system call log

The app shows **"Module active"** in green only if Xposed actually loaded the module — it forces
`isModuleActive()` to return true via a self-hook. Red means installed but not active.

## Building

No Gradle, no Android Studio, no GitHub token. `./xposed/build.sh` runs
aapt2 → javac → d8 → zipalign → apksigner.

Requires, all fetched into `tools/`: `build-tools r34` (aapt2/d8/zipalign/apksigner),
`android-35.jar` (needs API 31+ for `FOREGROUND_SERVICE_DEFERRED`), and
`xposed-api-82.jar` from api.xposed.info.

## Tested on

| | |
|---|---|
| Device | Pixel 7 (panther), Android 16, `CP1A.260405.005` |
| Root | Magisk 30.7, patched `init_boot` (**not** `boot` — devices launched on Android 13+ carry the ramdisk in `init_boot`; flashing a patched ramdisk to `boot` bootloops them) |
| Xposed | **Vector** v2.2 canary-3090 (`zygisk_vector`) |
| Google Voice | 2026.08.02.957849178, **unmodified** |

Nothing here is Pixel-specific beyond the rooting step — any rooted device with a working Xposed
framework and this Google Voice build should behave the same.

Vector is the maintained successor to LSPosed (same project, renamed by the fork maintainer). Official
LSPosed stopped at v1.9.2 in Oct 2023 and does not work on Android 16 — the pre-existing 2024 build
on the test device reported "LSPosed is not Installed". Vector targets "Android 8.1 ~ 17".

**Vector reuses LSPosed's data path.** `/data/adb/lspd/config/modules_config.db` is the live module
enablement database — `vectord` holds it open. Do not delete `/data/adb/lspd`.

## Gotchas

- **Never leave Google Voice force-stopped.** Android delivers no FCM to a stopped app until it is
  manually opened, so calls silently never arrive. This looks exactly like a broken filter. After
  reinstalling the module, always relaunch Voice.
- The filter **fails open** — any exception allows the call. A denied Contacts permission throws
  `SecurityException`, is caught, and the filter silently does nothing. Keep Contacts granted.
- Root and an unlocked bootloader break Play Integrity; Wallet and banking apps may object.

## Unverified

- Where rejected callers land. `DisconnectCause.REJECTED` should hand off to Voice's server-side
  unanswered handling (voicemail for most accounts), but this has not been tested. Switch to
  `DisconnectCause.BUSY` for a busy signal instead.
- Whether rejected calls appear in Voice's call history.

## Also in this repo

`patch/`, `extension/` and `tools/verify-hook.sh` are an earlier **ReVanced patch** implementation of
the same filter. It works — the bytecode injection was verified byte-for-byte in the patched APK —
but it requires resigning Google Voice, which breaks Play-services auth
(`SecurityException: Caller isn't signed with recognized keys!`). Mount-installing it via root
preserves the signature and does work, but does not survive reboots or app updates. Kept for
reference; the Xposed module supersedes it.

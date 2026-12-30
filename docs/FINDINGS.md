# Cosys: findings and plan

Starting point for building Cosys (named Syncer until 2026-12-16). It records what was decided and what was verified on real hardware (2026-12-16), so we don't research the same things again.

## Goal

A Mac ↔ Android sync app that works whether or not the two are on the same network. It talks over **Bluetooth (BLE)** and **IP** (local network, or a remote path when they're apart).

**Main feature:** from the Mac, with one click, turn on the phone's hotspot and join it.

## Devices and toolchain

| | |
|---|---|
| Phone | Samsung Galaxy A56 (SM-A566B), Android 17 (API 37), One UI 9, **not rooted** |
| Mac | macOS 27, Apple Silicon, Xcode/Swift installed |
| Android build | Gradle wrapper 9.9.3, AGP 9.5.3 (built-in Kotlin) |
| JDK | `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home` (no system Java) |
| adb | `~/Library/Android/sdk/platform-tools/adb` (phone connects over USB) |
| Also available | Rust/cargo, Go, Node, Flutter |

Build and install the Android app:

```sh
cd android
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:installDebug
```

## Proposed architecture (not built yet)

```
┌─────────────────────────────────────────────┐
│  Features (hotspot, clipboard, files, …)    │
├─────────────────────────────────────────────┤
│  Sync engine (change log, versions, conflicts)│
├─────────────────────────────────────────────┤
│  Secure session (Noise/TLS, pinned keys)    │  ← same on every transport
├─────────────────────────────────────────────┤
│  Framing (length-prefixed messages)         │
├──────────┬──────────────┬───────────────────┤
│ BLE      │ LAN TCP/QUIC │ Remote (relay or  │
│ (L2CAP)  │ (Bonjour/NSD)│ Tailscale)        │
└──────────┴──────────────┴───────────────────┘
```

- **The sync layer never knows which transport it's on.** A connection manager picks the best available one and switches between them.
- **BLE:** advertise and discover with a custom service UUID, and use L2CAP connection-oriented channels for a byte stream (roughly 100–300 KB/s). Good for commands, clipboard and small data. BLE is also how the Mac reaches the phone when there's no shared network, which is exactly the hotspot case.
- **LAN:** discover with Bonjour on the Mac and NSD on Android, then connect over TCP or QUIC. Use this for large transfers.
- **Remote:** still to decide. Either Tailscale (no code needed) or a small self-hosted relay that only forwards encrypted bytes.
- **Pairing:** a QR code on the Mac, scanned by the phone, exchanges long-term public keys. Every transport authenticates against those keys.
- **Stack (proposed):** a Swift menu-bar app on the Mac (CoreBluetooth, Network.framework, CoreWLAN) and a Kotlin app on Android with a foreground service. A shared Rust core through `uniffi` is optional, for the protocol, crypto and sync engine.

## Hotspot: what works ✅

**Mechanism: a notification-triggered Samsung routine.** Verified on the phone.

1. The phone app posts a notification whose title and text contain the keyword **`CosysHotspotOn`** (see `android/app/src/main/kotlin/app/cosys/feature/HotspotTrigger.kt`).
2. A Samsung **Modes and Routines** routine fires on it:
   - **If:** Notification received → app *Cosys* → keyword `CosysHotspotOn`
   - **Then:** Mobile Hotspot → On
   - The routine on the phone is named **"Turn Hotspot on"**.
3. The routine is Samsung's own system app, so it's allowed to turn tethering on. The app itself needs no privileged permission, no Shizuku, no root and **no Developer options**.
4. The notification uses its own silent channel, a new id each time, and `setTimeoutAfter(5 s)`, so it disappears by itself.

Verified:
- The routine turns the hotspot on when the app posts the notification. The user confirmed this works.
- The notification posts fine with the app in the background, triggered over adb through `TriggerReceiver`.
- The app can watch the hotspot state through the `android.net.wifi.WIFI_AP_STATE_CHANGED` broadcast (extra `wifi_state`: 10 turning off, 11 off, 12 turning on, 13 on, 14 failed).

Not yet measured or recorded:
- The time from trigger to hotspot on. The test app logs it, but the number wasn't recorded here.
- Whether it's reliable with the screen locked over long idle periods, given Samsung's battery management.

### Intended one-click flow

1. On the Mac, click "Connect via phone".
2. The Mac sends an authenticated "hotspot on" command over BLE to the phone's foreground service.
3. The phone posts the `CosysHotspotOn` notification, the routine turns the hotspot on, and the phone reports the state back over BLE.
4. The phone sends the hotspot's name and password over the encrypted BLE link. The app can't read the hotspot settings without privileges, so the user enters the password once during setup.
5. The Mac joins with CoreWLAN (`CWInterface.associate(to:password:)`). This needs Location permission to scan, and a non-sandboxed app is simplest.

## Approaches ruled out ❌

| Approach | Why it was ruled out |
|---|---|
| A normal app calling the tethering API | `TetheringManager.startTethering` is a system API (`TETHER_PRIVILEGED`), blocked for third-party apps since Android 8 |
| Running a Samsung routine directly from our app | `com.samsung.android.app.routines.permission.READ_ROUTINE_INFO` is **`signature|privileged`** on One UI 9. Checked with `dumpsys package`. Even `adb shell` (uid 2000) gets a `SecurityException` on `content://com.samsung.android.app.routines.externalprovider` |
| Root | The phone isn't rooted |
| Shizuku | Works (Untether and Tetherbug use it), but Developer options and USB debugging must stay on, and it stops on reboot. **Kept as an optional fast path only**, not required |

## Fallbacks still possible

- **Shizuku:** if the user ever has it running, the app could call `startTethering` directly and read the hotspot settings.
- **Bluetooth-connected trigger:** a routine that fires when the Mac connects over classic Bluetooth. It fires on connect, not while connected.
- **Accessibility automation:** the app taps the Hotspot tile in Quick Settings. Fragile, and sideloaded apps need "Allow restricted settings" first.
- **Notification asking the user to tap:** always works, but needs a manual step.

## Useful prior work

- **Untether** (https://github.com/ImOstrovskiy/untether, BSD-3-Clause): Mac menu bar app plus Android app; BLE GATT with an HMAC-signed command protocol (read a nonce, write `op || nonce || arg || HMAC`); waits up to 15 s for the hotspot to report on, then joins. A good model for the BLE command design.
- **Tetherbug** (https://github.com/xav-ie/Tetherbug): asks for the hotspot automatically after the Mac's Wi-Fi has been disconnected for 5 s. With privileges it can add Apple's Personal Hotspot beacon element (`DD0A0017F206010103010000`) so macOS treats the network as an iPhone-style hotspot and handles it as metered. That trick needs shell privileges, so it's out of reach without Shizuku.

## Rename (2026-12-16)

The app is now **Cosys**, package `app.cosys` (was `app.syncer`). The routine on the phone was verified with the old app and keyword, so on the phone:
- uninstall the old `app.syncer` test app;
- edit the routine "Turn Hotspot on": app **Cosys**, keyword **`CosysHotspotOn`**;
- add a second routine: app Cosys, keyword **`CosysHotspotOff`** → Mobile Hotspot Off. The keywords are chosen so neither contains the other.

## Current code (v0.1, 2026-12-16)

Implemented and tested end to end against the Android emulator (Pixel 9, API 36) over TCP with `adb forward`:
pairing with matching 6-digit codes, encrypted session, phone status, clipboard both ways, notification mirroring
(including one-time-code detection), find my phone, and the hotspot request up to the point where the routine would switch it.

- **Android** (`android/`, Compose + Material 3 Expressive): `CosysService` (connectedDevice foreground service: TCP 47800 + NSD, BLE L2CAP + GATT,
  sessions), `NotificationMirror` (listener with quiet rules), `ClipSendActivity` (Quick Settings tile, share sheet, "Send to Mac" in text selection),
  `ClipTile`, `FindPhone`, `HotspotTrigger`, screens for home, notifications, hotspot setup and paired Macs.
- **Mac** (`mac/`, SwiftUI, macOS 26+): menu bar panel with Liquid Glass controls, settings window, WidgetKit widget (small and medium),
  `cosys://` URL commands. Bonjour, then BLE; upgrades from BLE to Wi-Fi when both work. Joins the hotspot with CoreWLAN, falling back to `networksetup`.
- **Tinycast** (`tinycast/`): Phone Status, Connect via Phone Hotspot, Turn Off Phone Hotspot, Send Clipboard to Phone, Ring Phone.

Not yet verified (needs the real phone):
- BLE transport (the emulator can't act as a BLE peripheral for the Mac).
- The full one-click flow: routine switching the hotspot, then CoreWLAN joining it (and whether Location permission is needed in practice).
- Reply and mark-as-read actions on real messaging apps' notifications.
- ~~Initial hotspot state~~ (fixed 2026-12-16): `WIFI_AP_STATE_CHANGED` is **not sticky on One UI 9** either (checked with `dumpsys activity broadcasts`), so a service started while the hotspot was on never learned it. `StatusMonitor` now takes the starting state from the sticky `TETHER_STATE_CHANGED` (extra `tetherArray` lists `swlan0` while the hotspot is on).
- After the phone app restarts, it advertises over BLE from a new address. The Mac's `withTimeout` used to wait for a CoreBluetooth connect to the old address, which never fails, so the Mac stayed "searching" forever. Fixed: `withTimeout` now gives up without waiting for the work to finish.
- Turning the phone's Bluetooth off kills the L2CAP server socket. `CosysService` now rebuilds `BleServer` on `BluetoothAdapter.STATE_ON`. Tested by turning Bluetooth off and on over adb: the Mac reconnected in about 10 s.
- Network generation without permissions: `TelephonyCallback.DisplayInfoListener` works with no READ_PHONE_STATE on One UI 9 (gives LTE/5G as the status bar shows it). Listing both SIMs and their user-given names (`SubscriptionInfo.displayName`, e.g. "Bank") needs READ_PHONE_STATE, asked for only on dual-SIM phones. Status-bar icons for the Mac come from the notification listener (importance ≥ default, ranking order, one per app).
- Edge cases handled (2026-12-16): the Mac checks the link as soon as it wakes or its network changes, and probes it while the hotspot starts (the phone's Wi-Fi goes off then), so it switches to Bluetooth in seconds; the hotspot credentials are fetched on every Connect; the phone sends an explicit `refused` (tested by emptying its paired list: the Mac says to pair again); forgetting a Mac on the phone ends its session; the "failed" hotspot state ends the wait; the Mac turns its Wi-Fi on before joining; clipboard over 1 MB is refused on both sides; Nearby devices is asked for before the first pairing; a 3 s cooldown between hotspot triggers.
- Whether the widget loads with a self-signed (team-less) signature.
- **Local network protection (Android 17, verified 2026-12-17):** with targetSdk 37, an app without the runtime permission
  `ACCESS_LOCAL_NETWORK` (Nearby devices group) has its LAN traffic dropped in BPF (`sLocalNetAccessMap` lists each local subnet,
  including the hotspot's own `swlan0` subnet; allowed uids are in `sLocalNetUidHostAllowlistMap`). Symptom: the Mac's TCP connect
  to 47800 completes, but no data arrives, so the link always fell back to Bluetooth, and NSD isn't seen. `adb shell` is exempt, so
  test listeners started from the shell work. Cosys now asks for it with the Bluetooth permissions. Bonjour still finds nothing on the
  hotspot; the Mac reaches the phone through the router address.

## File transfer (2026-12-17)

Built and tested on the A56 (protocol in `docs/PROTOCOL.md`, "Files"; code in `feature/Transfers.kt` and `Features/Transfers.swift`).
Rule: same network → send directly; Bluetooth and under 30 KB → send over Bluetooth; bigger over Bluetooth → ask: use the
hotspot, or wait until both are on the same network.

- **Bluetooth L2CAP measured about 22 KB/s** (1 MB in 41-47 s, both directions), not the 100-300 KB/s assumed above. A bigger
  window (96 to 512 KB) or bigger chunks (16 to 64 KB) made no difference, so it's the link. The Bluetooth limit is 30 KB
  (about 1.5 s; was 1 MB while testing).
- Over TCP (adb-forwarded USB, which the Mac treats as Wi-Fi): 2 MB at about 58 MB/s, 400 MB in 11.5 s.
- Verified: SHA-256 matches both ways; a 2 MB transfer waited over Bluetooth and started within about 2 s of a Wi-Fi path
  appearing; a 400 MB transfer cut at 12 MB paused (did not continue over Bluetooth) and resumed to a matching file.
- A share whose size the sending app doesn't report is treated as big (asks first).
- Not yet tested: the phone's "Too big for Bluetooth" dialog from a real share (a shell-started share can't read MediaStore
  files), and "Use hotspot" end to end (it needs the real hotspot, which cuts this Mac's connection when it's on it).
- Once after `installDebug`, CosysService didn't restart (only the notification listener ran); opening the app fixed it. Another
  install restarted it normally. Cause unknown.
- Debug hook: `cosys://debug/send-file?path=…&choice=wait|hotspot` answers the Bluetooth question without the alert.

**Ruled out: LocalOnlyHotspot.** The phone can create its own hotspot without privileges (`startLocalOnlyHotspot`, needs
`NEARBY_WIFI_DEVICES`; starts in 160-450 ms; random `AndroidShare_NNNN` name and password the app can read; the phone stays
on its own Wi-Fi meanwhile). The Mac joined it in 10.5 s, but a TCP connection to the phone on it timed out (not
investigated). Dropped in favor of the real hotspot or a shared network.

## Next steps

1. Install on the phone, set up both routines, and run the real hotspot flow (by hand: it cuts the Mac's internet if it goes wrong).
2. Test BLE: Mac away from the phone's Wi-Fi, hotspot off, connect over Bluetooth.
3. Remote path (Tailscale or relay) and file sending over LAN.

## Testing gotcha

The Mac often gets its internet **through this same hotspot**. Any test that turns the hotspot off cuts the Mac's internet, including a Claude session. So run such tests on the phone by hand, or as a self-contained local script that logs to a file and is read afterwards.

## Media, calls, battery, proximity (2026-12-17)

- Mac now playing: `MRMediaRemoteGetNowPlayingInfo` returns an empty dictionary to an unentitled app on macOS 27.2.1. The same code in a dylib loaded by `/usr/bin/perl` (DynaLoader) gets full info, so Cosys bundles `libCosysNowPlaying.dylib` and runs it through perl. `MRMediaRemoteSendCommand` works straight from the app. Posting media key events (NX_KEYTYPE_PLAY) did nothing without Accessibility, so it isn't used.
- Verified: Mac → phone: a test player on the Mac showed on the phone as Cosys's media session ("CosysTest", playing) and was removed when it quit. Not verified: phone media on the Mac (nothing was playing on the phone), the phone's buttons controlling the Mac (`cmd media_session dispatch` goes to the phone's media button session, not ours, and the locked shade hides the player), calls (needs a real call).
- Interface byte counters (`NET_RT_IFLIST2`, `if_data64`) come back cut to 32 bits for an app (netstat sees 59 GB, the app 59 GB mod 2^32), so hotspot data used adds up wrapping deltas every 5 s.
- Bluetooth RSSI from `readRSSI` on the connected phone works (-54 dBm with the phone next to the Mac). Away thresholds (-65/-78/-92) are guesses to tune.
- Samsung battery protection holds the A56 at 90% and reports `BATTERY_STATUS_NOT_CHARGING` while plugged in, so "full" counts that too.
- `SACLockScreenImmediate` in login.framework locks the Mac on 27.2.1. From 2026-12-17 to 12-19 it ran 10 times at -65 dBm / 10 s, each undone within 18 s, so mostly false alarms. Since then the lock also needs the Mac idle for the delay, re-arms only 6 dB above the threshold, and logs each lock (subsystem `app.cosys.mac`, category `lock`).

## Calls from the Mac (2026-12-17)

- Emulator (Pixel 9, API 36): `TelecomManager.placeCall` from a background receiver places the call (ACTIVE in telecom); `endCall()` and `acceptRingingCall()` (deprecated but working, need ANSWER_PHONE_CALLS) end and answer. No default-dialer role needed.
- The Pixel dialer's notification is CallStyle: ringing has actions Decline, Answer and the caller's `tel:` URI; outgoing shows as ongoing and gets `EXTRA_SHOW_CHRONOMETER` with `when` once it connects.
- Real phone: recents (with SIM slot from PHONE_ACCOUNT_ID = subscription id) and contacts load on the Mac over Bluetooth. Placing a real call wasn't tested (it would call someone).
- Not possible without being the default dialer: in-call keypad tones (DTMF), mute and hold. The phone's own screen still does those.
- Real phone (Samsung In-call UI 18.1): the call notification is a custom view on channel `Ongoing_call`, category `call`, for ringing too, with EXTRA_CALL_TYPE = ONGOING (2) and a single "Hang up" action while ringing: the notification can't tell ringing from active. CallWatch therefore also checks each SIM's call state (READ_PHONE_STATE) to tell ringing from active, and the Mac adds its own Answer/Decline buttons (Telecom `call_answer`/`call_end`) when the phone's buttons aren't recognizable.
- IOBluetooth on the Mac lists paired devices and `isConnected()` from the app (it has the Bluetooth usage string; a bare CLI binary without one is killed by TCC). The shared-headset match hasn't been seen with a real headset yet: none was connected to both during testing.
- Real phone (2026-12-17): declining a ringing call from the Mac by running Samsung's only notification action ("Hang up") didn't reject it (the call kept ringing). The Mac now always sends `call_end` (`TelecomManager.endCall()`, which rejects a ringing call; verified on the phone); the notification action is only a fallback when call permissions aren't granted.
- SIM switching (eSIM profiles, physical SIMs): the Mac remembers the "Call from" SIM by subscription id, not slot, so a different SIM landing in that slot isn't used by mistake; while the chosen SIM is out, the phone's default is used. The phone re-lists SIMs on `OnSubscriptionsChangedListener` (added, removed, renamed, or moved to another slot).
- Debug builds have `CallsDebugReceiver` (only the adb shell may send to it): `adb shell am broadcast -n app.cosys/.debug.CallsDebugReceiver --es json "'{\"t\":\"dial\",\"number\":\"5551234\"}'"` (adb joins arguments into one remote command, so the JSON needs its own quotes).

## Messages on the Mac (2026-12-17)

- Real phone: unread counts show in the conversation list; a thread of over 2,000 messages loads its newest 200. Samsung's SMS provider ignored `QUERY_ARG_LIMIT` (it returned all of them, which took long enough over Bluetooth to look broken), so reading stops at 200 in code. Same cap added to the call log.
- Emulator: `SmsManager.sendMultipartTextMessage` from a non-default app sent a text (result OK) and it appeared in the store as a new conversation; `adb emu sms send <n> <text>` delivers incoming texts.
- Sending a real text from the phone wasn't tested (it would text someone).

## Native Mac behavior (2026-12-22, macOS 27)

- A MenuBarExtra panel can't be opened from code: its `NSStatusBarButton` has no action, and `performClick`, an accessibility press and in-app mouse events all did nothing. `AppPresence.openMenuPanel` shows the same view in a panel of our own instead.
- SwiftUI opens the Phone window for every `cosys://` link unless the scene has `.handlesExternalEvents(matching: [])`.
- `fixedSize` text in the split view's sidebar made the whole split view taller than its window (it's measured very narrow), pushing the sidebar off the top. Use `lineLimit`.
- A `LazyVStack` in a ScrollView with `.defaultScrollAnchor(.bottom)` stays blank if it starts empty and 200 messages arrive at once. `ConversationView` makes the ScrollView only once there are messages.
- The call banner is our own window, so a Focus doesn't hide it. Reading the Focus state needs Apple's communication notifications entitlement, which this self-signed app can't have.
- Bluetooth headsets are noticed through IOBluetooth connect/disconnect notifications (`HeadsetWatcher`) instead of a 3 s poll. Not yet seen with a real headset.

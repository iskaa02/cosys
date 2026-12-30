# Cosys

Mac ↔ Android companion (formerly "Syncer"): one-click phone hotspot from the Mac, notification mirroring, clipboard sending, phone status, find my phone.

**Read `docs/FINDINGS.md` first** (what was verified on the phone and what was ruled out), then `docs/PROTOCOL.md` (the wire protocol both apps implement).

- `android/`: Kotlin + Compose (Material 3 Expressive) app, package `app.cosys`. Build and install:
  `cd android && JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:installDebug`
  Release APK (minified, signed): `scripts/release-apk.sh` → `build/Cosys-<version>.apk`; add `--install` to install it with adb.
  It uses the `COSYS_STORE_FILE`/`COSYS_STORE_PASSWORD`/`COSYS_KEY_ALIAS`/`COSYS_KEY_PASSWORD` key from `~/.gradle/gradle.properties`, or the debug key if those aren't set.
- `mac/`: SwiftUI menu bar app + WidgetKit widget, generated with xcodegen:
  `cd mac && xcodegen generate && xcodebuild -project Cosys.xcodeproj -scheme Cosys -derivedDataPath build/DD build`
  Signed with the local self-signed identity "Local Code Signing" so permissions survive rebuilds.
  After rebuilding, run `pkill -x CosysWidget` (and restart the app): macOS keeps the old widget extension process running, so placed widgets keep the old look until it's restarted.
  Install a Release build in `/Applications` and restart Cosys: `scripts/install-mac.sh` (add `--no-open` to leave it closed). The debug build has the same bundle id, so quit the installed one before running it, and run the script again afterwards: building registers the build folder's copy for `cosys://` links and the widget.
- `tinycast/`: Raycast-API extension for Tinycast. `cd tinycast && npm install && npx ray build -e dist` installs it into `~/.config/raycast/extensions/cosys`.
- `design/icon/`: icon sources (SVG, Icon Composer `.icon`, Android vectors). See its README.
- adb: `~/Library/Android/sdk/platform-tools/adb` (Galaxy A56, One UI 9, not rooted).
- Hotspot is turned on by posting a notification with the keyword `CosysHotspotOn` (`CosysHotspotOff` to turn off), which Samsung routines react to. Don't switch to privileged APIs, root or required Shizuku.
- Clipboard is **never** synced automatically, in either direction. It's only sent when the user asks.
- The Mac often gets its internet through the phone's hotspot: tests that turn it off will cut this session's connection.

## Testing with the emulator

1. Start the `Pixel9_API36_1` AVD, install the app, then `adb forward tcp:47800 tcp:47800`.
2. Debug builds of the Mac app accept test URLs: `open "cosys://debug/pair?host=127.0.0.1:47800"`, with Pair a Mac open on the phone, then tap Pair there and `open cosys://debug/confirm`.
   `cosys://debug/window` shows the menu panel in a normal window (for `screencapture -l`), `cosys://debug/widget` renders the widgets to `$TMPDIR/cosys-widget-*.png`.
3. Normal commands: `cosys://send-clipboard[?quiet=1]` (quiet: only problems are shown), `cosys://send-file?path=…`, `cosys://hotspot`, `cosys://hotspot-off`, `cosys://ring`, `cosys://pair`, `cosys://phone[?tab=recents|messages|contacts|keypad]`, `cosys://messages[?to=…]`, `cosys://call?number=…` (fills in the keypad, never dials), and for the widget's buttons `cosys://call-end`, `cosys://call-answer`, `cosys://media?action=toggle|next|previous`.
   `cosys://debug/widget` also renders each state of the widget's bottom slot (`cosys-widget-medium-call-dark.png`, `-media`, `-missed`, `-transfer`, `-low`, `-offline`…).
   Calls: `cosys://debug/headset?shared=1` pretends a headset is shared, `cosys://debug/fake-call?state=ringing|active|ended` shows the in-call UI. Placing real calls calls real people: test dialing on the emulator (`adb emu gsm call <n>` for incoming).
   `cosys://debug/open-note?pkg=…&title=…` does what clicking that notification does, `cosys://debug/say?text=…` shows a confirmation, `cosys://debug/settings?tab=…` opens Settings.
   `cosys://debug/mac-alert?kind=…` sends the phone a Mac alert (see `MacAlerts.test`).
   `cosys://debug/chat` shows a conversation's notification growing with each message.
   `cosys://debug/send-file?path=…&choice=wait|hotspot` skips the "Too big for Bluetooth" alert.
4. Mirror test notifications: allow `com.android.shell` in the phone's allowlist, then `adb shell cmd notification post -S bigtext -t Bank otp1 "Your code is 482913"`.
5. Look at the phone app's screens without a Mac (debug build): `adb shell am broadcast -n app.cosys/.debug.DemoReceiver --es show mac|searching|unpaired|novorssaint|pair` (`--ez low true`: everything running out).
   It adds and removes paired Macs, so only on an emulator.
The emulator has no BLE peer and no Samsung routines: Bluetooth and the real hotspot switch need the phone.

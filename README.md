# Cosys

Your Android phone and your Mac, as one system.

- **One-click hotspot:** the Mac turns on the phone's hotspot (through a Samsung routine) and joins it.
- **Notifications** from the apps you choose, kept quiet: no silent, ongoing or repeated ones, and nothing while you're using the phone. Reply, dismiss on both, and copy one-time codes.
- **Clipboard, only when you ask:** menu bar, Tinycast, Quick Settings tile, share sheet, or "Send to Mac" on selected text.
- **Phone status** in the menu bar, a desktop widget and Tinycast. **Find my phone** rings it at full volume.

All traffic is end-to-end encrypted with keys exchanged at pairing (X25519, AES-GCM; see `docs/PROTOCOL.md`).
It works over Wi-Fi (Bonjour) and Bluetooth LE, so it still works when the Mac has no network, which is the hotspot case.

| Folder | What |
|---|---|
| `android/` | Kotlin + Jetpack Compose, Material 3 Expressive |
| `mac/` | SwiftUI menu bar app + WidgetKit widget (macOS 26+) |
| `tinycast/` | Tinycast / Raycast extension |
| `design/icon/` | App icon (Liquid Glass) and its sources |
| `docs/` | Findings, wire protocol |

See `CLAUDE.md` for build and test commands.

## License

MIT, see `LICENSE`. The Android app includes Google Sans Flex under the SIL Open Font License (`android/app/src/main/assets/licenses/`).

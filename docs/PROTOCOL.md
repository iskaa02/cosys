# Cosys wire protocol (v1)

The phone is always the **responder** (it listens); the Mac is always the **initiator** (it connects).
The same protocol runs over every transport.

## Transports

| Transport | Phone side | Mac side |
|---|---|---|
| LAN TCP | listens on port **47800**, advertised over NSD as `_cosys._tcp` with TXT `fp` | Bonjour browse, then connect |
| BLE L2CAP | insecure L2CAP CoC; PSM published in GATT service `C05E0001-7A1B-4C6E-9D2A-5E0C05C0FFEE`, characteristic `ABDD3056-28FA-441D-A470-55A75A52553A` (Apple's L2CAP PSM UUID; value = PSM as uint16 LE) | CoreBluetooth scan, connect, read PSM, `openL2CAPChannel` |
| Emulator / USB | same TCP server | `adb forward tcp:47800 tcp:47800` and connect to `127.0.0.1:47800` |

`fp` = hex of the first 8 bytes of SHA-256(phone static public key). It lets the Mac pick its paired phone.

## Framing

Every frame is a 4-byte big-endian length followed by that many bytes (max 16 MiB).

## Handshake

Each device has a long-term X25519 key pair (`s`). Each connection uses a fresh ephemeral pair (`e`).

This is the `conn` handshake, for devices that are already paired. Pairing adds a commitment, below.

1. Mac → phone, plaintext JSON: `{"t":"hello","v":1,"mode":"conn","name":"…","device":"mac","s":b64,"e":b64}`
2. Phone → Mac, plaintext JSON: same shape with `"device":"android"`.
   In `conn` mode the phone closes the connection unless the Mac's `s` is paired; the Mac does the same for the phone's `s`.
   When the phone refuses, it first sends the plaintext frame `{"t":"refused","v":1,"mode":"conn"|"pair"}` instead of its hello,
   so the Mac can tell "this phone forgot me" (it asks the user to pair again) from a dropped link.
3. Both compute (I = Mac, R = phone):
   - `th = SHA256(helloI_bytes || helloR_bytes)` (the exact frame payloads)
   - `ikm = DH(eI,eR) || DH(sI,eR) || DH(eI,sR)`
   - `okm = HKDF-SHA256(salt=th, ikm, info="cosys/v1/keys", 64)`; `kI2R = okm[0:32]`, `kR2I = okm[32:64]`
   - `sas = HKDF-SHA256(salt=th, ikm, info="cosys/v1/sas", 4)` as uint32 BE mod 1,000,000, shown as 6 digits
4. All later frames are AES-256-GCM: nonce = 4 zero bytes || 8-byte BE counter (per direction, from 0), no AAD, payload = ciphertext || tag.

`DH(sI,eR)` can only be computed with the Mac's static key, and `DH(eI,sR)` only with the phone's, so a peer that
doesn't hold the paired key derives different keys and the first encrypted frame fails. `DH(eI,eR)` gives forward secrecy.
Both sides refuse an all-zero DH result (a small-order public key).

### Pairing

The Mac's hello has `"v":2,"mode":"pair"` and, instead of `e`, `c = b64(SHA256("cosys/v2/commit" || e))`. The phone answers with
its hello (`v` 2, with `e`), and only then does the Mac send the plaintext frame `{"t":"reveal","e":b64}`, which the phone checks
against `c` before showing a code. `th` is still over the two hellos. Without the commitment (v1, no longer accepted) someone in
the middle could try about a million variations of their own hello until both screens showed the same 6 digits.

The phone accepts `pair` only while its Pair a Mac screen is in front, one Mac at a time, and stops after 5 failed tries, because
each try still has a one in a million chance. Otherwise it answers `refused`. A handshake must finish within 20 s.

In `pair` mode neither side knows the other yet. Both show the 6-digit `sas`; a man in the middle would cause different
codes. When the user confirms on a device it sends `{"t":"pair_ok"}`; once a device has both sent and received
`pair_ok`, it stores the peer's `s` and name, and the session continues like a `conn` session. `{"t":"pair_no"}` aborts.

## Messages (encrypted JSON, field `t` is the type)

| t | Direction | Fields |
|---|---|---|
| `ping` / `pong` | both | keepalive every 20 s; drop the link after 60 s of silence |
| `status` | P→M | `name, model, battery (0-100), charging (plugged in), full (plugged in and done charging, incl. battery protection's cap), net ("wifi"/"cellular"/"none"), signal (0-4, -1 unknown), carrier, hotspot ("off"/"enabling"/"on"/"disabling"/"failed"/"unknown"), hotspotSsid, hasHotspotCreds, sims:[{sub, slot, name, carrier, type, signal, data}]` (`sub` is the subscription id, which stays with a SIM or eSIM profile whatever slot it's in) |
| `hotspot` | M→P | `on` (bool) |
| `get_hotspot_creds` | M→P | |
| `hotspot_creds` | P→M | `ssid, pass` |
| `clip` | both | `text`. Only ever sent because the user asked (no automatic clipboard sync). |
| `notif` | P→M | `key, pkg, app, title, text, when, actions:[{i,title,reply}], messages?, icon?` (`icon` b64 PNG, first time per app per session). `messages`: a chat's last unread messages (2 or 3 strings, oldest first, `text` the last), which the Mac shows in one notification; `"sender: "` before each in a group |
| `notif_rm` | both | `key` |
| `notif_act` | M→P | `key, i, reply?` |
| `ring` | M→P | `on` (bool) |
| `toast` | P→M | `text` (a short result message to show) |
| `join_hotspot` | P→M | ask the Mac to turn the phone's hotspot on and join it (so a waiting file transfer can go over Wi-Fi) |
| `file_offer` | both | `id` (32 hex), `files:[{name, size, sha256}]`. Also re-sent with the same `id` to resume after the session changed |
| `file_accept` | both | `id, have:[bytes already received per file]` (zeros for a new transfer) |
| `file_ack` | both | `id, got` (total bytes received across all files) |
| `file_ok` | both | `id`: all files received, verified and saved |
| `file_fail` | both | `id, why` |
| `file_cancel` | both | `id` (either side) |
| `media` | P→M | what the phone plays: `active` (false: nothing), `pkg, app, title, artist, album, playing, dur, pos, at, speed, canSeek, art?` (b64 JPEG, only when the track changes; `""` = none). Sent on change and at session start |
| `media_cmd` | M→P | `action`: play/pause/toggle/next/prev/seek, `pos` (ms) for seek |
| `mac_media` | M→P | what the Mac plays, same fields as `media` (no pkg/app). The phone shows it as its own media session |
| `mac_media_cmd` | P→M | same as `media_cmd`, for the Mac |
| `mac_watch` | P→M | `on`: the phone shows the Mac card. Repeated every 30 s while it does; the Mac stops by itself after 75 s without one |
| `mac_stats` | M→P | `ok` (false: Vorssaint's bridge isn't there, no other fields), `cpu, gpu` (0-1), `cpuTemp` (°C), `memUsed, memTotal, memPressure` (normal/warning/critical), `diskFree, diskTotal, netDown, netUp` (bytes, bytes/s), `battery` (%), `charging, plugged`. Anything unknown is left out. About every 2 s while watched |
| `mac_awake` | M→P | `on, available` (Keep Awake is on in Vorssaint's features), `until?` (ms since 1970; missing: until turned off), `others:[names]` of other apps keeping the Mac awake. On change while watched |
| `mac_awake_set` | P→M | `on, minutes` (0: until turned off). Only acted on while watched |
| `call` | P→M | `state` ringing/active/ended, `key` (the call notification's key), `name, text, number, since` (ms; 0 until the call connects), `actions:[{i,title}]` (ringing only; run with `notif_act`) |
| `headsets` | P→M | `devices:[{addr, name}]` (Bluetooth headsets connected to the phone for calls, address uppercase with colons), `allowed` (call permissions granted). Sent on change and at session start |
| `calls_get` / `calls` | M→P / P→M | recents: `allowed, items:[{number, name, type (in/out/missed/rejected/blocked/voicemail), date (ms), dur (s), label, slot?, contact?}]`, newest first, at most 300 |
| `contacts_get` / `contacts` | M→P / P→M | `allowed, items:[{id, name, star, photo (has one), phones:[{n, label}]}]` |
| `contact_photo` | both | M→P `id`; P→M `id, jpg` (b64, 96 px wide; `""` = none) |
| `dial` | M→P | `number, sub, slot` (the SIM's subscription id, -1 = phone's default; the slot is only used when `sub` is missing, from older Macs. A `sub` that's no longer active means the default). The phone places the call with `TelecomManager.placeCall` |
| `sms_threads_get` / `sms_threads` | M→P / P→M | conversations, newest first (at most 300): `allowed, items:[{thread, address, snippet, date, unread, out}]` |
| `sms_thread_get` / `sms_thread` | M→P / P→M | M→P `thread, before?` (ms, to page back); P→M `thread, address, paged, more, items:[{id, body, date, status (received/sent/pending/failed), slot?}]`, oldest first, at most 200 |
| `sms_send` / `sms_sent` | M→P / P→M | M→P `to, body, sub, slot, ref` (SIM as for `dial`); P→M `ref, ok, why, thread` once the network accepted or refused it |
| `sms_changed` | P→M | the phone's SMS store changed (debounced): refresh |
| `app_open` / `app_opened` | P→M / M→P | P→M `ch, app`; M→P `ch`. A byte stream between two apps ("Apps") |
| `app_ack` | both | `ch, n`: that many of the stream's bytes were handed to the app |
| `app_close` | both | `ch, why?` (`off`: the app on the Mac isn't listening, `unknown`, `too many`, `closed`) |
| `call_end` / `call_answer` | M→P | end the current call or reject the ringing one / answer the ringing one (`TelecomManager`). The Mac declines with `call_end` rather than the dialer's notification button |

## Media

Times are ms. `pos` is the position at wall-clock `at` (ms since 1970); while `playing` the receiver extrapolates `pos + (now - at) * speed`.
The phone reads its media sessions through the notification listener's access (`MediaSessionManager.getActiveSessions`) and follows the one that's playing.
The Mac reads its now playing with a helper dylib that `/usr/bin/perl` loads (MediaRemote returns nothing to other unentitled processes since macOS 15.4) and sends commands with `MRMediaRemoteSendCommand` directly, which still works. It only reports a track once it has played (apps leave stale entries, such as a chat app's notification sound).

## Mac

The Mac card on the phone's home screen. Cosys measures nothing itself: it reads Vorssaint, another app on the Mac, through
`~/Library/Application Support/com.vorssaint.utils/cosys.sock` (`MacControls`), which only the local build in `~/proj/vorssaint-cosys`
opens (its `cosys/README.md` has the socket's protocol). With the official Vorssaint or none, `mac_stats` says `ok: false`.
The socket is held for as long as the session lasts, for the events; measuring starts and stops with `mac_watch`.

The phone asks for the rest with `{"t": "mac_do", "cmd": …}`: `sound`, `app_volume`, `brightness`, `busy`, `quit`, `clips`, `clip` and
`screenshot`, with the bridge's own fields; the Mac passes on no other command. It answers with `{"t": "mac_info", "info": …}`:

- `sound`, `displays`, `busy`, `clips`, `downloads`, `agents`, `quitting`: what the bridge said, as it is (`info` is its `t`). The state
  ones also come by themselves while the phone watches.
- `copied`: the text of a `clip` was just sent as a normal `clip` message. `sending`: a screenshot, or a copied image or files, follows
  as a file transfer. A screenshot is at most 1440 pixels wide over Bluetooth.
- `failed`: `why` says what to show the user.

The clipboard history is read only when the phone opens it, and one entry is sent when it's tapped: nothing is synced.

`{"t": "mac_alert", "kind", "title", "text"}` is a notification for the phone, unless turned off in the Mac's settings: the Mac runs hot
or out of memory or storage, its battery is low, and, only while nobody uses the Mac, a download or an AI agent finished. One of a
kind replaces the last, and the Mac's own state is repeated after 30 minutes at the earliest.

## Messages

SMS only: MMS and RCS (chat) messages aren't in Android's SMS store as plain rows, so they don't show. The phone reads with READ_SMS and sends with `SmsManager` (the SIM picked on the Mac, or the default); Android saves texts sent by an app that isn't the default SMS app to the store itself. Cosys can't mark messages read (only the default SMS app can write the store), so unread counts clear when the phone's own app reads them. Samsung's SMS provider ignores `QUERY_ARG_LIMIT`, so the phone stops reading at the limit itself.

## Calls

The Mac only offers calling while the phone and the Mac are connected to the same Bluetooth headset (multipoint): it compares the phone's `headsets` addresses with its own connected devices (IOBluetooth), so the call's audio is already in the user's ears. Recents, contacts and photos are read only when the Mac asks (the Phone window), and the Mac keeps them in memory only.

The phone sends `call` for notifications with category `call` from any app, whatever the mirroring allowlist says. Ringing is `CallStyle` type incoming, or an Answer/Accept button for older dialers.

## Apps

Other apps of the same person can use the link, so that each doesn't need pairing and transports of its own. An app on the phone opens
`content://app.cosys.link/<app>` (`AppLinkProvider`) and gets a socket (its `status` call gives the Mac's name, `mac`, and `transport`, `"Bluetooth"` or another way); Cosys answers only apps signed with its own key. On the Mac the
name stands for a Unix socket of this user's (`AppLinks.sockets`); there is no way to name any other. So far: `spiker`, the terminal,
whose `remote.sock` exists only while phone access is on there. Cosys copies the bytes and reads none of them: the apps prove to each
other who they are (Spiker wants a signature from the phone's own key), and Cosys gives encryption and the certainty which Mac it is.
`harv`, the music player, syncs its library this way: its `sync.sock` and `push.sock` are in `~/Library/Application Support/harv`
while it is open, and `dev.harv.android` is its app on the phone.

The phone picks `ch` and sends `app_open`. After `app_opened`, bytes go both ways in binary frames:

```
0x02 | ch (uint32 BE) | data
```

Each side acknowledges with `app_ack` what it has handed on, and has at most a window unacknowledged (Bluetooth 16 KB, Wi-Fi 256 KB).
Streams end with the session: the app opens a new one.

An app on the Mac can also tell its app on the phone something when that isn't connected to it. Cosys listens at the app's push
socket (`AppPushes.sockets`; so far `spiker`'s `push.sock`, there while phone access is on) for as long as a session lasts, and
looks for it again every 5 s when it isn't there. Each line written to it is a JSON object, at most 16 KB, sent to the phone as
`{"t": "app_push", "app": "spiker", "data": {…}}`. The phone hands `data` to that app (`AppLinks.push`) as an explicit broadcast,
`app.cosys.action.PUSH` with the object as the `data` extra, which wakes it. Only apps signed as Cosys is hold
`app.cosys.permission.PUSH`, which both sending and hearing it need. Cosys keeps none of it.

## Files

A transfer is offered by the sender (`file_offer`) and accepted automatically by the receiver (both devices are the user's own),
which answers `file_accept` with how much it already has. The sender then sends **binary chunk frames**: encrypted frames
whose plaintext starts with byte `0x01` instead of `{`:

```
0x01 | id (16 bytes) | file index (uint16 BE) | offset (uint64 BE) | data
```

The receiver acknowledges every chunk with `file_ack`; the sender keeps at most a window of unacknowledged bytes in flight
(Bluetooth: 16 KB chunks, 96 KB window; Wi-Fi: 256 KB chunks, 4 MB window). A chunk whose offset isn't what the receiver
expects is dropped and answered with a `file_ack` saying where it is. When every byte has arrived, the receiver checks each
file's SHA-256, saves it (Mac: `~/Downloads`; phone: `Downloads/Cosys`) and sends `file_ok` or `file_fail`.

**Which link:** on Wi-Fi a transfer starts right away. Over Bluetooth it starts only if what's left is under **30 KB**
(Bluetooth measured about 22 KB/s, so about 1.5 s). A bigger transfer started over Bluetooth asks the user: use the
hotspot (the Mac joins it, the session moves to Wi-Fi) or wait until both are on the same network. Either way it waits until
the session is on Wi-Fi.

**Resume:** if the session ends mid-transfer, the sender re-offers the same `id` on the next session (subject to the rule
above), and the receiver's `have` says where to continue. A receiver that already finished an `id` answers `file_ok` again.
Partial files live only in memory and the cache, so a resume works while both apps keep running.

# Home Broadcast

Android app (Kotlin / Jetpack Compose) that turns your phone into a walkie-talkie for
**Google Home / Google Home Mini / Google Cast** speakers on your Wi-Fi:

- **Hold** the big button, speak your message, **release** — it is recorded and
  immediately broadcast to every selected speaker.
- The app **finds the speakers on your network** automatically (mDNS / `_googlecast._tcp`)
  and shows them in a list with a checkbox and a **per-speaker broadcast volume** slider.
- For each speaker it **reads the current volume**, sets the broadcast volume,
  launches playback, waits for the message to finish, then **restores the original
  volume** (and mute state) and stops the receiver.
- No Google Play Services dependency: it speaks the Cast v2 protocol directly over TLS
  to port 8009, and serves the recorded clip over a tiny built-in HTTP server on the phone.

## Screenshots

| Speakers + volumes | Recording | Broadcasting | Done (volume restored) |
|---|---|---|---|
| ![Speaker list](docs/screenshots/speakers.png) | ![Recording](docs/screenshots/recording.png) | ![Broadcasting](docs/screenshots/broadcasting.png) | ![Done](docs/screenshots/done.png) |

## Features

- **Push-to-talk recording** — press and hold to record (AAC-LC in MP4, mono 44.1 kHz,
  96 kbps), release to stop and auto-broadcast. Clips are capped at 60 s; presses
  shorter than 0.35 s are discarded with a hint. While recording, the button pulses
  orange and shows the elapsed time.
- **Speaker discovery** — Android NSD/mDNS for `_googlecast._tcp` (with a Wi-Fi multicast
  lock), resolving friendly name (`fn`), model (`md`) and device id from TXT records.
  mDNS replies over Wi-Fi can be lost or late, so discovery is resilient:
  failed resolves are retried with backoff (0.5 s / 1.2 s / 2.5 s), fresh query
  rounds are sent automatically about every 12 s (so late responders appear within
  seconds without pressing anything), and a speaker is only dropped after it has been
  missing for two consecutive rounds (or NSD reports it lost). Refresh keeps the
  current list visible instead of clearing it, discovery retries if it fails to start,
  and it re-queries automatically when the network/Wi-Fi connects or changes.
- **Manual fallback** — "Add speaker by IP" for networks where multicast is blocked.
  It tries to fetch the friendly name/model from the device's local info endpoint
  (`http://IP:8008/setup/eureka_info`) and persists the speaker.
- **Per-speaker selection + volume** — checkbox and 0–100 % "Broadcast volume" slider
  for each speaker (default 70 %). Selections and volumes are remembered per device id.
- **Read → set → play → restore** — the speaker's original level and mute flag are
  read first and always restored afterwards: on success, on error, on **Cancel**, and
  when a new recording interrupts an ongoing broadcast. If a new broadcast starts while
  a cancelled one is still cleaning up, it waits for the restore to finish first so the
  two can't race on the same speaker.
- **Live per-speaker status** on each card: Connecting → Reading speaker volume →
  Speaker at 80% → setting 35% → Starting playback → Playing at 35% → Restoring volume
  to 80% → Done · volume restored to 80% (or the error, with whether the volume was
  restored).
- **Broadcast on release toggle** — on (default) sends the message the moment you let
  go. Off = release only saves the recording, so you can listen to it locally first
  (play/stop preview) and then tap **Broadcast** to send it. The setting is persisted.
- **Tap a speaker to send only to it** — once a message is recorded, tapping a speaker
  card broadcasts the last message to that speaker alone (at its slider volume),
  whether or not its checkbox is ticked; the checkboxes still control the multi-speaker
  **Broadcast** button. With no recording, tapping a card toggles its selection.
- **Local preview** of the last recorded message, and a **Broadcast** button to send
  the last message again without re-recording.
- **Cancel** button while broadcasting (stops playback and restores volumes).
- Dark Material 3 UI; mic permission banner + runtime request.

## Requirements

- Android 8.0+ (API 26+), phone on the same Wi-Fi/LAN as the speakers (no client
  isolation), microphone permission.
- Google Home / Home Mini / Nest / Chromecast / Cast-enabled TV devices. TVs also
  appear in the list as Cast targets (anything that advertises `_googlecast._tcp`).
- Speakers must be able to reach the phone's LAN IP on the clip server port (TCP 8765,
  or a random high port if 8765 is occupied).

## Building

Requires **JDK 17** (the default `java` on the dev Mac may be newer) and the Android SDK
(platform 35, build-tools 35.0.0):

```bash
export JAVA_HOME=/Users/slava/Library/Java/JavaVirtualMachines/jdk-17.0.21.1+2/Contents/Home
export ANDROID_HOME=$HOME/Library/Android/sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME

./gradlew :app:testDebugUnitTest :app:assembleDebug   # unit tests + debug APK
./gradlew :app:lintDebug                             # lint (0 errors)
./gradlew :app:assembleRelease                       # signed, minified release APK
```

Outputs:

| Variant | APK |
|---|---|
| Debug | `app/build/outputs/apk/debug/app-debug.apk` |
| Release (signed, R8) | `app/build/outputs/apk/release/app-release.apk` (~1.3 MB) |

### Release signing

`keystore.properties` + `gbroadcast-release.keystore` (alias `gbroadcast`) live in the
project root and are git-ignored; the passwords are only in `keystore.properties`.
A backup copy of both is kept at `~/gbroadcast-keystore-backup/`. Losing them means an
installed copy can never be updated in place (you would have to uninstall first).

## Installing on the phone

Download the signed `app-release.apk` from the [latest release](../../releases/latest)
(or build it yourself with the commands above), then:

```bash
adb install -r app-release.apk
# or copy the APK to the phone and open it
```

Grant microphone access when asked (or via the banner). If the speakers don't appear
within a few seconds, check that the phone is on the same Wi-Fi and tap **Add speaker
by IP** with the speaker's IP (e.g. `192.168.10.220`).

## How it works

1. **Record** — `MediaRecorder` (AAC, MPEG-4 container, 96 kbps mono 44.1 kHz) writes
   `cacheDir/recordings/clip-*.m4a` while the button is held.
2. **Clip server** — on release the clip bytes are published in memory behind a random
   token URL on a small `ServerSocket`-based HTTP server (`ClipServer`), reachable at
   `http://<phone-wifi-ip>:8765/<token>/message.m4a`. It supports `GET`/`HEAD` and
   single-range requests (`Range: bytes=…` → `206 Partial Content`), which the Cast
   receiver uses.
3. **Per-speaker broadcast** (`CastBroadcaster`) — each selected speaker is handled in
   parallel on its own TLS connection to port 8009 (`CastClient`, minimal Cast v2
   protobuf framing + JSON payloads, heartbeat PING/PONG, requestId matching):
   1. `GET_STATUS` on `receiver-0` → remember `volume.level` and `volume.muted`.
   2. `SET_VOLUME` to the slider's level, unmuted; verifies the new level.
   3. `LAUNCH` app `CC1AD845` (Default Media Receiver) → `transportId`/`sessionId`.
   4. `CONNECT` to the transport, then media `LOAD` with `contentId` = clip URL,
      `contentType: audio/mp4`, `streamType: BUFFERED`.
   5. Wait for playback to finish (pushed `MEDIA_STATUS` events + `GET_STATUS` polling;
      timeout = clip duration + 15 s).
   6. Always (in `NonCancellable` cleanup): `SET_VOLUME` back to the original level and
      mute flag (verified, up to 3 attempts), `STOP` the receiver session, close.
4. **UI state** — `AppViewModel` exposes a `StateFlow<UiState>`; each speaker card shows
   live progress; a snackbar summarises the result.

### Protocol notes

- Cast v2 messages are protobuf `CastMessage` frames (4-byte big-endian length +
  fields: 1 protocol_version, 2 source_id, 3 destination_id, 4 namespace,
  5 payload_type, 6 payload_utf8) — implemented in `cast/CastProto.kt`.
- Namespaces: `urn:x-cast:com.google.cast.tp.connection`,
  `urn:x-cast:com.google.cast.tp.heartbeat`, `urn:x-cast:com.google.cast.receiver`,
  `urn:x-cast:com.google.cast.media`.
- The device's self-signed TLS certificate is accepted (trust-all `X509TrustManager`),
  as required for Cast senders on the local network.

## Notes / limitations

- Starting a broadcast launches the Default Media Receiver, which **replaces whatever
  was playing** on that speaker (e.g. music); the receiver is stopped after the message.
- If the app process is force-killed mid-broadcast, the volume may stay at the broadcast
  level until changed manually (Cancel, a normal completion, or errors always restore it).
- Multi-room speaker *groups* are not enumerated separately — individual devices are
  listed; select several speakers to broadcast to them simultaneously.
- Discovery uses mDNS, so it does not work from the Android emulator (NAT blocks
  multicast). On real phones on the same Wi-Fi it works out of the box; the emulator
  test used "Add speaker by IP" plus a debug-only intent extra (see below).

### Debug/test hook (debug builds only)

In debug builds `MainActivity` accepts `--es media_authority host:port`, which overrides
the authority used in the clip URL (for emulator testing where the emulator isn't
reachable from the speakers):

```bash
adb shell am start -n app.homebroadcast/.MainActivity --es media_authority 192.168.10.50:18766
```

## Project layout

```
app/src/main/java/app/homebroadcast/
  MainActivity.kt             Compose entry point
  AppViewModel.kt             UI state, discovery, recording, broadcast orchestration, prefs
  ui/HomeScreen.kt, Theme.kt  Material 3 UI
  cast/CastProto.kt           Cast v2 protobuf encode/decode + framing
  cast/CastJson.kt            JSON payloads/parsers + namespace constants
  cast/CastClient.kt          TLS connection, heartbeat, request/response, media events
  cast/CastBroadcaster.kt     Per-speaker read volume → set → play → restore flow
  discovery/SpeakerDiscovery.kt  NSD/mDNS discovery + multicast lock
  http/ClipServer.kt, HttpRange.kt  HTTP clip server with Range support
  audio/Recorder.kt, ClipPlayer.kt  MediaRecorder + local preview
  data/Models.kt, Prefs.kt    Models + SharedPreferences persistence
  net/NetworkUtils.kt         Phone LAN IPv4 lookup
app/src/test/java/app/homebroadcast/
  CastProtoTest.kt, CastJsonTest.kt, HttpRangeTest.kt
```

## Verified on

Tested against **Slavas Bedroom speaker** (Google Home Mini, `192.168.10.220`):

- Protocol probe: original volume 80 % → set 35 % → played 3.25 s AAC/MP4 clip fetched
  via HTTP `206` → restored 80 % → receiver stopped.
- Debug APK on the Pixel 8 API 35 emulator (clip served via a host port-forward):
  added speaker by IP (friendly name resolved), set slider to 35 %, held to record
  2.4 s, released → speaker read 80 % → set 35 % → clip fetched from the app's
  `ClipServer` (`206 0-32489/32490`) and played → restored to 80 %; UI showed
  "Done · volume restored to 80 %".
- "Broadcast on release" off: releasing a recording did not touch the speaker (stayed
  at 80 %, no Cast session); preview played locally; tapping **Broadcast** then played
  it on the speaker at 35 % and restored 80 %; the toggle stayed off across restarts.
  With the toggle back on, release auto-broadcast as before.
- Tap-to-broadcast with a recorded message: speaker unchecked ("Clear all", 0 selected)
  and "Broadcast on release" off — tapping the speaker card sent the last message to
  that speaker only at its slider volume, restored 80 %, and left the checkbox
  unticked. Without a recording, tapping the card just toggled its checkbox.
- Cancel during a 10 s broadcast → speaker restored to 80 %, receiver app stopped,
  snackbar "Broadcast cancelled — restoring speaker volumes".
- Release APK (R8): launch, microphone permission dialog, hold-to-record, add-by-IP
  with name lookup, and speaker persistence across app restart.
- Unit tests: Cast v2 protobuf round-trips/edge cases, receiver/media JSON parsing and
  payload builders, HTTP Range parsing. Lint: 0 errors.

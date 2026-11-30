# VoxLocal

**Direct voice chat for people on the same local network.** VoxLocal uses a Flutter interface and a Rust UDP engine. Connect manually with an IPv4 address and UDP port: no account, signaling server, cloud backend, discovery service, STUN/TURN, or external relay is used.

> **Network/security note:** VoxLocal is an early LAN voice application. The current transport sends unencrypted PCM audio and has no peer authentication. Anyone able to observe or inject traffic on your local network may be able to listen or interfere. Use it only on a trusted private Wi-Fi/hotspot, and do not expose the UDP port to the public internet. Firewall rules should be limited to your private network.

## Features

- Direct IPv4 UDP voice for one-to-one and multi-peer sessions; each participant adds the others manually.
- Rust transport engine with a C ABI for Flutter FFI, fixed-size datagrams, paced 10 ms delivery, bounded send/receive buffering, and no central-service dependency.
- Mono 24 kHz PCM16 audio, split into 10 ms packets; PCM is the cross-platform baseline (Opus is not currently negotiated or implemented).
- Live peer state (waiting, connected, muted, speaking), round-trip time, jitter estimate, and packet-loss estimate.
- Microphone enable/stop, input-device selection where supported, mute, push-to-talk, live level meter, and local IP/port display.
- Flutter UI for Android, iOS, and Windows, with platform microphone/network permissions and build workflows.

## How to connect

1. Put all devices on the **same Wi-Fi or hotspot**. Guest/client isolation must be off. A VPN can interfere with local routing.
2. Start VoxLocal on each device. The app shows its IPv4 address and listening UDP port (default `45890`). The address list can contain several interfaces; choose the one belonging to the shared LAN.
3. On each device, enter the other participant's `IP:port`, such as `192.168.1.24:45890`, and tap **+**. For a group, every participant adds every other participant. Audio is sent directly to the configured peers.
4. Tap **Enable microphone** and grant microphone permission. Choose **Mute** or **PTT mode** as needed. In PTT mode, hold **HOLD TO TALK** to transmit.
5. If the default UDP port is occupied, change **Listen on UDP port** before adding peers, then tell all participants the new port.

The first call may be blocked by a firewall. Allow VoxLocal's incoming **UDP** traffic on the private/local network only. On Windows, accept the private-network firewall prompt; do not enable a public-network rule. On Android/iOS, permit microphone access and keep the app in the foreground while talking. Some phones pause audio capture in the background.

## Repository layout

```text
crates/voxlocal-engine/       Rust UDP audio engine + C ABI
voxlocal/                     Flutter / Dart application
  lib/main.dart               Responsive UI, microphone capture and playback
  lib/engine.dart             Rust FFI bindings
scripts/                      Android, iOS, Windows build helpers
.github/workflows/build.yml   Engine tests and platform release builds
crates/sls-*/                 Earlier Screen Local Share modules (not used by VoxLocal)
platforms/                    Earlier Screen Local Share host files (not used by VoxLocal)
```

The `sls-*` crates and `platforms/` files belong to the repository's earlier screen-sharing application and are not dependencies of the VoxLocal Flutter app. VoxLocal's Rust engine is the `voxlocal-engine` workspace crate.

## Build prerequisites

- Rust stable toolchain (`rustup`/`cargo`).
- Flutter stable SDK and its platform prerequisites: Android SDK/NDK for Android; Xcode on macOS for iOS; Visual Studio with C++ desktop workload for Windows.
- Android builds additionally need `cargo-ndk` (`cargo install cargo-ndk`). Set `ANDROID_NDK_HOME` to the installed NDK directory.

The scripts generate the standard Flutter platform scaffolding on first run. Generated Flutter files and compiled native libraries are ignored by Git.

### Android APK

Linux or macOS with Android SDK/NDK installed:

```bash
cargo install cargo-ndk
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/<installed-version>" # adjust for your SDK
./scripts/build-voxlocal-android.sh
```

The release APK is written to `voxlocal/build/app/outputs/flutter-apk/app-release.apk`. To install it locally, connect a device with USB debugging enabled and run `flutter install --release` from `voxlocal/`.

### Windows desktop

On Windows, in PowerShell with Rust MSVC and Flutter installed:

```powershell
.\scripts\build-voxlocal-windows.ps1
```

The runner and `voxlocal_engine.dll` are in `voxlocal\build\windows\x64\runner\Release\`. Distribute the whole folder (not just the `.exe`). The first launch can trigger the Windows Defender Firewall prompt.

### iOS

On macOS with Xcode and Flutter installed:

```bash
./scripts/build-voxlocal-ios.sh
```

This produces an unsigned device app at `voxlocal/build/ios/iphoneos/Runner.app`. To install on a phone, open `voxlocal/ios/Runner.xcworkspace` in Xcode, select a signing team and bundle identifier, then archive/deploy. App Store distribution and signed IPA export require your Apple signing credentials; CI intentionally produces an unsigned build.

### Manual commands

For a platform not covered by a helper, first generate its Flutter project scaffolding from `voxlocal/`:

```bash
flutter create --project-name voxlocal --platforms android,ios,windows .
python3 ../scripts/prepare_voxlocal_flutter.py all
flutter pub get
```

Build the engine for your target and place its library where the Flutter runner can load it:

```bash
cargo test -p voxlocal-engine
cargo build --release -p voxlocal-engine
```

Platform native libraries are loaded as `libvoxlocal_engine.so` on Android, `libvoxlocal_engine.a` force-linked into the iOS app, and `voxlocal_engine.dll` beside the Windows runner executable. Use the platform scripts for the correct Rust target triples and packaging paths.

## Protocol and current scope

The Rust crate listens on the selected UDP port and accepts packets only from explicitly added peer endpoints. Audio frames use a compact versioned header, monotonically increasing sequence values, and little-endian PCM16 payloads. The engine measures RTT with direct UDP ping/pong packets and derives loss/jitter from received audio datagrams. Its receive queue is bounded and drops old audio rather than allowing latency to grow without limit. The app does not automatically discover peers or connect through NAT; peers must be mutually reachable on the LAN.

There is no Opus codec yet: this implementation deliberately uses PCM16 to keep the first transport dependency-free and portable. It consumes more Wi-Fi bandwidth than a compressed codec. Output-device selection, VAD, encryption/authentication, NAT traversal, background calling, and signed mobile release packaging are not part of this initial implementation.

## CI artifacts

`.github/workflows/build.yml` runs Rust engine tests and builds an Android APK, a Windows x64 ZIP containing the runner and engine DLL, and an unsigned iOS app bundle ZIP. Download artifacts from the successful GitHub Actions workflow run. The workflow does not sign iOS releases or publish anything to a server.

## License

MIT (see workspace crate manifests and repository history).

#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to your Android NDK directory}"
command -v flutter >/dev/null || { echo 'Flutter SDK is required.' >&2; exit 1; }
command -v cargo-ndk >/dev/null || { echo 'Install cargo-ndk: cargo install cargo-ndk' >&2; exit 1; }
cd "$ROOT/voxlocal"
flutter create --project-name voxlocal --platforms android .
python3 "$ROOT/scripts/prepare_voxlocal_flutter.py" android
cd "$ROOT"
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o voxlocal/android/app/src/main/jniLibs build --release -p voxlocal-engine
cd voxlocal
flutter pub get
flutter build apk --release
printf '\nAPK: %s\n' "$ROOT/voxlocal/build/app/outputs/flutter-apk/app-release.apk"

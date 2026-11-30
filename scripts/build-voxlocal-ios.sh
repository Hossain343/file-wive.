#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS builds require macOS and Xcode.' >&2; exit 1; }
command -v flutter >/dev/null || { echo 'Flutter SDK is required.' >&2; exit 1; }
cd "$ROOT/voxlocal"
flutter create --project-name voxlocal --platforms ios .
python3 "$ROOT/scripts/prepare_voxlocal_flutter.py" ios
cd "$ROOT"
rustup target add aarch64-apple-ios
cargo build --release -p voxlocal-engine --target aarch64-apple-ios
mkdir -p voxlocal/ios/Runner
cp target/aarch64-apple-ios/release/libvoxlocal_engine.a voxlocal/ios/Runner/libvoxlocal_engine.a
cd voxlocal
flutter pub get
flutter build ios --release --no-codesign
printf '\niOS app: %s\n' "$ROOT/voxlocal/build/ios/iphoneos/Runner.app"

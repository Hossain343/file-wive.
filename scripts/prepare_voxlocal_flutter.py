#!/usr/bin/env python3
"""Apply VoxLocal platform permissions and Rust linker settings after flutter create."""
from pathlib import Path
import plistlib
import re
import sys

root = Path(__file__).resolve().parents[1]
project = root / "voxlocal"
platform = sys.argv[1] if len(sys.argv) > 1 else "all"

if platform in ("all", "android"):
    manifest = project / "android/app/src/main/AndroidManifest.xml"
    if manifest.exists():
        text = manifest.read_text()
        permissions = (
            "android.permission.INTERNET",
            "android.permission.RECORD_AUDIO",
            "android.permission.MODIFY_AUDIO_SETTINGS",
        )
        for permission in permissions:
            declaration = f'<uses-permission android:name="{permission}"/>'
            if permission not in text:
                text = text.replace("<application", f"{declaration}\n    <application", 1)
        manifest.write_text(text)

if platform in ("all", "ios"):
    plist = project / "ios/Runner/Info.plist"
    if plist.exists():
        values = plistlib.loads(plist.read_bytes())
        values["NSMicrophoneUsageDescription"] = (
            "VoxLocal uses your microphone to send voice directly to peers on your local network."
        )
        values["NSLocalNetworkUsageDescription"] = (
            "VoxLocal connects directly to voice peers on your local network."
        )
        plist.write_bytes(plistlib.dumps(values, sort_keys=False))

    project_file = project / "ios/Runner.xcodeproj/project.pbxproj"
    if project_file.exists():
        text = project_file.read_text()
        if "-force_load" not in text:
            text = re.sub(
                r"OTHER_LDFLAGS = (.*?);",
                r'OTHER_LDFLAGS = \1 "-force_load $(SRCROOT)/libvoxlocal_engine.a";',
                text,
            )
            project_file.write_text(text)

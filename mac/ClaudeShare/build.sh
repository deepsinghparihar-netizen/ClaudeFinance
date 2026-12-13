#!/bin/bash
# Builds ClaudeShare.app next to this script. Run on your Mac: ./build.sh
set -euo pipefail
cd "$(dirname "$0")"
swift build -c release
APP="ClaudeShare.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS"
cp .build/release/ClaudeShare "$APP/Contents/MacOS/ClaudeShare"
cp Info.plist "$APP/Contents/Info.plist"
codesign --force --sign - "$APP"
# Register the right-click Service
/System/Library/CoreServices/pbs -update || true
echo "Built $APP. Move it to /Applications and open it once."

#!/bin/bash
# Kullanım: ./build.sh            → build/WaveCard.app üretir
#           ./build.sh install    → ayrıca /Applications'a kurar ve oradan başlatır
set -euo pipefail
cd "$(dirname "$0")"
swift build -c release --arch arm64
BIN="$(swift build -c release --arch arm64 --show-bin-path)/WaveCard"
APP="build/WaveCard.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/WaveCard"
cp Resources/Info.plist "$APP/Contents/Info.plist"
cp -R Resources/*.lproj "$APP/Contents/Resources/"   # izin pencereleri için çeviriler
cp Resources/AppIcon.icns "$APP/Contents/Resources/AppIcon.icns"   # uygulama simgesi
codesign --force --sign - "$APP"
echo "✅ Hazır: $(pwd)/$APP"

if [[ "${1:-}" == "install" ]]; then
    pkill -x WaveCard 2>/dev/null || true
    sleep 0.5
    rm -rf /Applications/WaveCard.app
    cp -R "$APP" /Applications/WaveCard.app
    open /Applications/WaveCard.app
    echo "✅ Kuruldu ve başlatıldı: /Applications/WaveCard.app"
fi

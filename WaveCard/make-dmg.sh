#!/bin/bash
# Kullanım: ./make-dmg.sh   → build/WaveCard-<sürüm>.dmg üretir (sürükle-bırak kurulum)
# İçerik: WaveCard.app + Applications kısayolu + "ilk açılış" notu (EN/TR).
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
VERSION=$(/usr/libexec/PlistBuddy -c "Print :CFBundleShortVersionString" Resources/Info.plist)
DMG="build/WaveCard-$VERSION.dmg"
STAGE="build/dmg"
rm -rf "$STAGE" "$DMG"
mkdir -p "$STAGE"
cp -R build/WaveCard.app "$STAGE/"
ln -s /Applications "$STAGE/Applications"
cat > "$STAGE/Read Me First — Önce Oku.txt" <<'EOF'
WaveCard — Install
==================
1. Drag WaveCard onto the Applications folder.
2. Open WaveCard from Applications (or Launchpad / Spotlight).
3. The first time, macOS may say it can't verify the app, because WaveCard
   is a free app that isn't signed with a paid Apple developer certificate.
   To open it anyway: System Settings › Privacy & Security › scroll down ›
   "WaveCard was blocked…" › Open Anyway, then confirm.
4. WaveCard lives in the menu bar (top right). Allow audio capture and
   automation when asked — nothing is recorded or stored.
Requires macOS 14.2 or later on an Apple Silicon Mac.

WaveCard — Kurulum
==================
1. WaveCard'ı Applications (Uygulamalar) klasörünün üstüne sürükle.
2. WaveCard'ı Uygulamalar'dan (ya da Launchpad / Spotlight) aç.
3. İlk açılışta macOS uygulamayı doğrulayamadığını söyleyebilir; çünkü
   WaveCard ücretli Apple geliştirici sertifikasıyla imzalanmamış ücretsiz
   bir uygulama. Yine de açmak için: Sistem Ayarları › Gizlilik ve Güvenlik ›
   aşağı kaydır › "WaveCard engellendi…" › Yine de Aç, sonra onayla.
4. WaveCard menü çubuğunda (sağ üst) yaşar. Sorulduğunda ses yakalama ve
   otomasyon izinlerini ver — hiçbir şey kaydedilmez ya da saklanmaz.
macOS 14.2 veya üstü ve Apple Silicon Mac gerekir.

© 2026 Tuna Büyükpınar · GPL-3.0 · https://github.com/tunacode0/WaveCard
EOF
hdiutil create -volname "WaveCard $VERSION" -srcfolder "$STAGE" -fs HFS+ -format UDZO -imagekey zlib-level=9 -ov "$DMG" >/dev/null
rm -rf "$STAGE"
echo "✅ Kurulum dosyası: $(pwd)/$DMG ($(du -h "$DMG" | cut -f1 | xargs))"

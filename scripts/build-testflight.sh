#!/usr/bin/env bash
# Build + upload Minos to TestFlight, headless (no Xcode GUI, works over SSH).
# Prereqs (one-time):
#   ~/private_keys/AuthKey_$ASC_KEY_ID.p8  (Admin ASC key — required for distribution)
#   ~/agent/.build-keychain-pass           (headless signing keychain password)
#   ~/agent/.asc-build.env                 (exports ASC_KEY_ID, ASC_ISSUER_ID, APPLE_TEAM_ID)
# Usage: build-testflight.sh [build_number]
#   The binary carries no credentials — the proxy (and all tokens) are
#   configured at runtime in the app's Settings. One build for everyone.
set -euo pipefail
export PATH=/opt/homebrew/bin:$PATH

[ -f ~/agent/.asc-build.env ] && source ~/agent/.asc-build.env
KEY_ID="${ASC_KEY_ID:?set ASC_KEY_ID (App Store Connect API key id)}"
ISSUER="${ASC_ISSUER_ID:?set ASC_ISSUER_ID (App Store Connect issuer id)}"
TEAM="${APPLE_TEAM_ID:?set APPLE_TEAM_ID (Apple Developer team id)}"
BUILD_NUM="${1:-1}"
SRC="$(cd "$(dirname "$0")/../ios" && pwd)"
WORK=/tmp/minos-build

# Headless keychain (login keychain is locked over SSH)
KP=$(cat ~/agent/.build-keychain-pass)
security unlock-keychain -p "$KP" build.keychain || true

rm -rf "$WORK" && mkdir -p "$WORK" && cp -R "$SRC/" "$WORK/ios/"
cd "$WORK/ios"

# Icon: 1024x1024, NO alpha (bmp round-trip strips it)
mkdir -p Minos/Assets.xcassets/AppIcon.appiconset
rsvg-convert -w 1024 -h 1024 -b '#1f4e5f' icon/icon.svg -o /tmp/minos-icon.png
sips -s format bmp /tmp/minos-icon.png --out /tmp/minos-icon.bmp >/dev/null
sips -s format png /tmp/minos-icon.bmp --out Minos/Assets.xcassets/AppIcon.appiconset/icon.png >/dev/null
cat > Minos/Assets.xcassets/AppIcon.appiconset/Contents.json <<'JSON'
{"images":[{"filename":"icon.png","idiom":"universal","platform":"ios","size":"1024x1024"}],
 "info":{"author":"xcode","version":1}}
JSON
cat > Minos/Assets.xcassets/Contents.json <<'JSON'
{"info":{"author":"xcode","version":1}}
JSON

xcodegen generate

xcodebuild -project Minos.xcodeproj -scheme Minos -configuration Release \
  -destination 'generic/platform=iOS' -archivePath "$WORK/Minos.xcarchive" \
  -allowProvisioningUpdates \
  -authenticationKeyPath ~/private_keys/AuthKey_$KEY_ID.p8 \
  -authenticationKeyID $KEY_ID -authenticationKeyIssuerID $ISSUER \
  DEVELOPMENT_TEAM=$TEAM CODE_SIGN_STYLE=Automatic \
  CURRENT_PROJECT_VERSION="$BUILD_NUM" \
  archive

cat > "$WORK/EO.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>signingStyle</key><string>automatic</string>
  <key>teamID</key><string>__TEAM__</string>
  <key>destination</key><string>export</string>
</dict></plist>
PLIST
sed -i '' "s/__TEAM__/$TEAM/" "$WORK/EO.plist"

xcodebuild -exportArchive -archivePath "$WORK/Minos.xcarchive" \
  -exportPath "$WORK/out" -exportOptionsPlist "$WORK/EO.plist" \
  -allowProvisioningUpdates \
  -authenticationKeyPath ~/private_keys/AuthKey_$KEY_ID.p8 \
  -authenticationKeyID $KEY_ID -authenticationKeyIssuerID $ISSUER

xcrun altool --upload-app -f "$WORK"/out/*.ipa -t ios \
  --apiKey $KEY_ID --apiIssuer $ISSUER
echo "UPLOADED build $BUILD_NUM"

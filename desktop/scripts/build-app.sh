#!/bin/sh
# 编译「掌驭」的 Mac 助手并打包成 Palmo.app。
#
#   scripts/build-app.sh                  产物在 desktop/build/Palmo.app
#   VERSION=1.0.0 scripts/build-app.sh    指定版本号
#   SIGN_IDENTITY="Apple Development: …" scripts/build-app.sh    指定签名证书
#   SIGN_IDENTITY=- scripts/build-app.sh  不用证书（临时签名）
#
# 签名很重要：macOS 靠签名认出"还是同一个程序"。用同一张证书签名，重新编译之后
# 「辅助功能」的授权依然有效；临时签名则每次编译都要重新授权。
set -eu

cd "$(dirname "$0")/.."

VERSION="${VERSION:-1.0.0}"
OUT="${OUT:-build}"
APP="$OUT/Palmo.app"
BUNDLE_ID="io.github.zhjx922.palmo.desktop"

echo "==> 编译 palmo $VERSION"
mkdir -p "$OUT"
go build -trimpath -ldflags "-s -w -X main.version=$VERSION" -o "$OUT/palmo" ./cmd/palmo

echo "==> 组装 $APP"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$OUT/palmo" "$APP/Contents/MacOS/Palmo"

# 应用图标：design/logo/icon-macos-1024.png 缩成各个尺寸，再打成 .icns
ICON_SRC="../design/logo/icon-macos-1024.png"
ICONSET="$OUT/AppIcon.iconset"
rm -rf "$ICONSET"
mkdir -p "$ICONSET"
for size in 16 32 128 256 512; do
	double=$((size * 2))
	sips -z "$size" "$size" "$ICON_SRC" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
	sips -z "$double" "$double" "$ICON_SRC" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"
rm -rf "$ICONSET"

cat >"$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>CFBundleIdentifier</key>
	<string>$BUNDLE_ID</string>
	<key>CFBundleName</key>
	<string>Palmo</string>
	<key>CFBundleDisplayName</key>
	<string>掌驭</string>
	<key>CFBundleExecutable</key>
	<string>Palmo</string>
	<key>CFBundleIconFile</key>
	<string>AppIcon</string>
	<key>CFBundlePackageType</key>
	<string>APPL</string>
	<key>CFBundleInfoDictionaryVersion</key>
	<string>6.0</string>
	<key>CFBundleShortVersionString</key>
	<string>$VERSION</string>
	<key>CFBundleVersion</key>
	<string>$VERSION</string>
	<key>LSMinimumSystemVersion</key>
	<string>11.0</string>
	<!-- 只在菜单栏出现，不占程序坞 -->
	<key>LSUIElement</key>
	<true/>
	<key>NSHighResolutionCapable</key>
	<true/>
</dict>
</plist>
PLIST

# 没有指定证书时用钥匙串里第一张可用的代码签名证书，一张都没有就退回临时签名
IDENTITY="${SIGN_IDENTITY:-}"
if [ -z "$IDENTITY" ]; then
	IDENTITY="$(security find-identity -v -p codesigning 2>/dev/null | awk '/^ *1\)/ {print $2}')"
fi
if [ -z "$IDENTITY" ]; then
	IDENTITY="-"
fi

if [ "$IDENTITY" = "-" ]; then
	echo "==> 临时签名（没有可用的证书：以后每次重新编译都要重新授予「辅助功能」权限）"
else
	echo "==> 用证书 $IDENTITY 签名"
fi
codesign --force --sign "$IDENTITY" --identifier "$BUNDLE_ID" "$APP"
codesign --verify --strict "$APP"

echo "==> 完成：$(pwd)/$APP"
echo "    运行：open \"$(pwd)/$APP\""

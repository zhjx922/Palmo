#!/bin/sh
# 打包「掌驭」的发版文件到 dist/：手机端的 APK 和 Mac 助手的压缩包。
#
#   scripts/make-dist.sh
#
# 版本号取 android/app/build.gradle.kts 里的 versionName，两端用同一个。
# APK 用 android/keystore.properties 里的密钥签名，没有这个文件就停下。
# Mac 助手默认临时签名：发出去的包不该带开发者个人的证书。
# 自己用时可以指定 SIGN_IDENTITY，重新编译后不用重新授权「辅助功能」。
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DIST="$ROOT/dist"
mkdir -p "$DIST"

if [ ! -f "$ROOT/android/keystore.properties" ]; then
	echo "缺少 android/keystore.properties，没法给 APK 签名" >&2
	exit 1
fi

VERSION="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$ROOT/android/app/build.gradle.kts")"

echo "==> 手机端 $VERSION"
(cd "$ROOT/android" && ./gradlew --console=plain -q :app:assembleRelease)
cp "$ROOT/android/app/build/outputs/apk/release/app-release.apk" "$DIST/palmo-$VERSION.apk"

echo "==> Mac 助手 $VERSION"
(cd "$ROOT/desktop" && VERSION="$VERSION" SIGN_IDENTITY="${SIGN_IDENTITY:--}" OUT=build/dist scripts/build-app.sh)
# ditto 打的压缩包会保留签名和扩展属性，普通的 zip 命令不一定
rm -f "$DIST/Palmo-$VERSION-mac.zip"
ditto -c -k --keepParent "$ROOT/desktop/build/dist/Palmo.app" "$DIST/Palmo-$VERSION-mac.zip"

echo "==> 完成"
ls -lh "$DIST"

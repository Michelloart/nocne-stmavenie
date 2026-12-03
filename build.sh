#!/bin/bash
# Build bez Gradle: aapt + javac + dx + apksigner. Výstup: out/stmavenie.apk
set -e
cd "$(dirname "$0")"
PLAT=/usr/lib/android-sdk/platforms/android-23/android.jar
FW=${FW_JAR:-$HOME/dl/android-all-14-robolectric-10818077.jar}  # novšie API len na kompiláciu
rm -rf out && mkdir -p out/gen out/classes out/dex
aapt package -f -m -J out/gen -M AndroidManifest.xml -S res -I "$PLAT" -F out/base.apk
javac -nowarn --release 8 -classpath "$FW" -d out/classes \
  $(find src out/gen -name '*.java') 2>&1 | grep -v '^Picked up\|warning' || true
dalvik-exchange --dex --min-sdk-version=21 --output=out/dex/classes.dex out/classes
cp out/base.apk out/unsigned.apk
(cd out/dex && aapt add ../unsigned.apk classes.dex >/dev/null)
zipalign -f 4 out/unsigned.apk out/aligned.apk
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias key -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Stmavenie" 2>/dev/null
apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out out/stmavenie.apk out/aligned.apk
apksigner verify out/stmavenie.apk && ls -la out/stmavenie.apk

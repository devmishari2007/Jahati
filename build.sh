#!/usr/bin/env bash
# Build «جهاتي» APK without Gradle, using Android build-tools directly.
# Signing key: jahati-release.p12 + signing.properties in this folder
# (kept OUT of the source zip; reuse for future versions so updates install
# over the previous version keeping the contacts).
set -euo pipefail
cd "$(dirname "$0")"

if [ -z "${ANDROID_HOME:-}" ]; then
  if [ -d "$HOME/workspace/android-toolchain/sdk" ]; then
    ANDROID_HOME="$HOME/workspace/android-toolchain/sdk"
  else
    ANDROID_HOME=/opt/android-sdk
  fi
fi
if [ -x "$HOME/workspace/android-toolchain/jdk/bin/java" ]; then
  export JAVA_HOME="$HOME/workspace/android-toolchain/jdk"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT="${1:-$HOME/workspace/goals/goal-8/files/Jahati-v1.2.apk}"
VERSION_CODE="${VERSION_CODE:-3}"
VERSION_NAME="${VERSION_NAME:-1.2}"
SRC=app/src/main

mkdir -p build/classes build/gen build/dex build/test-classes "$(dirname "$OUT")"
rm -rf build/classes build/dex build/gen build/test-classes
mkdir -p build/classes build/dex build/gen build/test-classes

echo "==> Running unit tests (when JUnit jar is available)"
JUNIT_JAR="${JUNIT_JAR:-$HOME/workspace/android-toolchain/gradle-8.9/lib/junit-4.13.2.jar}"
HAMCREST_JAR="${HAMCREST_JAR:-$HOME/workspace/android-toolchain/gradle-8.9/lib/hamcrest-core-1.3.jar}"
if [ -f "$JUNIT_JAR" ] && [ -f "$HAMCREST_JAR" ]; then
  javac -encoding UTF-8 -cp "$JUNIT_JAR:$HAMCREST_JAR" -d build/test-classes \
    "$SRC/java/com/wasil/contacts/ContactRecord.java" \
    "$SRC/java/com/wasil/contacts/PhoneNumbers.java" \
    "$SRC/java/com/wasil/contacts/CsvCodec.java" \
    "$SRC/java/com/wasil/contacts/RecoveryImport.java" \
    app/src/test/java/com/wasil/contacts/CsvCodecTest.java \
    app/src/test/java/com/wasil/contacts/PhoneNumbersTest.java \
    app/src/test/java/com/wasil/contacts/RecoveryImportTest.java
  java -cp "build/test-classes:$JUNIT_JAR:$HAMCREST_JAR" \
    org.junit.runner.JUnitCore \
    com.wasil.contacts.CsvCodecTest com.wasil.contacts.PhoneNumbersTest \
    com.wasil.contacts.RecoveryImportTest
else
  echo "    JUnit jar not found, skipping (run ./gradlew test in Android Studio)"
fi

echo "==> Compiling resources"
"$BT/aapt2" compile --dir "$SRC/res" -o build/res.zip

echo "==> Linking APK"
# aapt2 needs a package attribute; the Gradle manifest gets it from the
# namespace, so generate a copy for the manual link only.
sed 's/<manifest /<manifest package="com.wasil.contacts" /' \
  "$SRC/AndroidManifest.xml" > build/AndroidManifest.xml
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest build/AndroidManifest.xml \
  --java build/gen \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  build/res.zip

echo "==> Compiling Java"
find "$SRC/java" build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 8 -target 8 \
  -classpath "$ANDROID_JAR" \
  -d build/classes @build/sources.txt

echo "==> Dexing"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output build/dex \
  $(find build/classes -name '*.class')

echo "==> Adding dex"
python3 - <<'PY'
import zipfile, shutil, glob, os
shutil.copy('build/unsigned.apk', 'build/with-dex.apk')
with zipfile.ZipFile('build/with-dex.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    for dex in sorted(glob.glob('build/dex/classes*.dex')):
        z.write(dex, os.path.basename(dex))
PY

echo "==> Aligning"
"$BT/zipalign" -f 4 build/with-dex.apk build/aligned.apk
"$BT/zipalign" -c 4 build/aligned.apk

if [ ! -f signing.properties ]; then
  echo "==> Generating signing password (signing.properties, keep private)"
  python3 - <<'PY'
import secrets
with open('signing.properties', 'w') as f:
    f.write('storepass=' + secrets.token_urlsafe(24) + '\n')
    f.write('alias=jahati\n')
PY
  chmod 600 signing.properties
fi
STOREPASS=$(grep '^storepass=' signing.properties | cut -d= -f2-)
ALIAS=$(grep '^alias=' signing.properties | cut -d= -f2-)

if [ ! -f jahati-release.p12 ]; then
  echo "==> Generating release keystore"
  keytool -genkeypair -keystore jahati-release.p12 -storetype PKCS12 \
    -storepass "$STOREPASS" -keypass "$STOREPASS" -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Jahati,O=defha,C=YE"
  chmod 600 jahati-release.p12
fi

echo "==> Signing"
"$BT/apksigner" sign --ks jahati-release.p12 \
  --ks-pass "pass:$STOREPASS" --key-pass "pass:$STOREPASS" \
  --ks-key-alias "$ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$OUT" build/aligned.apk

"$BT/apksigner" verify --verbose "$OUT"
"$BT/aapt2" dump badging "$OUT" | head -8
echo "Permissions:"
"$BT/aapt2" dump permissions "$OUT"
echo "APK ready: $OUT"
ls -l "$OUT"

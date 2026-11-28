#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
jadx_jar=${JADX_TOOLS_JAR:-/workspace/scratch/easd-diagnosis.9Em4Wy/jadx/lib/jadx-1.5.5-all.jar}
android_jar=${ANDROID_PLATFORM_JAR:-tools/android19.jar}
aapt=${AAPT2_BINARY:-tools/aapt2}
mkdir -p build/{classes,dex} deliverables private
if [[ ! -f private/signing.p12 ]]; then
    [[ -f private/password ]] || { tr -dc a-zA-Z0-9 < /dev/urandom | head -c 32 > private/password || [[ $(wc -c < private/password) -eq 32 ]]; }
    keytool -genkeypair -alias tm-engine-sound -keyalg RSA -keysize 2048 -validity 9125 \
        -dname 'CN=Santa Fe TM Engine Sound, O=Local Build' -storetype PKCS12 \
        -keystore private/signing.p12 -storepass:file private/password
fi
mapfile -t sources < <(find src -name '*.java' -print | sort)
java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -cp "$android_jar" -d build/classes "${sources[@]}"
mapfile -t classes < <(find build/classes -name '*.class' -print | sort)
java -cp "$jadx_jar" com.android.tools.r8.D8 --min-api 19 --no-desugaring \
    --lib "$android_jar" --output build/dex "${classes[@]}"
"$aapt" compile --dir res -o build/resources.zip
rm -f build/unsigned.apk build/signed.apk
"$aapt" link -I "$android_jar" --manifest AndroidManifest.xml -o build/unsigned.apk build/resources.zip
zip -q -j build/unsigned.apk build/dex/classes.dex
java -cp "$jadx_jar" tools/LocalApkSignature.java sign build/unsigned.apk build/signed.apk \
    private/signing.p12 private/password
unzip -tq build/signed.apk
mv -f build/signed.apk deliverables/SantaFe-TM-EngineSound-0.1.0.apk
sha256sum deliverables/SantaFe-TM-EngineSound-0.1.0.apk

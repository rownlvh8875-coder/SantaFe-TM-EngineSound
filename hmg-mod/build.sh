#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"

upstream=${HMGAPI_SOURCE_DIR:-/workspace/scratch/hmgapi-reference}
android=${ANDROID_PLATFORM_JAR:-/workspace/tm-engine-sound/tools/android19.jar}
jadx=${JADX_TOOLS_JAR:-/workspace/scratch/easd-diagnosis.9Em4Wy/jadx/lib/jadx-1.5.5-all.jar}
key=${HMG_MOD_SIGNING_KEY:-"$PWD/../private/santafe-hmg-author.key"}
easd=${EASD_ORIGINAL_APK:-/workspace/nemesis_audit/extracted/app/e-ASD.apk}
dex2jar=${DEX2JAR_SCRIPT:-/workspace/scratch/tm-dex2jar/dex-tools-v2.4/d2j-dex2jar.sh}

mkdir -p build ../deliverables
work=$(mktemp -d "$PWD/build/hmg.XXXXXX")
mkdir -p "$work"/{host,classes,dex,combined,payload,readback,previews}
compiler=(java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options)
"${compiler[@]}" -d "$work/host" "$upstream"/core/runtime/java/hmgapi/engine/*.java tests/InspectMod.java
smali=(java -cp "$jadx" com.android.tools.smali.smali.Main assemble --api 19)
baksmali=(java -cp "$jadx" com.android.tools.smali.baksmali.Main disassemble --api 19)
unzip -p "$easd" classes.dex > "$work/easd.dex"
"${baksmali[@]}" -o "$work/easd-smali" "$work/easd.dex"
python3 prepare-easd.py "$easd" "$work/easd-smali" "$work/core-smali" "$work/e-ASD-1.24.0-sounds.zip"
"${smali[@]}" -o "$work/core.dex" "$work/core-smali"
bash "$dex2jar" -f -o "$work/core-host.jar" "$work/core.dex"
mapfile -t sources < <(find src -name '*.java' -type f | sort)
"${compiler[@]}" -cp "$android:$work/core-host.jar" -d "$work/classes" ../src/kr/tm/enginesound/EngineTone.java "${sources[@]}" \
    "$upstream/core/client/java/hmgapi/client/HmgApi.java"
"${compiler[@]}" -cp "$work/classes" -d "$work/host" \
    tests/kr/tm/enginesound/PlaybackGateTest.java tests/kr/tm/enginesound/GuidanceOutputTest.java
java -cp "$work/host:$work/classes" kr.tm.enginesound.PlaybackGateTest
java -cp "$work/host:$work/classes" kr.tm.enginesound.GuidanceOutputTest
"${compiler[@]}" -cp "$work/classes:$work/core-host.jar:$android" -d "$work/host" \
    tests/android/os/SystemClock.java tests/android/util/Log.java tests/kr/tm/enginesound/OriginalSoundTest.java
java -cp "$work/host:$work/classes:$work/core-host.jar:$android" kr.tm.enginesound.OriginalSoundTest \
    "$work/e-ASD-1.24.0-sounds.zip" "$work/previews"
mapfile -t classes < <(find "$work/classes" -name '*.class' -type f | sort)
java -cp "$jadx" com.android.tools.r8.D8 --min-api 19 --no-desugaring --lib "$android" --output "$work/dex" "${classes[@]}"
"${baksmali[@]}" -o "$work/service-smali" "$work/dex/classes.dex"
"${smali[@]}" -o "$work/combined/classes.dex" "$work/core-smali" "$work/service-smali"
(cd "$work/combined" && zip -q -X "$work/payload/engine-audio.jar" classes.dex)
cp -- mod/mod.json mod/settings.json README.md "$work/payload/"
cp -- "$upstream/LICENSE" "$work/payload/LICENSE-HMG-API"
java -cp "$work/host" hmgapi.engine.InspectMod "$work/payload"

test -f "$key" || java -cp "$work/host" hmgapi.engine.Signing keygen "$key"
java -cp "$work/host" hmgapi.engine.Signing sign "$work/payload" "$key"
version=$(python3 -c 'import json; print(json.load(open("mod/mod.json"))["version"])')
pkg="$work/SantaFe-TM-EngineSound-HMG-$version.zip"
(cd "$work/payload" && find . -type f -printf '%P\n' | LC_ALL=C sort | zip -q -X -D "$pkg" -@)
unzip -tq "$pkg"
unzip -q "$pkg" -d "$work/readback"
java -cp "$work/host" hmgapi.engine.Signing verify "$work/readback"
java -cp "$work/host" hmgapi.engine.InspectMod "$work/readback"
python3 verify-artifact.py "$pkg" "$work/combined/classes.dex"
cp -- "$pkg" "$work/e-ASD-1.24.0-sounds.zip" ../deliverables/
sha256sum "../deliverables/${pkg##*/}"

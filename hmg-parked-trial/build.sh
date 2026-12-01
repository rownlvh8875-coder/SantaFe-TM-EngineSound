#!/usr/bin/env bash
set -euo pipefail
umask 077
: "${HMGAPI_SOURCE_DIR:?Set HMGAPI_SOURCE_DIR to Open-HMG/HMG-API v1.1.0-rc.10}"
: "${ANDROID_PLATFORM_JAR:?Set ANDROID_PLATFORM_JAR to the Android API 19 JAR}"
: "${JADX_TOOLS_JAR:?Set JADX_TOOLS_JAR to jadx-1.5.5-all.jar}"
: "${HMG_MOD_SIGNING_KEY:?Set HMG_MOD_SIGNING_KEY to the HMG-API author key}"

if [[ $# -ne 1 ]]; then
    echo 'Usage: bash build.sh <output directory>' >&2
    exit 2
fi
mkdir -p "$1"
out=$(cd "$1" && pwd)
cd "$(dirname "$0")"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work"/{host,classes,dex,payload,verified,usb/HMGAPI/updates,usb/SantaFeBtTrial}
compiler=(java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -encoding UTF-8)

"${compiler[@]}" -d "$work/host" "$HMGAPI_SOURCE_DIR"/core/runtime/java/hmgapi/engine/*.java tests/InspectTrial.java
"${compiler[@]}" -d "$work/host" src/kr/tm/bttrial/{TrialTone,BtMixRoute}.java tests/kr/tm/bttrial/*.java
java -cp "$work/host" kr.tm.bttrial.TrialToneTest
java -cp "$work/host" kr.tm.bttrial.BtMixRouteTest

"${compiler[@]}" -cp "$ANDROID_PLATFORM_JAR" -d "$work/classes" src/kr/tm/bttrial/*.java \
    "$HMGAPI_SOURCE_DIR/core/client/java/hmgapi/client/HmgApi.java"
mapfile -t classes < <(find "$work/classes" -name '*.class' -type f | LC_ALL=C sort)
java -cp "$JADX_TOOLS_JAR" com.android.tools.r8.D8 --min-api 19 --no-desugaring \
    --lib "$ANDROID_PLATFORM_JAR" --output "$work/dex" "${classes[@]}"
(cd "$work/dex" && zip -q -X "$work/payload/parked-audio.jar" classes.dex)
cp mod/mod.json mod/settings.json README.md "$work/payload/"
cp "$HMGAPI_SOURCE_DIR/LICENSE" "$work/payload/LICENSE-HMG-API"
java -cp "$work/host" hmgapi.engine.Signing sign "$work/payload" "$HMG_MOD_SIGNING_KEY"
version=$(python3 -c 'import json; print(json.load(open("mod/mod.json"))["version"])')
name="SantaFe-TM-BT-Parked-Trial-HMG-$version"
mod="$work/usb/HMGAPI/updates/$name.zip"
(cd "$work/payload" && find . -type f -printf '%P\n' | LC_ALL=C sort | zip -q -X -D "$mod" -@)
unzip -tq "$mod"
unzip -q "$mod" -d "$work/verified"
java -cp "$work/host" hmgapi.engine.Signing verify "$work/verified"
java -cp "$work/host" hmgapi.engine.InspectTrial "$work/verified"
test "$(unzip -Z1 "$work/verified/parked-audio.jar")" = classes.dex
cmp "$work/dex/classes.dex" <(unzip -p "$work/verified/parked-audio.jar" classes.dex)
test "$(unzip -Z1 "$mod" | wc -l)" -eq 7
if unzip -Z1 "$mod" | grep -Ei '\.(apk|sh|tar|7z)$'; then
    exit 1
fi

cp README.md "$work/usb/README-ko.md"
printf '%s\n' '시험 결과 audio-*.txt가 이 폴더에 저장됩니다.' > "$work/usb/SantaFeBtTrial/README-ko.txt"
(cd "$work/usb" && zip -q -X -r "$work/$name-USB.zip" HMGAPI SantaFeBtTrial README-ko.md)
unzip -tq "$work/$name-USB.zip"
cmp "$mod" <(unzip -p "$work/$name-USB.zip" "HMGAPI/updates/$name.zip")
cp "$work/$name-USB.zip" "$out/"
sha256sum "$out/$name-USB.zip"

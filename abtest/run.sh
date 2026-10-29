#!/bin/bash
# エミュレータの中で A/B 試験を走らせ、結果を out/<名前>/ に取り出す
VER=$1; ON=$2; OFF=$3; SEEDS=$4; SCENES=$5; DIV=$6
APK=app-src/app/build/outputs/apk
mkdir -p out/$VER
adb install -r -g $APK/debug/app-debug.apk
adb install -r $APK/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb logcat -s AbTest:I PreviewRenderer:I AndroidRuntime:E TestRunner:* > out/$VER/logcat.txt &
LC=$!
start=$(date +%s)
adb shell am instrument -w -r -e class com.myfilmcamera.abtest.AbTest -e ver $VER -e ispOn $ON -e ispOff $OFF \
  -e seeds $SEEDS -e scenes $SCENES -e frameDiv $DIV com.myfilmcamera.test/androidx.test.runner.AndroidJUnitRunner > out/$VER/instrument.txt 2>&1
echo "elapsed $(( $(date +%s) - start )) s" >> out/$VER/instrument.txt
tail -30 out/$VER/instrument.txt
# 結果の要点を注釈に出す（ログを開かなくても読めるように）
tail -12 out/$VER/instrument.txt | tr '\n' ' ' | cut -c1-900 | sed 's/^/::notice::instrument: /'
echo
grep -E "AbTest|FATAL|Exception|Error" out/$VER/logcat.txt | tail -8 | while IFS= read -r l; do echo "::notice::${l:0:600}"; done
adb pull /sdcard/Android/data/com.myfilmcamera/files/abtest out/$VER/ || true
kill $LC || true
ls -la out/$VER out/$VER/abtest || true
exit 0

#!/bin/bash
# A/B 試験の台を、指定した版のソースに入れる（androidTest と依存関係を足すだけ。アプリのコードは変えない）
set -e
T=$1
H=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$T/app/src/androidTest/java/com/myfilmcamera/abtest"
cp "$H/AbTest.kt" "$T/app/src/androidTest/java/com/myfilmcamera/abtest/"
cat >> "$T/app/build.gradle.kts" <<'G'

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
G

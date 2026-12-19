#!/bin/bash
# scan3d の Android に依存しない Kotlin と tools/scan3d/*.kt を JVM 用にコンパイルする（Harness・MeshTool 用）。
#   tools/scan3d/build.sh [出力先=/tmp/s3d]
# 実行：java -Xmx5g -cp /tmp/s3d:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt <Scan_dir> <out_dir>
set -e
cd "$(dirname "$0")/../.."
L=${GRADLE_LIB:-/opt/gradle-8.14.3/lib}; S=app/src/main/java/com/myfilmcamera/scan3d
CP=$L/kotlin-compiler-embeddable-2.0.21.jar:$L/kotlin-stdlib-2.0.21.jar:$L/kotlin-reflect-2.0.21.jar:$L/trove4j-1.0.20200330.jar:$L/annotations-24.0.1.jar:$L/kotlinx-coroutines-core-jvm-1.6.4.jar
OUT=${1:-/tmp/s3d}; rm -rf "$OUT"
java -cp $CP org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -nowarn -module-name app \
  -cp $L/kotlin-stdlib-2.0.21.jar -d "$OUT" $(grep -L -E "^import (android|org.opencv)" $S/*.kt) tools/scan3d/*.kt

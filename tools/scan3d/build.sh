#!/bin/bash
# scan3d の Android に依存しない Kotlin と tools/scan3d/*.kt を JVM 用にコンパイルする（Harness・MeshTool 用）。
#   tools/scan3d/build.sh [出力先=/tmp/s3d]
# 実行：java -Xmx5g -cp /tmp/s3d:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt <Scan_dir> <out_dir>
set -e
cd "$(dirname "$0")/../.."
L=${GRADLE_LIB:-/opt/gradle-8.14.3/lib}; S=app/src/main/java/com/myfilmcamera/scan3d
CP=$L/kotlin-compiler-embeddable-2.0.21.jar:$L/kotlin-stdlib-2.0.21.jar:$L/kotlin-reflect-2.0.21.jar:$L/trove4j-1.0.20200330.jar:$L/annotations-24.0.1.jar:$L/kotlinx-coroutines-core-jvm-1.6.4.jar
# OpenCV（jar と libopencv_java4.so）：無ければ Maven Central から取る。実行のときは -Djava.library.path=$CV と、クラスパスに $CV/opencv.jar
CV=${OPENCV_DIR:-/home/claude/cv}; if [ ! -e $CV/libopencv_java4.so ]; then mkdir -p $CV; curl -sfL -o $CV/opencv.jar https://repo1.maven.org/maven2/org/openpnp/opencv/4.9.0-0/opencv-4.9.0-0.jar
  (cd $CV && unzip -joq opencv.jar '*linux/x86_64/*.so' && mv libopencv_java490.so libopencv_java4.so); fi
OUT=${1:-/tmp/s3d}; rm -rf "$OUT"
java -cp $CP org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -nowarn -module-name app \
  -cp $L/kotlin-stdlib-2.0.21.jar:$CV/opencv.jar -d "$OUT" $(grep -L -E "^import (android|com.google)" $S/*.kt) tools/scan3d/*.kt

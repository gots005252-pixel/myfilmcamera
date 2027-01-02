#!/bin/bash
# runx.sh <classes> <Scan_dir> <out> [opts]   1 件ずつ順番待ち。OpenCV（/home/claude/cv）つき
[ -z "$Q" ] && Q=1 exec flock /home/claude/.h2 bash $0 "$@"
C=$1; I=$2; O=$3; shift 3; rm -rf $O; mkdir -p $O; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Xmx4500m -Ds3d.width=552 -Djava.library.path=/home/claude/cv "$@" -cp /home/claude/$C:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar:/home/claude/cv/opencv.jar com.myfilmcamera.scan3d.HarnessKt $I $O > $O/log.txt 2> $O/err.txt; touch $O/done

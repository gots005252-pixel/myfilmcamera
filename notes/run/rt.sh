#!/bin/bash
# rt.sh 記録(scan) 元 出力名 設定
cd /home/claude; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; S=$1; F=$2; O=$3; shift 3; rm -rf $O; mkdir -p $O; cp $F/poses.txt $F/floor.txt $F/obs.txt $F/ba.bin $F/intr.txt $O/
java -Dstdout.encoding=UTF-8 -Xmx3500m -Ds3d.width=552 -Ds3d.card=0 "$@" -cp ${K:-k31}:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.RefineToolKt $S $F $O/textured.glb > $O/log.txt 2> $O/err.txt; touch $O/done

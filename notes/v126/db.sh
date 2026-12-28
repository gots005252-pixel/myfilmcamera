#!/bin/bash
# db.sh 記録名 設定…
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; cd /home/claude; n=$1; shift
case $n in A) S="S5/Scan_20261227_173243/ b2 0,0.094,0,0.2 0.030";; AW) S="S5/Scan_20261227_173243/ b2 0,0.164,0,0.34 0.030";; R) S="S4/Scan_20261226_101404/ dR 0,0.40,0,1.07 -0.10";; F) S="S2/Scan_20261223_123932/ dF 0,0.45,0,1.013 0.0";; S) S="S/ pS 0,0.125,0,0.25 0.01";; esac
echo "== $n"; java -Dstdout.encoding=UTF-8 -Xmx5g $JO -cp ${K:-k43}:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.DepthBench $S "$@" 2>&1

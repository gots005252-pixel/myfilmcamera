cd /home/claude; rm -f z*.done
P(){ rm -rf $3; mkdir $3; java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Xmx512m -Ds3d.width=448 -Ds3d.max=60 -cp $1:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt $2 $3 > $3/log.txt 2> $3/err.txt; touch $3/done; }
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
P k51 S5/Scan_20261227_173243/ zA; P k40 S5/Scan_20261227_173243/ oA
P k51 S4/Scan_20261226_101404/ zR; P k40 S4/Scan_20261226_101404/ oR
bash runx.sh k51 S2/Scan_20261223_123932 zF; bash runx.sh k40 S2/Scan_20261223_123932 oF
bash runx.sh k51 S zS; bash runx.sh k40 S oS; bash runx.sh k51 S3/Scan_20261223_225450 zM; bash runx.sh k40 S3/Scan_20261223_225450 oM; touch zz.done

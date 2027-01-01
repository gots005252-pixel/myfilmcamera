# ves.sh classes scan out : 器の探索だけ
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; java -Dstdout.encoding=UTF-8 -Xmx2500m $OPT -cp /home/claude/$1:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.VesselToolKt $2 $3 $4

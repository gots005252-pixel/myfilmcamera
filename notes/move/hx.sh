# hx.sh class out scan opts
L=/opt/gradle/lib; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; c=$1;o=$2;s=$3;shift 3; rm -rf $o;mkdir -p $o
java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Xmx4500m "$@" -cp /home/claude/$c:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt /home/claude/scan-data/$s $o > $o/log.txt 2> $o/err.txt; tail -1 $o/err.txt

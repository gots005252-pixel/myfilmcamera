unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; C=$1; shift; java -Dstdout.encoding=UTF-8 -Xmx3g $OPT -cp /home/claude/$C:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.CylDumpKt "$@"

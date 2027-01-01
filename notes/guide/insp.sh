D=/home/claude/scan-data; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
go(){ n=$1; s=$2; shift 2; mkdir -p /home/claude/i$n; java -Dstdout.encoding=UTF-8 -Xmx5g -Ds3d.width=552 "$@" -Ds3d.dumpin=/home/claude/i$n/d.bin -cp /home/claude/b5:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.InspectToolKt $D/$s /home/claude/i$n > /home/claude/i$n/log.txt 2>/home/claude/i$n/err.txt; echo $n done; }
go A Scan_20261227_173243 -Ds3d.width=448 -Ds3d.max=60
go R Scan_20261226_101404 -Ds3d.width=448 -Ds3d.max=60
go M Scan_20261223_225450
go F Scan_20261223_123932
go S Scan_20261225_222515

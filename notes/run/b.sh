# b.sh 出力先 [場所]
[ -z "$Q" ] && Q=1 exec flock /home/claude/.hc bash $0 "$@"
cd ${2:-/home/claude/myfilmcamera}; export GRADLE_LIB=/opt/gradle-8.14.9/lib; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; tools/scan3d/build.sh ${1:-/home/claude/s3d2} 2>&1 | head -${3:-12}

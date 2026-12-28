cd /home/claude/myfilmcamera; export GRADLE_LIB=/opt/gradle-8.14.9/lib; tools/scan3d/build.sh ${1:-/home/claude/s3d2} 2>&1 | grep -v JAVA_ | head -${2:-12}

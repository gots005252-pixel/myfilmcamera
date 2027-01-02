# t.sh [場所] : 手元の試験（OpenCV つき）
[ -z "$Q" ] && Q=1 exec flock /home/claude/.h2 bash $0 "$@"
cd ${1:-/home/claude/myfilmcamera}; L=/opt/gradle-8.14.9/lib; CV=/home/claude/cv; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; T=$(mktemp -d)
sed -e "s#\$S/\*.kt) tools/scan3d/\*.kt#\$S/*.kt) app/src/test/java/com/myfilmcamera/scan3d/*.kt#" -e "s#:\$CV/opencv.jar -d#:\$CV/opencv.jar:\$L/junit-4.13.2.jar -d#" tools/scan3d/build.sh > tools/scan3d/bt_$$.sh
GRADLE_LIB=$L bash tools/scan3d/bt_$$.sh $T/c 2>&1 | head -20; rm tools/scan3d/bt_$$.sh
K=$(ls app/src/test/java/com/myfilmcamera/scan3d/ | sed 's/\.kt$//;s/^/com.myfilmcamera.scan3d./')
java -Dstdout.encoding=UTF-8 -Xmx3g -Djava.library.path=$CV -cp $T/c:$L/kotlin-stdlib-2.0.21.jar:$CV/opencv.jar:$L/junit-4.13.2.jar:$L/hamcrest-core-1.3.jar org.junit.runner.JUnitCore $K > $T/out 2>&1; grep -aE "^OK|^Tests|^[0-9]+\) |AssertionError|Exception|Error" $T/out | cut -c1-300 | head -20; rm -rf $T

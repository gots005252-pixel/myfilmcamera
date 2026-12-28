cd /home/claude/myfilmcamera; L=/opt/gradle-8.14.9/lib; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
sed -e "s#\$S/\*.kt) tools/scan3d/\*.kt#\$S/*.kt) app/src/test/java/com/myfilmcamera/scan3d/Scan3dTest.kt#" -e "s#-cp \$L/kotlin-stdlib-2.0.21.jar -d#-cp \$L/kotlin-stdlib-2.0.21.jar:\$L/junit-4.13.2.jar -d#" tools/scan3d/build.sh > tools/scan3d/bt.sh
GRADLE_LIB=$L bash tools/scan3d/bt.sh /home/claude/t7 2>&1 | head -20; rm tools/scan3d/bt.sh
java -Dstdout.encoding=UTF-8 -Xmx3g -cp /home/claude/t7:$L/kotlin-stdlib-2.0.21.jar:$L/junit-4.13.2.jar:$L/hamcrest-core-1.3.jar org.junit.runner.JUnitCore com.myfilmcamera.scan3d.Scan3dTest > /home/claude/t7.out 2>&1; grep -aE "^OK|^Tests|^[0-9]+\) |AssertionError|Exception" /home/claude/t7.out | cut -c1-300 | head

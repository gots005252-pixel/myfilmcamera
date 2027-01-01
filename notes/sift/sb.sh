unset JAVA_TOOL_OPTIONS; L=/opt/gradle-8.14.9/lib; C=$1; shift; mkdir -p $C.b
javac -cp $C:$L/kotlin-stdlib-2.0.21.jar -d $C.b /home/claude/bench/SB.java && java -Xmx2g "$@" -cp $C.b:$C:$L/kotlin-stdlib-2.0.21.jar SB ${N:-5}

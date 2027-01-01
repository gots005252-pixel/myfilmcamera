# s.sh <classes> <record> <out> [opts]
C=$1; O=$3; mkdir -p $O; case $2 in S) D=Scan_20261225_222515;; A) D=Scan_20261227_173243;; F) D=Scan_20261223_123932;; R) D=Scan_20261226_101404;; M) D=Scan_20261223_225450;; esac; R=$2; shift 3
java -Xmx3g -Ds3d.texdbg=1 -Ds3d.width=576 "$@" -cp $C:/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt /home/claude/scan-data/$D $O > $O.log 2>&1
grep -E '^plate|^texture|^total' $O.log | cut -c1-210 | tail -22
cd /home/claude/myfilmcamera; python3 -I tools/scan3d/backtest.py /home/claude/scan-data/$D $O 40 --also=/home/claude/o/$R | tail -1

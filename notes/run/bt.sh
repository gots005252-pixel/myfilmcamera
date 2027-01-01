# bt.sh prefix [also-prefix] : 5 件の採点
cd /home/claude; D=scan-data; for x in A:20261227_173243 R:20261226_101404 F:20261223_123932 M:20261223_225450 S:20261225_222515; do k=${x%%:*}; s=Scan_${x##*:}; [ -d $1$k ] || continue; a=; [ -n "$2" ] && a="--also=$2$k"; echo "$k $(grep -h '^total' $1$k/err.txt) $(python3 -I myfilmcamera/tools/scan3d/backtest.py $D/$s $1$k 30 --save $a)"; done

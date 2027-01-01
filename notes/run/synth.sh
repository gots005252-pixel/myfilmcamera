# synth.sh <classes> <out> [opts] : 合成の生け花（正解つき）
cd /home/claude; C=$1; O=$2; shift 2; bash run/runx.sh $C syn/ik /home/claude/$O -Ds3d.width=576 "$@"; tail -1 $O/err.txt; cd syn; python3 notes/plants/ev.py /home/claude/syn/ik /home/claude/$O /home/claude/$O/fig.jpg

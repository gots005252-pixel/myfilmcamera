#!/bin/bash
# q.sh <一覧> : 各行「記録 条件」を順に流す
declare -A D=([S]=Scan_20261225_222515 [A]=Scan_20261227_173243 [M]=Scan_20261223_225450 [R]=Scan_20261226_101404 [F]=Scan_20261223_123932)
while read r m x; do [ -z "$r" ] && continue; O=/home/claude/work/out/$r/$m; [ -e $O/done ] && continue
I=/home/claude/work/in/$r/$m; [[ $m = full || $m = tap* || $m = all90 ]] && I=/home/claude/scan-data/${D[$r]}
W=448; X=90; [ $r = S ] && W=552
bash /home/claude/notes/run/runx.sh k0 $I $O -Ds3d.width=$W -Ds3d.max=$X $x; echo "$(date +%T) $r $m"; done < $1

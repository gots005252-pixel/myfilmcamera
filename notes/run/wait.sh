# wait.sh file...: すべてそろうまで（最大 9.5 分）
for i in $(seq 190); do k=1; for f in "$@"; do [ -f $f ] || k=0; done; [ $k = 1 ] && exit 0; sleep 3; done; echo まだ

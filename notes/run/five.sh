# five.sh classes prefix [記号…] : 5 記録を順に
cd /home/claude; C=$1; P=$2; shift 2
for n in ${@:-S A M F R}; do case $n in
S) bash run/runx.sh $C scan-data/Scan_20261225_222515 /home/claude/$P$n;;
A) bash run/runx.sh $C scan-data/Scan_20261227_173243 /home/claude/$P$n -Ds3d.width=448 -Ds3d.max=60;;
M) bash run/runx.sh $C scan-data/Scan_20261223_225450 /home/claude/$P$n;;
F) bash run/runx.sh $C scan-data/Scan_20261223_123932 /home/claude/$P$n;;
R) bash run/runx.sh $C scan-data/Scan_20261226_101404 /home/claude/$P$n -Ds3d.width=448 -Ds3d.max=60;; esac; done

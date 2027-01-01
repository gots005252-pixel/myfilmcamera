# four.sh classes prefix : A R F S
cd /home/claude; D=scan-data
bash run/runx.sh $1 $D/Scan_20261227_173243 /home/claude/$2A -Ds3d.width=448 -Ds3d.max=60
bash run/runx.sh $1 $D/Scan_20261225_222515 /home/claude/$2S
bash run/runx.sh $1 $D/Scan_20261226_101404 /home/claude/$2R -Ds3d.width=448 -Ds3d.max=60
bash run/runx.sh $1 $D/Scan_20261223_123932 /home/claude/$2F

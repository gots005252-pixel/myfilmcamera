# real.sh classes prefix
cd /home/claude/run; D=/home/claude/scan-data
bash runx.sh $1 $D/Scan_20261227_173243 /home/claude/$2A -Ds3d.width=448 -Ds3d.max=60
bash runx.sh $1 $D/Scan_20261226_101404 /home/claude/$2R -Ds3d.width=448 -Ds3d.max=60
bash runx.sh $1 $D/Scan_20261223_123932 /home/claude/$2F
bash runx.sh $1 $D/Scan_20261223_225450 /home/claude/$2M
bash runx.sh $1 $D/Scan_20261225_222515 /home/claude/$2S
touch /home/claude/$2.done

# cmpr.sh 前 後 : 出力 8 ファイルがバイト単位で同じか
cd /home/claude; for f in poses.txt srcposes.txt obs.txt ba.bin floor.txt model.glb textured.glb atlas.png; do cmp -s $1/$f $2/$f && echo -n "同 " || echo -n "違:$f "; done; echo

#!/bin/bash
# 追従の試験：時刻・向き・大きさが無作為な 40 通りの跳び。track_sweep.sh <Scan（ずれのない記録）> <Scan（正解の姿勢）>
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
python3 - <<'P' > /tmp/cases
import random;random.seed(7)
for i in range(40):
  m=random.choice([30,60,120,200]);import math
  a=random.random()*6.28;b=random.uniform(-.8,.8);v=(m*math.cos(b)*math.cos(a),m*math.sin(b),m*math.cos(b)*math.sin(a))
  print('%s:%.0f:%.0f,%.0f,%.0f:%.1f'%(random.choice(['step','jump']),random.uniform(25,370),*v,random.uniform(-5,5)))
P
while read c; do python3 -I "$(dirname "$0")"/track_feats.py "$1" "$2" /tmp/sw $c; echo "$c $(java -Dstdout.encoding=UTF-8 -cp /tmp/s3d:/opt/gradle-8.14.3/lib/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.TrackToolKt /tmp/sw | grep 確認済み | tr '\n' ' ' | sed 's/  */ /g;s/地図.*//')"; done < /tmp/cases

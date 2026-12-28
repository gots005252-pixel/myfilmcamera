#!/bin/bash
# all.sh classes 接頭辞 : 5 記録を通しで
cd /home/claude; K=$1; P=$2; shift 2
for r in ${RS:-F S A R M}; do case $r in F) S=S2/Scan_20261223_123932; o="";; S) S=S; o="";; A) S=S5/Scan_20261227_173243; o="-Ds3d.width=448 -Ds3d.max=60";; R) S=S4/Scan_20261226_101404; o="-Ds3d.width=448 -Ds3d.max=60";; M) S=S3/Scan_20261223_225450; o="";; esac; bash runx.sh $K $S $P$r $o "$@"; done; touch $P.done

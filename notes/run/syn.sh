# syn.sh : 合成の要点だけ
grep -h "total\|2mm\|すき間" $1 | sed 's/（点.*//;s/部分.*//' 

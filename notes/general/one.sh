# one.sh 記録 出力 枚数 回数
n=$(basename $2); D=$(realpath $1); O=$(realpath $2)
(cd lp; bash ../r.sh real.py $D $O $3 2) > loop_$n.log 2>&1
INIT=loop_$n.npz bash r.sh fit.py $D $O L_$n $3 $4 > fitL_$n.log 2>&1
bash r.sh diff.py $D $O L_$n.npz $3 .003,.3 > diffL_$n.log 2>&1

# 使い方：all.sh <scan> <harness の出力>。Harness 済みの記録から、房・松葉・枝まで（この PC の 2 コアで約 20 分）
set -e; T=$(basename $1); H="$1 $2 60"
python3 zs.py $H; python3 tree.py $H; python3 grow.py $H; python3 pad0.py $H; python3 seed.py $T; python3 fit2.py pad_$T.pkl g_$T.npz 700 36 400; python3 twig.py $H

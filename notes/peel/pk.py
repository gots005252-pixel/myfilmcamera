# 部分ごとの採点： pk.py <scan> <出力>… （同じ姿勢の出力どうし）
import sys;sys.argv=['x',sys.argv[1],sys.argv[2],sys.argv[2],'1']+sys.argv[2:]
A_=sys.argv[5:];sys.argv=sys.argv[:5]
from sp import *
for a_ in A_: rep(a_.split("/")[-1],mesh(a_ if a_.endswith(".glb") else a_+'/model.glb')[0])

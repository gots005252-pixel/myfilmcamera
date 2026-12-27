import sys,glob,numpy as np;sys.path.insert(0,'/home/claude')
from bias import run
for v in ['now','c1_0_3','c1_40_3','c1_80_3','c1_40_2','c3_0_3','c3_40_3','c3_80_3','c6_40_3','c6_40_2']:
    try: r=run(np.loadtxt('tS2/%s/box.txt'%v),'tS2/'+v,quiet=True); m=np.array([x[3] for x in r]); print('%-8s 中央 %.2f 9割 %.2f 最大 %.1f mm 3mm超 %d/%d'%(v,np.median(m),np.quantile(m,.9),m.max(),(m>3).sum(),len(m)))
    except Exception as e: print(v,'失敗',e)

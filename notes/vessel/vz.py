import sys;src=open('/home/claude/team/notes/plants/ev.py').read();a=sys.argv
def go(O):
    sys.argv=['', '/home/claude/syn/ik',O,'/tmp/q.png'];g={};exec(src[:src.index("fx=K[0];cams")],g);return g
import numpy as np
from scipy.spatial import cKDTree as KT
G=[go(x) for x in a[1:]];T=G[0]['T'];rng=np.random.default_rng(1)
for c in G[0]['cl']:
    X,N,_=G[0]['samp'](T[c+'|V'],T[c+'|T'],40000);r=np.hypot(X[:,0],X[:,2]);h=X[:,1];D=[g['tm'].query(X)[0]*1e3 for g in G]
    if c=='器': z={'外壁':(h>.002)&(h<.046)&(N[:,1]<.5)&(r>.045)&((X*N)[:,[0,2]].sum(1)>0),'縁の上':(h>.0495)&(r>.0595),'内壁':(h<.0495)&(h>.0325)&((X*N)[:,[0,2]].sum(1)<0),'内底':(h>.027)&(h<.0325)&(N[:,1]>.5)}; z['内壁']|=(h<.0495)&(h>.0325)&(np.abs(r-np.interp(h,[.032,.05],[.054,.06]))<1e-3)
    else: z={'口より上15mm':(h>.05)&(h<.065),'口より下':h<=.05,'上':h>=.065}
    for k,m in z.items(): print(c,k,m.sum(),' '.join('2mm %.0f%% 中央%.1f |'%(100*(d[m]<2).mean(),np.median(d[m])) for d in D))

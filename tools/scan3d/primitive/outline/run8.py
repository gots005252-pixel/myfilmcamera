import sys,numpy as np,json,itertools;sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
from shapes2 import *
exec('def oct2'+open('run7.py').read().split('def oct2')[1].split('best=None')[0])
exec('def trap4'+open('run7.py').read().split('def trap4')[1].split('bt=None')[0])
out=json.load(open('fit7.json'))
# 八角形：上の縁 yt を 3〜10 mm に縛る
def oct2b(p):q=np.array(p,float);q[1]=np.clip(q[1],3,10);q[2]=np.clip(q[2],106,118);q[3]=np.clip(q[3],49,56);return oct2(q)
best=None
for ct,cb in ((8,20),(5,20),(10,18)):
    for h0 in (0,2,4):
        x=fit('八角形',oct2b,[67.5,5.5,113.8,53.6,ct,cb],h0)
        if best is None or x['cost']<best['cost']:best=x
p=np.array(best['p']);p[1]=np.clip(p[1],3,10);p[2]=np.clip(p[2],106,118);p[3]=np.clip(p[3],49,56);best['p']=p.round(2).tolist()
out['octagon']=best;print('OCT',best['p'],best['h'],best['cost'],best['odd'],flush=True)
# 台形：格子で探してから細かく
def trapb(p):q=np.array(p,float);q[1]=max(q[1],q[0]+6);q[2]=max(q[2],6);q[3]=max(q[3],6);return trap4(q)
G=[]
for d1,d2,w1,w2,h in itertools.product((44,47,50),(57,60,63,66),(10,15,20,26),(10,15,20,26),(0,2.5,5)):
    G.append((cost(trap4([d1,d2,w1,w2,0]),h),d1,d2,w1,w2,h))
G.sort();print('grid top3',[tuple(round(v,2) for v in g) for g in G[:3]],flush=True)
bt=None
for g in G[:3]:
    x=fit('台形 4',trapb,list(g[1:5])+[0.5],g[5])
    if bt is None or x['cost']<bt['cost']:bt=x
q=np.array(bt['p']);q[1]=max(q[1],q[0]+6);bt['p']=q.round(2).tolist()
out['trapezoids']=bt;print('TRAP',bt['p'],bt['h'],bt['cost'],bt['odd'],bt['h_profile'],flush=True)
json.dump(out,open('fit7.json','w'),ensure_ascii=False,indent=0)

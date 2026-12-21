import sys,numpy as np,json;sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
exec(open('run3.py').read().split('out={}')[0].split('from pfit import *')[1])
out=json.load(open('fit3.json'))
best=None
for c in (10,14,18,22):
    for w in (100,106):
        x=fit(f'金具 八角形 c{c} w{w}',octa,[68,60,w,w,c,1],1)
        if best is None or x['cost']<best['cost']:best=x
out['octagon']=best;print('OCT',best['p'],best['h'],best['cost'],best['odd'],flush=True)
for s in out['screws']:
    hd=s['head'];cx,cy=hd['p'][:2]
    hb=None
    for th in (5,25,45):
        for dh in (-2,-4):
            x=fit('六角穴 '+s['name'],lambda p:hexa([cx,cy,p[0],p[1]]),[1.3,th],hd['h']+dh)
            if hb is None or x['cost']<hb['cost']:hb=x
    s['hexsocket']=hb;print('HEX',s['name'],'s',hb['p'][0],'th',hb['p'][1],'h',hb['h'],'(頭',hd['h'],')',hb['cost'],hb['odd'],flush=True)
json.dump(out,open('fit3.json','w'),ensure_ascii=False,indent=0)

# 楕円と円の比較（輪）、八角形（上下の切りを別に）、ねじまわりの台形 4 つ（軸まわり 90° ごとの同じ形）
import sys,numpy as np,json;sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
exec(open('run3.py').read().split('out={}')[0].split('from pfit import *')[1])
F=json.load(open('fit3.json'));AX=np.array([67.74,60.35])
def ellipse(p,N=160):
    cx,cy,a,b,th=p[:5];t=np.linspace(0,2*np.pi,N,endpoint=False);T=np.radians(th)
    x=a*np.cos(t);y=b*np.sin(t);return np.c_[cx+x*np.cos(T)-y*np.sin(T),cy+x*np.sin(T)+y*np.cos(T)]
out={'rings_ellipse':[]}
for r in F['rings']:
    if r['cost']>=0.55:continue
    cx,cy,R=r['p'];e=fit(f"楕円 r{R:.1f}",ellipse,[cx,cy,R*1.02,R*0.98,10],r['h'])
    out['rings_ellipse'].append(dict(circle=r,ellipse=e));print('ELL',round(R,2),'circle',r['cost'],r['odd'],'| ellipse a,b',e['p'][2:4],'th',e['p'][4],'h',e['h'],e['cost'],e['odd'],flush=True)
def oct2(p,N=240):  # 左右対称、上の切り ct・下の切り cb を別に
    cx,yt,yb,hw,ct,cb=p[:6];ct=np.clip(ct,0.5,hw-1);cb=np.clip(cb,0.5,hw-1)
    return poly([[cx+hw-ct,yt],[cx+hw,yt+ct],[cx+hw,yb-cb],[cx+hw-cb,yb],[cx-hw+cb,yb],[cx-hw,yb-cb],[cx-hw,yt+ct],[cx-hw+ct,yt]],N)
best=None
for ct,cb in ((8,20),(12,20),(8,15)):
    x=fit(f'八角形 ct{ct} cb{cb}',oct2,[67.5,5.0,113.85,53.6,ct,cb],2)
    if best is None or x['cost']<best['cost']:best=x
out['octagon']=best;print('OCT',best['p'],best['h'],best['cost'],best['odd'],flush=True)
def trap4(p,N=40):  # 軸から対角線方向に d1〜d2、幅 w1（内）・w2（外）の台形を 4 隅に
    d1,d2,w1,w2,rot=p[:5];pts=[]
    for k in range(4):
        a=np.radians(45+90*k+rot);u=np.array([np.cos(a),np.sin(a)]);v=np.array([-u[1],u[0]])
        V=[AX+u*d1-v*w1/2,AX+u*d2-v*w2/2,AX+u*d2+v*w2/2,AX+u*d1+v*w1/2]
        pts.append(poly(V,N))
    return np.vstack(pts)
bt=None
for d1,d2,w1,w2 in ((47,60,30,14),(45,58,36,16),(48,62,26,12)):
    x=fit(f'台形 4',trap4,[d1,d2,w1,w2,0.5],2)
    if bt is None or x['cost']<bt['cost']:bt=x
out['trapezoids']=bt;print('TRAP',bt['p'],bt['h'],bt['cost'],bt['odd'],flush=True)
json.dump(out,open('fit7.json','w'),ensure_ascii=False,indent=0)

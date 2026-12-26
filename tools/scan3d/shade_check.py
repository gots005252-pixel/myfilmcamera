# 陰影による円柱と角の見分けの試験（円柱の試作 cyl.py・cyl_check.py の結果 cyl.pkl を使う。パスは /home/claude 直書き）
import numpy as np,cv2,pickle,os
res,ss=pickle.load(open('w/shade.pkl','rb')); rng=np.random.default_rng(0)
def dom(x,y,tol=8):
    """比 b を −0.5〜1.5 で掃いて、±tol° に入る写真の数"""
    bs=np.arange(-.5,1.51,.05); o=[]
    for b in bs: q=y-b*x; o.append(max((np.abs(q-c)<tol).sum() for c in q))
    return bs,np.array(o)
for zi,rows in enumerate(res):
    for sg in(1,-1):
        a=np.array([q[1:5] for q in rows if q[3]==sg]); 
        if len(a)<15: continue
        x=a[:,0]%360; x=np.where(x>270,x-360,x); y=(a[:,1]-x+180)%360-180+x; bs,o=dom(x,y); k=o.argmax()
        # 偶然：見えている面の上での位置（φ−ψ）を写真の間で入れ替える
        nul=[dom(x,x+rng.permutation(y-x))[1].max() for _ in range(200)]
        print('手すり%d 符号%+d n=%d 最良の比 %.2f 一致 %d | 比0(固定の稜) %d 比0.5 %d 比1(光の縞が視線について動く) %d | 入れ替え 95%% %d'%(zi,sg,len(a),bs[k],o[k],o[10],o[20],o[30],np.quantile(nul,.95)))
# スピーカーの縦の角：0/1 = 前（丸み約 10 mm）・後ろ（尖り）
d='tnear/'; L=[l.split() for l in open(d+'poses.txt')]; K=[float(x) for x in L[-1][1:]]; P={p[0]:(np.array(p[1:10],float).reshape(3,3),np.array(p[10:13],float)) for p in L[:-1]}
def proj(R,C,X): q=(X-C)@R; x=q[:,0]/q[:,2]; y=q[:,1]/q[:,2]; r=x*x+y*y; g=1+K[4]*r+K[5]*r*r; return np.stack([K[0]*x*g+K[2],K[1]*y*g+K[3]],1)
B=np.loadtxt(d+'box.txt'); mid=B.mean(0); lo=B[:,1].min(); hi=B[:,1].max(); bot=B[B[:,1]<(lo+hi)/2]; 
ang=np.arctan2(bot[:,0]-mid[0],bot[:,2]-mid[2]); quad=np.floor(((np.degrees(ang)%360)))//90
import itertools
cl=[]; 
for p in bot:
    for c in cl:
        if np.linalg.norm(c[0]-p)<.02: c.append(p); break
    else: cl.append([p])
for c in cl:
    c=np.array(c); round_=len(c)>2; m=c.mean(0)
    # 角の頂点（丸みなしの交点）：弧の端 2 点から
    if round_: o=c.mean(0)-mid; o[1]=0
    n=m-mid; n[1]=0; n/=np.linalg.norm(n); X0=m.copy(); W=[]
    for nm,(R,C) in P.items():
        v=C-m; v[1]=0; D=np.linalg.norm(v); v/=D
        if v@n<.93: continue        # 両方の面がほぼ等しく見える向き
        t=np.cross([0,1,0],v); s=np.arange(-.022,.0221,.0005); ys=np.linspace(lo+.3*(hi-lo),lo+.7*(hi-lo),80)
        X=np.array([[m[0]+a*t[0],y,m[2]+a*t[2]] for a in s for y in ys]); u=proj(R,C,X)
        if (u<5).any() or (u[:,0]>1270).any() or (u[:,1]>710).any(): continue
        g=cv2.cvtColor(cv2.imread('S/'+nm),6).astype(np.float32); f=g.shape[1]/1280; u=((u+.5)*f-.5).reshape(len(s),-1,2).astype(np.float32); q=np.median(cv2.remap(g,u[...,0],u[...,1],1),1); q=np.log(q+4); tv=np.abs(np.diff(q)); step=abs(q[-12:].mean()-q[:12].mean())
        kk=4; conc=np.convolve(tv,np.ones(kk),'valid').max()/tv.sum(); W.append((conc,step,float(np.hypot(*(u[-1]-u[0]).mean(0))/44)))
    if W: W=np.array(W); print('スピーカーの角','丸み10mm' if round_ else '尖り','写真',len(W),'2 mm に集まる変化の割合 中央 %.2f (%.2f〜%.2f) 面の明るさの差 %.2f px/mm %.1f'%(np.median(W[:,0]),*np.quantile(W[:,0],[.25,.75]),np.median(W[:,1]),np.median(W[:,2])))
# 図：見る向きの順に並べた断面（横＝表面の向き φ）
out=[]
for zi,rows in enumerate(res):
    rows=sorted(rows,key=lambda q:(q[1]%360 if q[1]%360<270 else q[1]%360-360)); im=np.zeros((len(rows)*8,len(ss)*4),np.uint8)
    for j,q in enumerate(rows): p=q[8]; k=np.abs(ss)<1; a,b=np.quantile(p[k],[.03,.97]); im[j*8:j*8+8]=np.repeat(np.clip((p-a)/(b-a)*255,0,255).astype(np.uint8),4)
    out.append(cv2.resize(im,(436,460)))
cv2.imwrite('w/sh.jpg',np.hstack(out))

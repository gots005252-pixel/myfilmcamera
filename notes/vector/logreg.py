# 丸太の展開図から、苔・ウロを閉じた曲線で囲った部品にする
import sys;sys.path.insert(0,'/home/claude/vec');import pickle,numpy as np,cv2;from relief import *;from prim import *
Q=pickle.load(open('/home/claude/vec/log6.pkl','rb'));o,p,R,L,t,cp,fl=(Q[k] for k in('o','p','R','L','t','cp','fl'))
P=R.pos();H=R.h();U,V=H.shape;low=P[...,1].mean(0).argmin();rl=lambda a:np.roll(a,-low,1) # 継ぎ目を底（机に当たる側）へ
P,H,L,t,N=map(rl,(P,H,L,t,R.N));seen=t>.3;du=np.linalg.norm(np.diff(P,axis=0),axis=2).mean()*1e3;dv=np.linalg.norm(np.diff(P,axis=1),axis=2).mean()*1e3;print('格子の目 %.1f×%.1f mm'%(du,dv),'写真に写った %.0f%%'%(100*seen.mean()))
moss=np.where(seen,L[...,2],0.).astype(np.float32);moss=cv2.GaussianBlur(moss,(0,0),1.5)
hb=cv2.GaussianBlur(H.astype(np.float32),(0,0),14);dd=cv2.GaussianBlur((H-hb).astype(np.float32),(0,0),2.)*1e3;print('くぼみの深さ mm',np.percentile(dd[seen],[0,.5,1,2,5,50]).round(1))
def reg(F,thr,amin): # F>thr の島 → 周期スプラインの囲み
    m=regions((np.clip(F/thr*.5,0,1)),closed=False,minarea=amin,smooth=1.,tol=.8);return m
M_=reg(moss,.5,120);W_=reg(np.where(seen,-dd,0),2.6,40)
for n,a in(('苔',M_),('くぼみ',W_)): print(n,len(a),[(r['uv'].mean(0).round().tolist(),round(r['area']*du*dv),r['n'],'穴' if r['hole'] else '') for r in a])
im=np.repeat(np.clip(128+dd*14,0,255).astype(np.uint8)[...,None],3,2);im=cv2.resize(im,None,fx=5,fy=5);im2=cv2.resize((np.clip(L[...,[3,2,1]],0,1)*255).astype(np.uint8),None,fx=5,fy=5)
for a,cl in((M_,(60,220,60)),(W_,(60,60,255))):
    for r in a:
        for q in(im,im2): cv2.polylines(q,[(r['uv'][:,::-1]*5).round().astype(int)],True,cl,2,cv2.LINE_AA)
cv2.imwrite('/home/claude/vec/reg.png',np.hstack([im,im2])[::2,::2])

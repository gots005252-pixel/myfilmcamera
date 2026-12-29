from common import *;from sweep import *;from prim import *;from relief import *;from surf import volume;import time
sp=setup('log');vw=sp.vw;o,p,X,N,fl,cp=pickle.load(open('/home/claude/vec/log4.pkl','rb'));S=pickle.load(open('/home/claude/vec/log_S.pkl','rb'));t0=time.time()
o.setu(np.linspace(0,1,170),np.arange(220)/220*2*np.pi);B=o.eval(p);NB=o.normals(B);R=Relief(B,NB,72,92)
def rp(k,P,n):
    y=P[...,1]>fl+.012;T=P[y];d,j=sp.tt.query(sp.f(T));d*=1e3;c=sp.TC[j];print(k,'中央 %.2f 9割 %.2f 2mm以内 %.0f%%｜'%(np.median(d),np.percentile(d,90),100*(d<2).mean())+' '.join('%s %.2f/%.1f'%(a,np.median(d[c==i]),np.percentile(d[c==i],90)) for i,a in enumerate(sp.cl) if (c==i).sum()>30),'係数 %d'%n,flush=True)
rp('土台だけ',B,len(p));k=np.abs((N@nz(o.axis(p)[-1]-o.axis(p)[0])))<.93;h,w=from_surface(R,X[k],N[k]);R.solve(h,w+1e-6,.004);rp('＋起伏（深度から）',R.pos(),len(p)+len(R.c));refine(vw,R,range(60),None,.003,volume,rounds=((.004,.0012,.03),(.002,.0009,.012),(.0012,.0009,.008)),log=1);rp('＋起伏（写真で調整）',R.pos(),len(p)+len(R.c));print(time.time()-t0)
L,t=label(vw,R,S,4,.003);pickle.dump(dict(o=o,p=p,R=R,L=L,t=t,cp=cp,fl=fl),open('/home/claude/vec/log6.pkl','wb'))
H=R.h();cv2.imwrite('/home/claude/vec/h.png',np.hstack([cv2.applyColorMap(np.clip(128+H*1e3*8,0,255).astype(np.uint8),2),(np.clip(L[...,[3,2,1]],0,1)*255).astype(np.uint8)])[::-1])

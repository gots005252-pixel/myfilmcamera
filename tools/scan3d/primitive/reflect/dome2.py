# 光源の向き L を未知として、ハイライトに要る法線の傾きが位置に比例する（球冠 1/R）かを当てはめる
import numpy as np,json
from scipy.optimize import minimize
q=[x for x in json.load(open('hl2.json')) if x['f']=='w1']
z=np.load('st2_w1.npz');o,ea,eb,n=z['o'],z['ea'],z['eb'],z['n'];W,H=np.linalg.norm(ea)*1000,np.linalg.norm(eb)*1000
e1=ea/np.linalg.norm(ea);e2=eb/np.linalg.norm(eb)
gc=np.array([67.5,64.0,46.0])
sel=[x for x in q if np.hypot(x['uvf'][0]-gc[0],x['uvf'][1]-gc[1])<gc[2]-6]
U=np.array([x['uvf'] for x in sel]);D=np.array([(np.array(x['x'])-np.array(x['c']))/np.linalg.norm(np.array(x['x'])-np.array(x['c'])) for x in sel]);K=np.array([x['k'] for x in sel])
def fit(Lang,idx,ret=False):
    el,az=Lang;L=np.array([np.cos(el)*np.sin(az),np.sin(el),np.cos(el)*np.cos(az)])
    N=L[None]-D[idx];N/=np.linalg.norm(N,axis=1)[:,None]
    if (N@n<0).mean()>0.5:N=-N
    tx=N@e1/(N@n);ty=N@e2/(N@n)  # 傾き（tan）
    # tx = (u-u0)/R , ty=(v-v0)/R  （mm と m の換算：位置 mm/1000）
    u=U[idx,0]/1000;v=U[idx,1]/1000
    A=np.zeros((2*len(idx),3));b=np.r_[tx,ty]
    A[:len(idx),0]=u;A[:len(idx),1]=-1;A[len(idx):,0]=v;A[len(idx):,2]=-1
    # 未知：k=1/R, k*u0, k*v0
    sol,*_=np.linalg.lstsq(A,b,rcond=None);r=A@sol-b;e=np.median(np.abs(r))
    if ret:return sol,r,L
    return e
best=None
for el in np.radians(np.arange(-80,81,10)):
    for az in np.radians(np.arange(-180,180,15)):
        r=minimize(fit,[el,az],args=(np.arange(len(sel)),),method='Nelder-Mead')
        if best is None or r.fun<best.fun:best=r
sol,res,L=fit(best.x,np.arange(len(sel)),True);k=sol[0]
print('n',len(sel),'L(world)',L.round(2),'1/R',k.round(2),'R mm %.0f'%(1000/k),'center mm',(sol[1:]/k*1000).round(1),'resid med tan %.3f (%.1f°)'%(np.median(np.abs(res)),np.degrees(np.arctan(np.median(np.abs(res))))))
print('face normal world',n.round(2))
# 平らなら（k=0）の残差：同じ L で
idx=np.arange(len(sel))
def fitflat(Lang):
    el,az=Lang;L=np.array([np.cos(el)*np.sin(az),np.sin(el),np.cos(el)*np.cos(az)]);N=L[None]-D;N/=np.linalg.norm(N,axis=1)[:,None]
    if (N@n<0).mean()>0.5:N=-N
    tx=N@e1/(N@n);ty=N@e2/(N@n);return np.median(np.abs(np.r_[tx-np.median(tx),ty-np.median(ty)]))
bf=min((minimize(fitflat,[el,az],method='Nelder-Mead') for el in np.radians(np.arange(-80,81,20)) for az in np.radians(np.arange(-180,180,30))),key=lambda r:r.fun)
print('flat resid med tan %.3f (%.1f°)'%(bf.fun,np.degrees(np.arctan(bf.fun))))
# 偶数／奇数の視点で分けて安定か
for nm,m in (('even',K%2==0),('odd',K%2==1)):
    ii=np.where(m)[0];bb=min((minimize(fit,[el,az],args=(ii,),method='Nelder-Mead') for el in np.radians(np.arange(-80,81,20)) for az in np.radians(np.arange(-180,180,30))),key=lambda r:r.fun)
    s,_,Lh=fit(bb.x,ii,True);print(nm,len(ii),'R mm %.0f'%(1000/s[0]),'center',(s[1:]/s[0]*1000).round(1),'L',Lh.round(2))
c=sol[1:]/k*1000;rr=np.hypot(U[:,0]-c[0],U[:,1]-c[1]);print('blob radius from center mm p10/50/90',np.percentile(rr,[10,50,90]).round(1))
for lo,hi in [(0,12),(12,25),(25,40)]:
    m=(rr>=lo)&(rr<hi)
    if m.sum()>8:
        ii=np.where(m)[0];bb=min((minimize(fit,[el,az],args=(ii,),method='Nelder-Mead') for el in np.radians(np.arange(-80,81,20)) for az in np.radians(np.arange(-180,180,30))),key=lambda r:r.fun)
        s,_,Lh=fit(bb.x,ii,True);print('ring',lo,hi,'n',m.sum(),'R mm %.0f'%(1000/s[0]),'L',Lh.round(2),'resid %.3f'%bb.fun)

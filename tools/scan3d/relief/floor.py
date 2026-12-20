import sys; sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d/relief')
exec(open('/home/claude/ana/pairs.py').read().split("ks,c=pick_pairs")[0].replace("pts=grid(n,d,x0,x1,y0,y1,res)",""))
import pickle
fy=float(open('/home/claude/hH1/floor.txt').read().split()[0])
R0=pickle.load(open('/home/claude/ana/pairs_front.pkl','rb'))['pairs']
res=.002; xs=np.arange(-.30,.26,res); zs=np.arange(-.30,.30,res); X,Zg=np.meshgrid(xs,zs)
pts=np.stack([X,np.full_like(X,fy),Zg],-1); nf=np.array([0,1.,0])
foot=(np.abs(X+0.02)<.12)&(np.abs(Zg)<.11)   # 物の周り（おおよそ）は除く
hs=np.arange(-20,21)
for p in R0:
    a,b=p['a'],p['b']; cost=np.full((len(hs),)+pts.shape[:2],-1,np.float32)
    for i,h in enumerate(hs):
        q=pts+h*1e-3*nf; r,okr=warpc(a,q); g,okg=warpc(b,q)
        mr=bf(r); vr=bf(r*r)-mr*mr; mg=bf(g); vg=bf(g*g)-mg*mg; cv=bf(r*g)-mr*mg
        cost[i]=np.where(okr&okg&(vr>4)&(vg>4)&~foot,cv/np.sqrt(np.maximum(vr*vg,1e-3)),-1)
    best=cost.argmax(0); cf=cost.max(0); H=np.where((cf>.6)&(best>0)&(best<len(hs)-1),hs[best],np.nan)
    m=np.isfinite(H)
    if m.sum()<300: print(p['a'][-8:-4],p['b'][-8:-4],'floor n/a'); continue
    A=np.c_[np.ones(m.sum()),X[m]*10,Zg[m]*10]; co,*_=np.linalg.lstsq(A,H[m],rcond=None)
    _,_,zc=proj(a,pts[m].reshape(-1,1,3)); zz=np.median(zc); sens=fx_=Kmat(kk,W)[0][0,0]*p['B']/zz**2*1e-3
    print('%s-%s 床：ずれ %+.2f mm 傾き %.2f mm/100mm (%.2f px, 距離 %.2f m, 測れた升 %d)'%(p['a'][-8:-4],p['b'][-8:-4],co[0],np.hypot(co[1],co[2]),co[0]*sens,zz,m.sum()),flush=True)

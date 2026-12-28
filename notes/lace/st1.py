# 1) レースの面：細かい模様の一致
hp=lambda a:(lambda l:G(l,.7)-G(l,3.5))(np.log(np.nan_to_num(a).mean(2).clip(0)+.02));h={i:hp(I[i]) for i in N};use=near[1:17];best=np.full((H,W),-9.);Dl=np.ones((H,W),np.float32)*1.02;n0=box(h[Rf]**2,17)
for d in np.arange(.93,1.12,.002):
    D=np.full((H,W),d,np.float32);c=0;k=0
    for i in use: u,v=to(D,i);a=np.nan_to_num(rm(h[i],u,v));c=c+box(a*h[Rf],17)/np.sqrt((box(a*a,17)+1e-4)*(n0+1e-4))
    t=c>best;best[t]=c[t];Dl[t]=d
best/=len(use);cf=np.clip(best-.25,0,1).astype(np.float32);Dl=cv2.medianBlur(Dl,5);w=cf**2+1e-5;Dl=(G(Dl*w,9)/G(w,9)).astype(np.float32);net=G((h[Rf]**2).astype(np.float32),8)**.5
cov=(G(cf,8)>.12);say('レースの面 一致 中央 %.2f'%np.median(best),'覆う割合 %.2f'%cov.mean())
Xl=(ray0*Dl[...,None])@R[Rf].T+T[Rf]
# レースの右端：一致の有る列の終わり
col=cov[100:-100].mean(0);edge=int(np.nonzero(col>.5)[0].max());cov=np.zeros((H,W),bool);cov[:,:edge+1]=True;xe=np.median(Xl[200:-200,edge,0]);say('カーテンの端 x=%.3f m（正解 0.500）'%xe)
# 1b) レースの下絵：レースの面にそろえて重ねると、動く外景はぼけ、レースだけが残る
_f=lambda x,y:.018*np.sin(2*np.pi*x/.17+.5*y)+.007*np.sin(2*np.pi*x/.071+1.3*y+1);k_=cov&(np.abs(Xl[...,0])<.95)&(np.abs(Xl[...,1])<.65);say('レースの奥行きの誤差（正解と比べて）中央 %.1f mm'%(1000*np.median(np.abs(Xl[...,2]-_f(Xl[...,0],Xl[...,1]))[k_])))
A={};uvl={}
for i in N: uvl[i]=to(Dl,i);A[i]=rm(I[i],*uvl[i],2)
def base(): return np.concatenate([np.nanmedian(np.stack([A[i][y:y+60] for i in N]),0) for y in range(0,H,60)]).astype(np.float32)
M=np.nan_to_num(base());M[~cov]=0
# 位置の微調整：各写真のレースが下絵と合うよう画素で平行移動
for i in N:
    if i==Rf: continue
    a=hp(np.nan_to_num(A[i]));b=hp(M);k=cov&np.isfinite(A[i][...,0]);a=np.where(k,a,0).astype(np.float32);b=np.where(k,b,0).astype(np.float32);bs=(-9,)
    for dx in np.arange(-1.5,1.51,.25):
        for dy in np.arange(-1.5,1.51,.25): w_=cv2.warpAffine(a[::1,::1],np.float32([[1,0,-dx],[0,1,-dy]]),(W,H));c=float((w_*b).sum()/np.sqrt((w_*w_).sum()+1e-6));bs=max(bs,(c,dx,dy))
    sh=bs[1:];T[i]=T[i]-(R[i]@np.array([sh[0],sh[1],0]))*1.02/f*1.0;uvl[i]=to(Dl,i);A[i]=rm(I[i],*uvl[i],2)
M=np.nan_to_num(base());M[~cov]=0
# 奥行きの追い込み：下絵を手本に ±9mm を 1mm ずつ
for ps in(0,1):
    hm=hp(M);nm=box(hm*hm,21);best=np.full((H,W),-9.,np.float32);dd=np.zeros((H,W),np.float32);far=[i for i in N if i!=Rf][::1]
    for dz in np.arange(-9,9.1,1.5 if ps==0 else 1.)*(1 if ps==0 else .5):
        c=0
        for i in far: u,v=to(Dl+np.float32(dz/1000),i);a=np.nan_to_num(rm(h[i],u,v));c=c+box(a*hm,21)/np.sqrt((box(a*a,21)+1e-4)*(nm+1e-4))
        t=c>best;best[t]=c[t];dd[t]=dz/1000
    w=np.clip(best/len(far)-.1,0,1)**2*cov+1e-6;Dl=(Dl+G(dd*w,7)/G(w.astype(np.float32),7)).astype(np.float32)
    for i in N: uvl[i]=to(Dl,i);A[i]=rm(I[i],*uvl[i],2)
    M=np.nan_to_num(base());M[~cov]=0;Xl=(ray0*Dl[...,None])@R[Rf].T+T[Rf];say('追い込み %d：一致 %.2f、奥行きの誤差 中央 %.1f mm'%(ps,np.median(best[cov])/len(far),1000*np.median(np.abs(Xl[...,2]-_f(Xl[...,0],Xl[...,1]))[k_])))

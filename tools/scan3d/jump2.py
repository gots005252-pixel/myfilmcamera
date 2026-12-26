import numpy as np,json,cv2
rv=lambda M:cv2.Rodrigues(M)[0].ravel()
def q2R(q): x,y,z,w=q.T; return np.stack([1-2*(y*y+z*z),2*(x*y-z*w),2*(x*z+y*w),2*(x*y+z*w),1-2*(x*x+z*z),2*(y*z-x*w),2*(x*z-y*w),2*(y*z+x*w),1-2*(x*x+y*y)],1).reshape(-1,3,3)
for n,sc,ho in (('S','S','a2'),('F','S2/Scan_20261223_123932','c1')):
    A=np.array([[float(v) for v in l.split()[:8]] for l in open(sc+'/rec_poses.txt') if l[0]!='#' and len(l.split())>=8]); A=A[np.argsort(A[:,0],kind='stable')]; A=A[np.r_[True,np.diff(A[:,0])>5e6]]; t=A[:,0]*1e-9; X=A[:,1:4]; js={p['file']:p for p in json.load(open(sc+'/scan.json'))['photos']}
    L=[l.split() for l in open(ho+'/poses.txt')][:-1]; R=np.array([l[1:10] for l in L],float).reshape(-1,3,3); C=np.array([l[10:13] for l in L],float); tp=np.array([js[l[0]]['timeNs']*1e-9 for l in L]); I=np.array([int(np.abs(t-q).argmin()) for q in tp]); G=q2R(A[I,4:8])*np.array([1,-1,-1])   # GL → CV
    # 向きで世界を合わせ、位置は頑健に
    U,S,Vt=np.linalg.svd(np.einsum('nij,nkj->ik',R,G)); M=U@np.diag([1,1,np.linalg.det(U@Vt)])@Vt; er=np.degrees(np.array([rv(r@(M@g).T) for r,g in zip(R,G)])); er-=np.median(er,0); e=C-X[I]@M.T; e-=np.median(e,0); T=tp-t[0]
    print('==',n,'生の ARCore 位置 RMS %.1f mm 向き RMS %.2f°'%(np.sqrt((e**2).sum(1).mean())*1000,np.sqrt((er**2).sum(1).mean())))
    st=np.linalg.norm(np.diff(e,axis=0),axis=1)*1000; j=np.argsort(-st)[:8]; print('  写真から見た急な変化 '+' '.join('%.0f〜%.0f秒:%.0f'%(T[q],T[q+1],st[q]) for q in sorted(j)))
    # 1 コマの跳び：前後それぞれ 4 コマの直線の食い違い（コマ間 60 ms 以下の所だけ）
    k=4; g=np.zeros(len(t))
    for i in range(k,len(t)-k):
        if t[i+k-1]-t[i-k]>.45: continue
        m=(t[i-1]+t[i])/2; q=[]
        for sl in (slice(i-k,i),slice(i,i+k)): P=np.c_[t[sl]-m,np.ones(k)]; q.append(np.linalg.lstsq(P,X[sl],rcond=None)[0][1])
        g[i]=np.linalg.norm(q[1]-q[0])*1000
    v=g[g>0]; pk=[]
    for i in np.argsort(-g):
        if len(pk)>=8 or g[i]<5: break
        if all(abs(t[i]-t[p])>1 for p in pk): pk.append(i)
    print('  連続したコマ：食い違い 中央 %.1f 99.9%% %.1f mm、大きい所 '%(np.median(v),np.quantile(v,.999))+' '.join('%.0f秒:%.0f'%(t[i]-t[0],g[i]) for i in sorted(pk)))
    gp=np.where(np.diff(t)>.25)[0]; gp=gp[(gp>5)&(gp<len(t)-6)]; z=np.array([np.linalg.norm(X[i+1]-X[i]-((X[i]-X[i-4])/(t[i]-t[i-4])+(X[i+5]-X[i+1])/(t[i+5]-t[i+1]))/2*(t[i+1]-t[i]))*1000 for i in gp]); print('  静止画の空き %d 回（合計 %.0f 秒 / %.0f 秒）またぎの食い違い 中央 %.0f 9割 %.0f mm'%(len(gp),np.diff(t)[gp].sum(),t[-1]-t[0],np.median(z),np.quantile(z,.9)))
    # なめらかさ：構造関数（時間差ごとの食い違い）と、動いた距離・静止画の回数との関係
    path=np.r_[0,np.cumsum(np.linalg.norm(np.diff(X,axis=0),axis=1))][I]; ns=np.searchsorted(gp,I); d=np.abs(T[:,None]-T[None]); ee=np.linalg.norm(e[:,None]-e[None],axis=2)*1000; o=[]
    for a,b in ((2,5),(5,10),(10,20),(20,40),(40,80),(80,160)): m=(d>=a)&(d<b); o.append('%d〜%d秒 %.0f'%(a,b,np.median(ee[m])))
    print('  時間差とずれの差[mm] '+' / '.join(o))
    # 同じ場所へ戻ったとき（位置 25 cm 以内・向き 25° 以内、時間差 30 秒以上）誤差は同じか：場所に固有の歪みなら同じになる
    f=R[:,:,2]; near=(np.linalg.norm(C[:,None]-C[None],axis=2)<.25)&(f@f.T>np.cos(np.radians(25)))&(d>30); far=(np.linalg.norm(C[:,None]-C[None],axis=2)>.5)&(d>30); print('  時間は離れて場所が近い組 %d のずれの差 中央 %.0f mm、場所も遠い組 %.0f mm'%(near.sum()//2,np.median(ee[near]) if near.any() else -1,np.median(ee[far])))
    dv=[]; 
    c=np.median(C,0)*0+np.array([0,.1,0]); u=C-c; u/=np.linalg.norm(u,axis=1,keepdims=True); up=np.array([0,1.,0]); s=np.cross(up,u); s/=np.linalg.norm(s,axis=1,keepdims=True); w=np.cross(u,s); print('  向き別の RMS[mm] 物との距離方向 %.1f 横 %.1f 縦 %.1f'%tuple(np.sqrt(((e*a).sum(1)**2).mean())*1000 for a in (u,s,w)))
    np.savez('w/raw_%s.npz'%n,T=T,e=e,er=er,C=C,R=R,X=X[I]@M.T,path=path)

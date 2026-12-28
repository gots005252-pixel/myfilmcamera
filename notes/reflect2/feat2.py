exec(open('/home/claude/refl/feat.py').read().split("if __name__=='__main__':")[0])
def avgmap(D,Wt,ix): w=sum(Wt[k] for k in ix);return sum(Wt[k]*D[k] for k in ix)/np.maximum(w,1e-9),w
def shiftim(a,dx,dy): return cv2.warpAffine(a,np.float32([[1,0,dx],[0,1,dy]]),(a.shape[1],a.shape[0]),flags=cv2.INTER_LINEAR)
def best_shift(d,w,ref,rw,px,rmax=.0024): # d を動かして ref に合わせる量（副画素）
    m=((w>0)&(rw>0)).astype(np.float32);a=(d*m).astype(np.float32);b=(ref*m).astype(np.float32);R=int(rmax/px);p=cv2.copyMakeBorder(b,R,R,R,R,cv2.BORDER_CONSTANT);c=cv2.matchTemplate(p,a,cv2.TM_CCORR);y,x=np.unravel_index(c.argmax(),c.shape);ncc=c[y,x]/(np.sqrt((a*a).sum()*(b*b).sum())+1e-9);yy_,xx_=np.mgrid[0:c.shape[0],0:c.shape[1]];far=np.hypot(yy_-y,xx_-x)>.0012/px;z=ncc if ncc>.15 and (not far.any() or c[y,x]>1.25*c[far].max()) else 0;sub=lambda l,q,r:.5*(l-r)/(l-2*q+r+1e-12);dx=x-R;dy=y-R
    if 0<x<2*R and 0<y<2*R: dx+=np.clip(sub(c[y,x-1],c[y,x],c[y,x+1]),-.5,.5);dy+=np.clip(sub(c[y-1,x],c[y,x],c[y+1,x]),-.5,.5);return dx,dy,z
    return 0,0,0
def align(D,Wt,ix,px,it=4):
    sh={k:np.zeros(2) for k in ix};Da={k:D[k] for k in ix};Wa={k:Wt[k] for k in ix};S0,w0=avgmap(Da,Wa,ix);S0=S0*w0
    for t in range(it):
        for k in ix:
            rw=w0-Wa[k];rf=(S0-Wa[k]*Da[k])/np.maximum(rw,1e-9);dx,dy,z=best_shift(D[k],Wt[k],np.where(rw>1e-6,rf,0),rw,px)
            if z==0: dx,dy=sh[k]
            S0=S0-Wa[k]*Da[k];w0=w0-Wa[k];sh[k]=np.array([dx,dy]);Da[k]=shiftim(D[k],dx,dy);Wa[k]=shiftim(Wt[k],dx,dy);S0=S0+Wa[k]*Da[k];w0=w0+Wa[k]
        mu=np.median([sh[k] for k in ix],0)
    return Da,Wa,sh
if __name__=='__main__':
    for n in('スピーカー上面','手すり前','手すり横'):
        X,N,S,_,_,_,px=pickle.load(open('refl/f_%s.pkl'%n,'rb'));cyl=n.startswith('手');rng=np.random.default_rng(0);res0=np.median([s['res'] for s in S]);S=[s for s in S if s['res']<1.35*res0];bs=max(.0005,.00075*min(res0,1.2)) if cyl else .0005
        D={};Wt={};cnt=0
        for k,s in enumerate(S):
            if cyl: s['L'],s['H']=split_cyl(s['I'],s['M'],px,fine=.0004)
            M=cv2.erode(s['M'],np.ones((9,9)))>0;d=norm(s['H']/(s['L']+.004),M,.004/px);
            if cyl: M=M&(cv2.GaussianBlur(np.abs(cv2.Sobel(np.log(s['L']+.01),5,0,1)),(0,0),2)<.35)   # 明暗の境目（映り込みの縁）は使わない
            D[k]=np.clip(np.where(M,d,0),-4,4).astype(np.float32);Wt[k]=(M/s['res']**2).astype(np.float32);cnt=cnt+M
        m=cnt>=6
        if not cyl: m[:,:int(.012/px)]=False
        blobn=lambda c:blob([c],px,bs)
        def mt(c1,c2,mm,sf=(0,0),R=.004): # 点の組
            q1,_=dets(blobn(c1),mm,px,250);q2,_=dets(blobn(c2),mm,px,250);P1,P2=patches([c1],q1,px,.0025 if not cyl else .0035),patches([c2],q2,px,.0025 if not cyl else .0035);Sm=np.einsum('ick,jck->ij',P1,P2);V=(q2[None]-q1[:,None])*px;Ds=np.linalg.norm(V-np.array(sf),axis=2);Sm=np.where(Ds<R,Sm,-9);j=Sm.argmax(1);i2=Sm.argmax(0);k=(i2[j]==np.arange(len(j)))&(Sm[np.arange(len(j)),j]>.65);return q1[k],V[np.arange(len(j)),j][k]
        r0=[];r1=[];rf=[];cc=[]
        for tr in range(5):
            p=rng.permutation(len(S));A,B=list(p[::2]),list(p[1::2])
            for al,rr in((0,r0),(1,r1)):
                if al: Da,Wa,_=align(D,Wt,A,px);Db,Wb,_=align(D,Wt,B,px)
                else: Da=Db=D;Wa=Wb=Wt
                a,wa=avgmap(Da,Wa,A);b,wb=avgmap(Db,Wb,B);mm=m&(wa>0)&(wb>0);nn=np.minimum(sum((Wa[k]>0).astype(int) for k in A),sum((Wb[k]>0).astype(int) for k in B))>=3;mm&=nn;f=lambda q:norm(q,mm,.004/px);a,b=f(a),f(b);q,v=mt(a,b,mm);c0=np.median(v,0) if len(v)>4 else np.zeros(2);e=np.linalg.norm(v-c0,axis=1) if len(v) else np.zeros(0);rr.append((len(v),(e<.0006).sum(),np.median(e[e<.0015])*1e3 if (e<.0015).any() else np.nan,np.corrcoef(a[mm],shiftim(b,-c0[0]/px,-c0[1]/px)[mm])[0,1]))
                if al: q,v=mt(a,np.roll(b,(int(.013/px),int(.017/px)),(0,1)),mm);c0=np.median(v,0) if len(v)>4 else 0;rf.append((np.linalg.norm(v-c0,axis=1)<.0006).sum() if len(v) else 0)
        print('==',n,'写真',len(S),'1画素 %.2f mm 使える面 %.0f cm2'%(res0,m.sum()*px*px*1e4));t=lambda v:'組 %.0f うち0.6mm以内 %.0f 位置の差 %.2f mm 地図の相関 %.2f'%tuple(np.nanmean(v,0));print('  そのまま：',t(r0));print('  傷で位置を合わせ直す：',t(r1),'（でたらめ %.1f）'%np.mean(rf))
        ix=list(range(len(S)));Da,Wa,sh=align(D,Wt,ix,px);a,w=avgmap(Da,Wa,ix);a=norm(a,m,.004/px);sv=np.array([sh[k] for k in ix])*px*1e3;print('  合わせ直せた写真 %d/%d'%(sum(np.linalg.norm(q)>0 for q in sh.values()),len(ix)));print('  写真ごとのずれ（撮影位置の誤差）中央 %.2f mm'%np.median(np.linalg.norm(sv-np.median(sv,0),axis=1)))
        # 1枚ずつの観測：地図の点（その写真を除いた地図）が、その写真のどこに見えるか
        pt,sc=dets(blobn(a),m,px,250);ob=np.zeros((len(pt),len(S)),bool);fk=ob.copy();r=.0025 if not cyl else .0035
        for k in ix:
            rw=w-Wa[k];rfm=norm((avgmap(Da,Wa,ix)[0]*w-Wa[k]*Da[k])/np.maximum(rw,1e-9),m&(rw>1e-6),.004/px);T_=patches([rfm],pt,px,r)[:,0];vis=Wa[k][pt[:,1].astype(int),pt[:,0].astype(int)]>0
            for fkf in(0,1):
                src=Da[k] if not fkf else np.roll(Da[k],(int(.013/px),int(.017/px)),(0,1));best=np.full(len(pt),-1.);pos=np.zeros((len(pt),2));R=int(.0015/px)
                for dy in range(-R,R+1):
                    for dx in range(-R,R+1): c=(patches([src],pt+np.array([dx,dy]),px,r)[:,0]*T_).sum(1);u=c>best;best[u]=c[u];pos[u]=(dx,dy)
                g=vis&(best>.6)&(np.linalg.norm(pos,axis=1)*px<.0006);(fk if fkf else ob)[:,k]=g
        tl=ob.sum(1);tf=fk.sum(1);good=tl>=3;print('  3枚以上で見つかった点 %d（でたらめ %d）、観測 %d（でたらめ %d）、1枚あたり中央 %d 点'%(good.sum(),(tf>=3).sum(),ob[good].sum(),fk[tf>=3].sum(),np.median(ob[good].sum(0))))
        o=Rec({'ス':'スピーカー','手':'水飲み場'}[n[0]]);U,iv=np.unique(o.ob[:,3:],axis=0,return_inverse=True);from scipy.spatial import cKDTree as KT;d,_=KT(X[m]).query(U);k=d<.0025;print('  今の方式の特徴点：この面の上 %d 点（観測 %d）'%(k.sum(),k[iv.ravel()].sum()))
        pickle.dump(dict(a=a,m=m,pt=pt,good=good,tl=tl,px=px,one=D[int(np.argmin([s['res'] for s in S]))],raw=S[int(np.argmin([s['res'] for s in S]))]['I'],rawM=S[int(np.argmin([s['res'] for s in S]))]['M'],old=U[k],X=X),open('refl/h_%s.pkl'%n,'wb'));sys.stdout.flush()

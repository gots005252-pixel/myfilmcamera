# 入り組んだ形の葉：見つけた葉を平らに直して重ね、平均の輪郭を写真から学ぶ → 面の上のあらゆる位置・向きに置いて探す
s=open('run2.py').read();exec(s[:s.index("if __name__=='__main__':")])
CLS,E_,R_,sm,Pv,Cv=pickle.load(open('/tmp/r2_%s.pkl'%TAG,'rb'));mc=sm[0];cs=np.array([5.,5.])
MA=0 and np.stack([np.linalg.norm((ab[i][...,1:]-mc)/cs,axis=-1)<3 for i in UV]).astype(np.float32);GMm=np.stack([np.minimum(np.sqrt((GR[i]**2).sum(-1))/.12,1.) for i in UV]).astype(np.float32);LN=np.stack([LB[i][...,0]/(cv2.blur(LB[i][...,0],(61,61))+3) for i in UV])
HS,PS=40,.0004   # 半分の大きさ[升]、升 0.4 mm（全体 32 mm）
gx,gy=np.meshgrid(np.arange(-HS,HS)+.5,np.arange(-HS,HS)+.5,indexing='ij')
def rect(A,o,IM,nv=6): # 葉の平面に直した絵（いろいろな写真の平均）
    P_=o+(gx.reshape(-1,1)*A[:,0]+gy.reshape(-1,1)*A[:,1])*PS;r=[];w=[]
    for i in UV:
        d=o-t[i];l=np.linalg.norm(d);f=abs(d@A[:,2])/l
        if f<.5: continue
        u,z=proj(P_,i);c=proj(o[None],i)[0][0]
        if u.min()<2 or u[:,0].max()>W-3 or u[:,1].max()>H-3: continue
        zs=ZS[i][int(c[1]),int(c[0])]
        if zs>0 and zs<z.mean()-.004: continue
        r.append(i);w.append(f/l)
    if len(r)<3: return None
    k=np.argsort(-np.array(w))[:nv];o_=[]
    for a in k: u,_=proj(P_,r[a]);o_.append([cv2.remap(M[r[a]],u[:,0].astype(np.float32).reshape(2*HS,2*HS),u[:,1].astype(np.float32).reshape(2*HS,2*HS),1) for M in IM])
    return np.mean(o_,0)
def rot(im,a,sx=0,sy=0,sc=1.): M=cv2.getRotationMatrix2D((HS-.5,HS-.5),np.degrees(a),sc);M[:,2]+=[sx,sy];return cv2.warpAffine(im,M,(2*HS,2*HS))
def TD(B,m): return (B.reshape(-1,m.size)@m.astype(np.float32).ravel()).reshape(B.shape[:2])
def congeal(ks,cs_):
    IMs=[]
    for A,o in ks:
        r=rect(A,o,(GMm,LN))
        if r is not None: IMs.append(r)
    E1=np.array([r[0] for r in IMs]);L1=np.array([r[1] for r in IMs]);n=len(E1);win=np.exp(-((gx**2+gy**2)*PS**2)/(2*.0055**2)).astype(np.float32);win[win<1e-3]=0;nm=lambda a:(a-(a*win).sum()/win.sum())
    E1=np.array([cv2.GaussianBlur(e,(0,0),1.2) for e in E1]);sc=[]
    RT=[(a,x,y) for a in np.arange(36)*np.pi/18 for x in(-4,0,4) for y in(-4,0,4)];E1=E1[:130];L1=L1[:130];n=len(E1);dw=lambda a:a.reshape(HS,2,HS,2).mean((1,3));BK=np.zeros((n,len(RT),HS,HS),np.float32)
    for a_,e in enumerate(E1):
        for b_,q in enumerate(RT): BK[a_,b_]=dw(nm(rot(e,*q))*np.sqrt(win))
    BK/=np.sqrt((BK**2).sum((2,3),keepdims=True))+1e-6
    # 種：他ともっともよく似る 1 枚
    z0=36//2*0+4;best=(-1,None)
    for k in range(min(n,40)): c=TD(BK,BK[k,z0]).max(1);best=max(best,(np.sort(c)[::-1][1:max(6,n//3)].mean(),k),key=lambda a:a[0])
    m=BK[best[1],z0];
    for _ in range(8): c=TD(BK,m);q=c.argmax(1);v=c.max(1);u=np.argsort(-v)[:max(8,n//2)];m=BK[u,q[u]].mean(0);m/=np.sqrt((m**2).sum())
    me=np.mean([rot(E1[k],*RT[q[k]]) for k in u],0);ml=np.mean([rot(L1[k],*RT[q[k]]) for k in u],0);return me,ml,v[u].mean(),[(k,RT[q[k]]) for k in u],n
if __name__=='__main__':
    o,c=R_['葉'];on=o['on'];ks=[world(o,a) for a in on];
    # 他の大きさの要素からも種を足す
    print('種',len(ks));me,ml,v,us,n=congeal(ks,cs);print('重ねた数 %d/%d、似方 %.2f'%(len(us),n,v));cv2.imwrite('/tmp/star.png',cv2.resize(np.hstack([np.clip(me*400,0,255),np.clip(ml*140,0,255)]).astype(np.uint8),(960,480),interpolation=0))
    CL2=CLS[1];st=starts(1,CL2,3.);print(len(st[0]));CL2['B0']=np.ascontiguousarray(CL2['B']).copy();CL2['B0'][:,0]=0;X,Rr,oo,S=fitset(st,CL2,300);n2=dict(X=X,R0=Rr,o0=oo);k=np.argsort(-S)[:200];ks=[world(n2,a) for a in k];me2,ml2,v,us,n=congeal(ks,cs);print('小さい要素から：重ねた数 %d/%d、似方 %.2f'%(len(us),n,v));cv2.imwrite('/tmp/star2.png',cv2.resize(np.hstack([np.clip(me2*400,0,255),np.clip(ml2*140,0,255)]).astype(np.uint8),(960,480),interpolation=0));pickle.dump((me,ml,me2,ml2),open('/tmp/star.pkl','wb'))

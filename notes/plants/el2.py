# 2) 切り分けの候補を立体に上げ、何枚もの写真で同じ形に切れた物だけを残す
s=open('el1.py').read();exec(s[:s.index("if __name__")]);t0=time.time()
UV=[int(x) for x in tr_[::1]][:: (2 if N>40 else 1)]+[];ds={i:lab_(i) for i in sorted(set(UV)|set(tr_[::6].tolist()))};ce=centers(ds,5)
def solid(m): c,_=cv2.findContours(m,0,1);c=np.concatenate(c);return m.sum()/max(cv2.contourArea(cv2.convexHull(c))+.5*cv2.arcLength(cv2.convexHull(c),True),1)
def lift_mask(i,m,x0,y0): # 平面を当てて輪郭を立体へ
    y,x=np.nonzero(m);z=ZS[i][y+y0,x+x0];g=z>0
    if g.sum()<.6*len(x): return None
    e=cv2.erode(m,np.ones((3,3)))[y,x]>0;g&=e if (e&g).sum()>12 else True;X=np.c_[(x+x0-K[2])/K[0],(y+y0-K[3])/K[1],np.ones(len(x))];w=g.copy();md=np.median(z[g]);w&=np.abs(z-md)<.02
    if w.sum()<10: return None
    for _ in range(4): # 1/z = a·x+b·y+c（起こしすぎない）
        A=X[w]-[md*0,0,0];c0=X[w].mean(0);B=np.c_[X[w][:,:2]-c0[:2],np.ones(w.sum())];p=np.linalg.solve(B.T@B+np.diag([1e-6*len(B),1e-6*len(B),0]),B.T@(1/z[w]));r=np.abs(1/((X[:,:2]-c0[:2])@p[:2]+p[2])-z);w=g&(r<max(.0015,1.5*np.median(r[w])))
        if w.sum()<10: return None
    nz=np.array([p[0],p[1],p[2]-p[0]*c0[0]-p[1]*c0[1]]);nz/=np.linalg.norm(nz);v=X.mean(0);v/=np.linalg.norm(v)
    if abs(nz@v)<.3: return None   # 斜めすぎて形が読めない
    cs,_=cv2.findContours(m,0,2);c=max(cs,key=len)[:,0].astype(float)
    if len(c)<8: return None
    k=np.unique(np.linspace(0,len(c)-1,32).astype(int));c=c[k];q=np.c_[(c[:,0]+x0-K[2])/K[0],(c[:,1]+y0-K[3])/K[1]];zz=1/((q-c0[:2])@p[:2]+p[2])
    if (zz<=0).any() or np.ptp(zz)>.08: return None
    return lift(i,c+[x0,y0],zz),R[i]@nz
def props(i):
    d=ds[i];P_=[];big=[];on=ZS[i]>0
    for gt,hh in((.05,.5),(.12,.5),(.12,1.),(.2,.5),(.2,1.5)):
        s=seg(i,d,ce,gt,hh);big.append(s);bb=cv2.boxPoints;st=[(k,np.nonzero(s==k)) for k in ()]
        from scipy.ndimage import find_objects
        ob=find_objects(s)
        def add(ids,sl):
            m=np.isin(s[sl],ids).astype(np.uint8);a=int(m.sum())
            if a<50 or a>6000: return
            if len(ids)>1: m=cv2.morphologyEx(np.pad(m,2),cv2.MORPH_CLOSE,np.ones((3,3)))[2:-2,2:-2]
            so=solid(m)
            if so<.8: return
            P_.append((sl[1].start,sl[0].start,m,int(m.sum()),so))
        for k,sl in enumerate(ob):
            if sl is None: continue
            add([k+1],sl)
            ex=(slice(max(sl[0].start-2,0),sl[0].stop+2),slice(max(sl[1].start-2,0),sl[1].stop+2));nb=np.unique(s[ex][cv2.dilate((s[ex]==k+1).astype(np.uint8),np.ones((3,3)))>0])
            for j in nb:
                if j>k+1: o=ob[j-1];add([k+1,j],(slice(min(sl[0].start,o[0].start),max(sl[0].stop,o[0].stop)),slice(min(sl[1].start,o[1].start),max(sl[1].stop,o[1].stop))))
    # 同じ形の重複を除く
    P_.sort(key=lambda a:-a[4]);keep=[];key={}
    for a in P_:
        cx=int((a[0]+a[2].shape[1]/2)/4);cy=int((a[1]+a[2].shape[0]/2)/4);dup=False
        for u in(-1,0,1):
            for v in(-1,0,1):
                for b in key.get((cx+u,cy+v),[]):
                    if min(a[3],b[3])/max(a[3],b[3])>.85 and miou(a,b)>.85: dup=True
        if not dup: key.setdefault((cx,cy),[]).append(a);keep.append(a)
    r=[]
    for a in keep:
        l=lift_mask(i,a[2],a[0],a[1])
        if l is not None: r.append(dict(v=i,x=a[0],y=a[1],m=a[2],a=a[3],so=a[4],X=l[0],n=l[1]))
    return r
def miou(a,b):
    x0=max(a[0],b[0]);y0=max(a[1],b[1]);x1=min(a[0]+a[2].shape[1],b[0]+b[2].shape[1]);y1=min(a[1]+a[2].shape[0],b[1]+b[2].shape[0])
    if x1<=x0 or y1<=y0: return 0.
    n_=(a[2][y0-a[1]:y1-a[1],x0-a[0]:x1-a[0]]&b[2][y0-b[1]:y1-b[1],x0-b[0]:x1-b[0]]).sum();return n_/(a[3]+b[3]-n_)
if __name__=='__main__':
    PR=[]
    for i in UV: PR+=props(i)
    print('候補',len(PR),'%.0f s'%(time.time()-t0),flush=True);BY={i:[k for k,p in enumerate(PR) if p['v']==i] for i in UV};CE=np.array([p['X'].mean(0) for p in PR]);TB={i:KT(np.array([[PR[k]['x']+PR[k]['m'].shape[1]/2,PR[k]['y']+PR[k]['m'].shape[0]/2] for k in BY[i]])) for i in UV};di=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None]
    M_=[[] for _ in PR]
    for k,p in enumerate(PR):
        for j in UV:
            if j==p['v'] or di[j]@di[p['v']]<.6: continue
            c=(p['X']-t[j])@R[j];u=np.c_[K[0]*c[:,0]/c[:,2]+K[2],K[1]*c[:,1]/c[:,2]+K[3]];mn=u.min(0);mx=u.max(0)
            if mn.min()<2 or mx[0]>W-3 or mx[1]>H-3 or (mx-mn).max()>200: continue
            o=np.floor(mn).astype(int);m=np.zeros(tuple((np.ceil(mx)-o+2).astype(int)[::-1]),np.uint8);cv2.fillPoly(m,[np.round(u-o).astype(np.int32)],1);a=(o[0],o[1],m,int(m.sum()));b=0;bk=-1
            if a[3]<40: continue
            for q in TB[j].query_ball_point((mn+mx)/2,max(4,.3*np.sqrt(a[3]))):
                g=PR[BY[j][q]];r=min(a[3],g['a'])/max(a[3],g['a'])
                if r>b and np.linalg.norm(CE[BY[j][q]]-CE[k])<.006: v=miou(a,(g['x'],g['y'],g['m'],g['a'])); 
                else: continue
                if v>b: b=v;bk=BY[j][q]
            if b>.6: M_[k].append((bk,b))
    print('対応 %.0f s'%(time.time()-t0),'支えの枚数の分布',np.bincount(np.minimum([len(m) for m in M_],12)),flush=True)
    pickle.dump((PR,M_,UV),open('/tmp/el2.pkl','wb'))
    # 正解との答え合わせ
    td={i:tid(i) for i in UV};
    for p in PR:
        m=p['m'].astype(bool);s=td[p['v']][p['y']:p['y']+m.shape[0],p['x']:p['x']+m.shape[1]];c=np.bincount(s[m]+1,minlength=NI+1)[1:];k=c.argmax();p['k']=k if c[k]>0 else -1;p['q']=c[k]/(p['a']+(td[p['v']]==k).sum()-c[k]) if c[k]>0 else 0
    pickle.dump((PR,M_,UV),open('/tmp/el2.pkl','wb'))
    for th in(0,2,4,6,8): g=[k for k in range(len(PR)) if len(M_[k])>=th];ok=[k for k in g if PR[k]['q']>.6];print('支え %d 枚以上：候補 %d、正しい %.0f%%、見つかった 葉 %d/63 花びら %d/90'%(th,len(g),100*len(ok)/max(len(g),1),len({PR[k]['k'] for k in ok if KI[PR[k]['k']]=='葉'}),len({PR[k]['k'] for k in ok if KI[PR[k]['k']]=='花びら'})),flush=True)

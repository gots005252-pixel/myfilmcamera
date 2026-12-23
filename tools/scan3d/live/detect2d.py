"""ScanLive.detect（Kotlin）と同じ手順の 2D 検出。変えるときは両方を直す。live_dets.py と video_dets.py が使う"""
import math, numpy as np, cv2
SEG = 32
P = dict(arc=12)
def split(c):
    n = len(c); k = 7; a = np.roll(c, k, 0); e = np.roll(c, -k, 0); u = c - a; w = e - c
    dot = (u * w).sum(1); cut = (dot < .64 * np.hypot(*u.T) * np.hypot(*w.T)) | ((u == 0).all(1))
    if not cut.any(): return [c]
    i0 = int(np.argmax(cut)); r = []; run = []
    for j in range(1, n + 1):
        i = (i0 + j) % n
        if cut[i]:
            if len(run) >= P['arc']: r.append(np.array(run))
            run = []
        else: run.append(c[i])
    return r
def fit(p):
    (cx,cy),(w,h),an=cv2.fitEllipse(p.astype(np.float32)); a,b=w/2,h/2; big,small=max(a,b),min(a,b)
    if not(small>=5 and small/big>.15 and big<960): return None
    return cx,cy,big,small,math.radians(an if a>=b else an+90)
def dist(e,p):
    cx,cy,A,B,th=e; ct,st=math.cos(th),math.sin(th); d=p-[cx,cy]; u=d[:,0]*ct+d[:,1]*st; v=-d[:,0]*st+d[:,1]*ct
    F=u*u/A/A+v*v/B/B-1; return np.abs(F)/(2*np.sqrt(u*u/A**4+v*v/B**4)+1e-9), np.floor(np.arctan2(v/B,u/A)/(2*np.pi)*SEG).astype(int)%SEG
def lim(e,cov): return min(1.2, max(.4,.035*e[3]))*min(1.,.4+cov)
def bits(e,p):
    d,k=dist(e,p); m=0
    for j in np.unique(k): m|=1<<int(j)
    return d.mean(),m
def good(e,p):
    err,m=bits(e,p); cov=bin(m).count('1')/SEG
    return (err,m) if cov>=.2 and cov*2*math.pi*e[3]>=60 and err<=lim(e,cov) else None
def join(L):
    # 途切れた同じ直線をつなぐ（すき間 8 px 以下、横のずれ 1.2 px 以下）。長い順に、つながらなくなるまで伸ばす
    dead=np.zeros(len(L),bool); L=L.copy()
    for i in range(len(L)):
        while not dead[i]:
            a,b=L[i,:2],L[i,2:]; l=math.hypot(*(b-a)); u=(b-a)/l; D=L-np.concatenate([a,a])
            t=np.stack([D[:,0]*u[0]+D[:,1]*u[1],D[:,2]*u[0]+D[:,3]*u[1]],1); h=np.stack([D[:,1]*u[0]-D[:,0]*u[1],D[:,3]*u[0]-D[:,2]*u[1]],1)
            lo=t.min(1); hi=t.max(1); c=~dead&(abs(h).max(1)<1.2)&(lo<l+8)&(hi>-8)&((hi>l+1)|(lo<-1)); c[i]=False
            if not c.any(): break
            j=int(np.argmax(c)); dead[j]=True; p,q=(L[j,:2].copy(),L[j,2:].copy()) if t[j,0]<t[j,1] else (L[j,2:].copy(),L[j,:2].copy())
            if lo[j]<0: L[i,:2]=p
            if hi[j]>l: L[i,2:]=q
    return L[~dead]
def detect(g,roi):
    H,W=g.shape;x0=min(max(roi[0],0),W-2);y0=min(max(roi[1],0),H-2);x1=min(max(roi[2],x0+2),W);y1=min(max(roi[3],y0+2),H)
    c=g[y0:y1,x0:x1];s=min(1.,960/max(c.shape));im=cv2.resize(c,None,fx=s,fy=s,interpolation=cv2.INTER_AREA)
    lm=cv2.createLineSegmentDetector().detect(im)[0]; L=np.zeros((0,4)) if lm is None else lm.reshape(-1,4).astype(float)
    ln=np.hypot(L[:,2]-L[:,0],L[:,3]-L[:,1]); L=L[ln>=8]; L=join(L[np.argsort(-ln[ln>=8])]); L=L[np.hypot(L[:,2]-L[:,0],L[:,3]-L[:,1])>=16]
    ed=cv2.Canny(cv2.GaussianBlur(im,(5,5),0),30,90);cs,_=cv2.findContours(ed,cv2.RETR_LIST,cv2.CHAIN_APPROX_NONE)
    fr=[]
    def push(p,depth):
        # 曲がりのない部分（弦からのずれ 1.2 px 未満）は使わない
        a,b=p[0],p[-1];l=math.hypot(*(b-a)); 
        if l>.7*len(p) and np.abs((p[:,0]-a[0])*(b[1]-a[1])-(p[:,1]-a[1])*(b[0]-a[0])).max()/l<1.2: return
        e=fit(p) if len(p)>=18 else None
        if e and bits(e,p)[0]<=.6 or depth==0 or len(p)<60: fr.append((p,e)); return
        m=len(p)//2; push(p[:m],depth-1);push(p[m:],depth-1)
    for q in cs:
        if len(q)<12: continue
        for p in split(q.reshape(-1,2).astype(float)): push(p,3)
    fr.sort(key=lambda t:-len(t[0])); used=[False]*len(fr); E=[]
    sub=[p[::max(1,len(p)//12)] for p,_ in fr]; own=np.repeat(np.arange(len(fr)),[len(q) for q in sub]); allp=np.concatenate(sub) if sub else np.zeros((0,2)); cnt=np.maximum(1,np.bincount(own,minlength=len(fr)))
    for i,(p,e) in enumerate(fr):
        if used[i] or e is None or len(p)<18: continue
        best=[i];ee=e
        if e[3]>=20:
            for _ in range(5):
                d,_k=dist(ee,allp); f=np.bincount(own,d<2.5,minlength=len(fr))/cnt
                near=[j for j in np.nonzero(f>.8)[0] if not used[j]]
                if i not in near or near==best: break
                e2=fit(np.concatenate([fr[j][0] for j in near]))
                if e2 is None or bits(e2,np.concatenate([fr[j][0] for j in near]))[0]>1.2: break
                best=near;ee=e2
        P=np.concatenate([fr[j][0] for j in best]);r=good(ee,P)
        if not r: best=[i];ee=e;r=good(e,p)
        if not r: continue
        for j in best: used[j]=True
        E.append((ee,r[1],r[0]))
    E.sort(key=lambda t:-bin(t[1]).count('1')*1000-t[0][2]); keep=[]
    for e in E:
        k=next((q for q in keep if math.hypot(q[0][0]-e[0][0],q[0][1]-e[0][1])<max(6*s,.05*q[0][2]) and abs(q[0][2]-e[0][2])<.08*q[0][2]),None)
        if k is None: keep.append(list(e))
    keep=keep[:40]
    # 楕円の縁に載る短い線は、弧を直線の連なりに割ったものなので外す
    ok=np.ones(len(L),bool); T=np.linspace(0,1,5)[None,:,None]; S=L[:,None,:2]*(1-T)+L[:,None,2:]*T
    for e,m,_ in keep:
        d,k=dist(e,S.reshape(-1,2)); d=d.reshape(-1,5);k=k.reshape(-1,5); hit=np.array([[m>>int(b)&1 or m>>int((b+1)%32)&1 or m>>int((b-1)%32)&1 for b in r] for r in k]).reshape(-1,5)
        ok&=~((d<2.5)&(hit>0)).all(1)
    L=L[ok]; L=L[np.argsort(-np.hypot(L[:,2]-L[:,0],L[:,3]-L[:,1]))][:250]
    o=np.array([x0,y0,x0,y0]); L=(L/s+o)
    return [list(l) for l in L],[((e[0]/s+x0,e[1]/s+y0,e[2]/s,e[3]/s,math.degrees(e[4])),m) for e,m,_ in keep]
def dump(ims,out):
    """ArcTool.kt の入力：コマごとの輪郭と線分"""
    import struct
    f=open(out,'wb'); f.write(struct.pack('>i',len(ims)))
    for g in ims:
        s=min(1.,960/max(g.shape)); im=cv2.resize(g,None,fx=s,fy=s,interpolation=cv2.INTER_AREA); L=cv2.createLineSegmentDetector().detect(im)[0].reshape(-1,4)
        cs=[c.reshape(-1) for c in cv2.findContours(cv2.Canny(cv2.GaussianBlur(im,(5,5),0),30,90),cv2.RETR_LIST,cv2.CHAIN_APPROX_NONE)[0] if len(c)>=12]
        f.write(struct.pack('>di',s,len(cs)))
        for c in cs: f.write(struct.pack('>i',len(c))+c.astype('>f8').tobytes())
        f.write(struct.pack('>i',len(L))+L.astype('>f8').tobytes())
def edges(g):
    """ScanForms に渡す輪郭（元の画像の画素の列）"""
    s=min(1.,960/max(g.shape)); im=cv2.resize(g,None,fx=s,fy=s,interpolation=cv2.INTER_AREA)
    return [(c.reshape(-1,2)/s).astype('>f4') for c in cv2.findContours(cv2.Canny(cv2.GaussianBlur(im,(5,5),0),30,90),cv2.RETR_LIST,cv2.CHAIN_APPROX_NONE)[0] if len(c)>=12]
def put_edges(f,g):
    import struct
    e=edges(g); f.write(struct.pack('>i',len(e)))
    for c in e: f.write(struct.pack('>i',c.size)+c.tobytes())
    x,d=orb(g); f.write(struct.pack('>i',len(x))+x.astype('>f4').tobytes()+d.tobytes())
def orb(g):
    """代表コマの特徴点（ScanLive.features と同じ）：横 1280、角を 1/10 画素まで求めて ORB の記述子をつける"""
    s=min(1.,1280/max(g.shape)); im=cv2.resize(g,None,fx=s,fy=s,interpolation=cv2.INTER_AREA); c=cv2.goodFeaturesToTrack(im,1800,.002,6,blockSize=5)
    if c is None: return np.zeros((0,2),np.float32),np.zeros((0,32),np.uint8)
    c=cv2.cornerSubPix(im,c,(4,4),(-1,-1),(3,20,.03)).reshape(-1,2); o=cv2.ORB_create(1800)
    k,d=o.compute(cv2.GaussianBlur(im,(0,0),1.2),[cv2.KeyPoint(float(x),float(y),31.,float(a)) for (x,y),a in zip(c,angles(im,c))])
    return (np.array([p.pt for p in k],np.float32).reshape(-1,2)+.5)/np.float32(s)-.5,(np.zeros((0,32),np.uint8) if d is None else d)
def angles(im,c):
    """点のまわり半径 15 の明るさの重心の向き（ORB と同じ。compute は向きを計算しない）"""
    y,x=np.mgrid[-15:16,-15:16]; m=(x*x+y*y<=225); p=cv2.copyMakeBorder(im,16,16,16,16,cv2.BORDER_REFLECT).astype(np.float32)
    mx=cv2.filter2D(p,-1,(x*m).astype(np.float32)); my=cv2.filter2D(p,-1,(y*m).astype(np.float32)); q=np.round(c).astype(int)+16
    return np.degrees(np.arctan2(my[q[:,1],q[:,0]],mx[q[:,1],q[:,0]]))%360

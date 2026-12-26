#!/usr/bin/env python3
"""平行な輪郭線の対から円柱を見いだす試作：cyl.py <Scan_dir> <Harness の出力（poses.txt）> <out_dir>
 写真ごとに、向きのそろった 2 本の線分の対 → それぞれの線とカメラを通る平面の「二等分面」は軸を含み、半分の開き角 α は sinα = r / 軸までの距離。
 2 枚の写真の二等分面の交線が軸、2 枚の半径が一致すれば仮説 → 全部の写真の輪郭線で n·(C − x0) = ±r を最小二乗 →
 同じ線を「動かない 2 本の稜」（平らな帯・角材・溝）としても当てはめ、どちらで説明できるかを比べる"""
import sys,os,json,numpy as np,cv2
from scipy.optimize import least_squares
from concurrent.futures import ThreadPoolExecutor
scan,hout,outd=sys.argv[1:4]; os.makedirs(outd,exist_ok=True)
L=[l.split() for l in open(hout+'/poses.txt')]; K=[float(x) for x in L[-1][1:]]; P=L[:-1]; P=P[int(os.environ['HALF'])::2] if os.environ.get('HALF') else P; names=[p[0] for p in P]
R=np.array([p[1:10] for p in P],float).reshape(-1,3,3); C=np.array([p[10:13] for p in P],float); N=len(P)
box=json.load(open(scan+'/scan.json'))['box']; bc=np.array(box['center']); bs=box['size']
W=1280; MINLEN=36; RMIN,RMAX=0.003,0.12
def und(uv):
    x=(uv[:,0]-K[2])/K[0]; y=(uv[:,1]-K[3])/K[1]; xu,yu=x,y
    for _ in range(8): r=xu*xu+yu*yu; d=1+K[4]*r+K[5]*r*r; xu,yu=x/d,y/d
    return np.stack([xu,yu],1)
def proj(i,X):
    q=(X-C[i])@R[i]; z=q[:,2]; x=q[:,0]/z; y=q[:,1]/z; r=x*x+y*y; d=1+K[4]*r+K[5]*r*r
    return np.stack([K[0]*x*d+K[2],K[1]*y*d+K[3]],1),z
def segs(i):
    g=cv2.imread(os.path.join(scan,names[i]),0); g=cv2.resize(g,(W,g.shape[0]*W//g.shape[1]),interpolation=cv2.INTER_AREA)
    s=cv2.createLineSegmentDetector(cv2.LSD_REFINE_STD).detect(g)[0]
    if s is None: return np.zeros((0,4))
    s=s.reshape(-1,4); s=s[np.hypot(s[:,2]-s[:,0],s[:,3]-s[:,1])>MINLEN]
    c=np.array([[a,b,e] for a in(-1,1) for b in(-1,1) for e in(-1,1)])*bs*.6+bc; u,z=proj(i,c)
    if (z>0.05).all(): lo=u.min(0);hi=u.max(0); m=(s[:,:2]+s[:,2:])/2; s=s[((m>lo)&(m<hi)).all(1)]
    return s
with ThreadPoolExecutor(2) as e: S=list(e.map(segs,range(N)))
# 線分 → 歪みを除いた向き → 世界の平面の法線（|n|=1、n·(x−C)=0）
A=[und(s[:,:2]) if len(s) else np.zeros((0,2)) for s in S]; B=[und(s[:,2:]) if len(s) else np.zeros((0,2)) for s in S]
h=lambda a:np.c_[a,np.ones(len(a))]
Nw=[]; 
for i in range(N): n=np.cross(h(A[i]),h(B[i])); Nw.append((n/np.linalg.norm(n,axis=1,keepdims=True))@R[i].T if len(n) else n)
print('線分/枚 %.0f'%np.mean([len(s) for s in S]))
f=K[0]
def pairs(i):
    a,b=A[i]*f,B[i]*f; n=len(a); 
    if n<2: return np.zeros((0,2),int)
    d=b-a; l=np.hypot(*d.T); d/=l[:,None]; I,J=np.triu_indices(n,1); s=np.sign((d[I]*d[J]).sum(1)); sinang=np.abs(d[I][:,0]*d[J][:,1]-d[I][:,1]*d[J][:,0])
    k=sinang<np.sin(np.radians(4)); I,J=I[k],J[k]
    m=(a+b)/2; w=m[J]-m[I]; dd=d[I]; al=(w*dd).sum(1); pe=np.abs(w[:,0]*dd[:,1]-w[:,1]*dd[:,0]); ov=np.minimum(l[I],l[J])*.5+np.maximum(l[I],l[J])*.5-np.abs(al)
    k=(pe>5)&(pe<220)&(ov>.5*np.minimum(l[I],l[J]))&(pe<1.0*np.maximum(l[I],l[J])); return np.stack([I[k],J[k]],1)
Q=[pairs(i) for i in range(N)]; print('対/枚 %.0f'%np.mean([len(q) for q in Q]))
M=[];SA=[];PC=[]
for i in range(N):
    a=Nw[i][Q[i][:,0]]; b=Nw[i][Q[i][:,1]]; s=np.sign((a*b).sum(1)); b=b*s[:,None]; m=a+b; m/=np.linalg.norm(m,axis=1,keepdims=True); M.append(m); SA.append(np.sqrt(np.clip((1-(a*b).sum(1))/2,0,1)))
    mid=np.c_[(A[i][Q[i]].mean(1)+B[i][Q[i]].mean(1))/2,np.ones(len(Q[i]))]; PC.append(mid@R[i].T)     # 対の中ほどを通る視線
# 2 枚の組（視線の角度 12〜70°）から仮説
H=[]
for i in range(N):
    v=(bc-C[i])/np.linalg.norm(bc-C[i]); w=(bc-C)/np.linalg.norm(bc-C,axis=1,keepdims=True); an=np.degrees(np.arccos(np.clip(w@v,-1,1))); js=[j for j in range(N) if j>i and 12<an[j]<70]
    for j in js[::max(1,len(js)//8)]:
        if not len(M[i]) or not len(M[j]): continue
        I,J=np.meshgrid(np.arange(len(M[i])),np.arange(len(M[j])),indexing='ij'); I=I.ravel();J=J.ravel()
        mi,mj=M[i][I],M[j][J]; d=np.cross(mi,mj); nd=np.linalg.norm(d,axis=1); k=nd>.2; I,J,mi,mj,d,nd=I[k],J[k],mi[k],mj[k],d[k],nd[k]; d/=nd[:,None]
        # x·mi=Ci·mi, x·mj=Cj·mj, x·d=bc·d
        pi=mi@C[i]; pj=mj@C[j]; pd=d@bc; x=(pi[:,None]*np.cross(mj,d)+pj[:,None]*np.cross(d,mi)+pd[:,None]*np.cross(mi,mj))/np.einsum('ij,ij->i',mi,np.cross(mj,d))[:,None]
        def dist(c): w=x-c; return np.linalg.norm(w-(w*d).sum(1)[:,None]*d,axis=1)
        ri=dist(C[i])*SA[i][I]; rj=dist(C[j])*SA[j][J]; k=(np.abs(ri-rj)<.07*(ri+rj)/2+.0003)&(ri>RMIN)&(ri<RMAX)
        # 軸の上の、それぞれの対が見ている位置
        def along(c,ray): w=x-c; a=(ray*ray).sum(1); b=(ray*d).sum(1); den=a-b*b; return ((ray*w).sum(1)*b-(w*d).sum(1)*a)/den, ((ray*w).sum(1)-(w*d).sum(1)*b)/den
        ti,zi=along(C[i],PC[i][I]); tj,zj=along(C[j],PC[j][J]); k&=(np.abs(ti-tj)<.25)&(zi>.05)&(zj>.05); y=x+ti[:,None]*d; k&=(np.abs(y-bc)<bs*.6).all(1)
        for q in np.where(k)[0]: H.append(np.r_[y[q],d[q]*np.sign(d[q][np.argmax(np.abs(d[q]))]),(ri[q]+rj[q])/2,i,j])
H=np.array(H); print('仮説',len(H))
# 多数の仮説が集まる所：向き・位置・半径が近いものを数える
def near(q,a=np.radians(2.5)):
    d=H[:,3:6]; c=np.abs(d@H[q,3:6]); w=H[:,:3]-H[q,:3]; t=w@H[q,3:6]; o=np.linalg.norm(w-t[:,None]*H[q,3:6],axis=1); r=H[q,6]; return (c>np.cos(a))&(o<.004+.15*r)&(np.abs(H[:,6]-r)<.12*r)&(np.abs(t)<.4)
# 順位は支持する写真の数（同じ写真の平行線の多さに引きずられない）
rng=np.random.default_rng(0); idx=rng.permutation(len(H))[:12000]; cnt=np.array([len(np.unique(H[near(q),7:9])) for q in idx]); order=idx[np.argsort(-cnt)]; cs=np.sort(cnt)[::-1]
used=np.zeros(len(H),bool); cand=[]
for q,c in zip(order,cs):
    if used[q] or c<5: continue
    m=near(q); used|=near(q,np.radians(4)); h0=H[m]; d=h0[:,3:6]; d=d*np.sign(d@H[q,3:6])[:,None]; d=np.median(d,0); d/=np.linalg.norm(d); cand.append((c,np.median(h0[:,:3],0),d,np.median(h0[:,6])))
    if len(cand)>=400: break
print('候補',len(cand))
def basis(d): a=np.cross(d,[0,1,0] if abs(d[1])<.8 else [1,0,0]); a/=np.linalg.norm(a); return a,np.cross(d,a)
def gather(x0,d,r,tol,ext=None):
    """予想される輪郭線の近くの線分：写真, 番号, 側(±1), 軸の上の範囲"""
    o=[]
    for i in range(N):
        if not len(S[i]): continue
        w=x0-C[i]; w=w-(w@d)*d; D=np.linalg.norm(w)
        if D<r*1.2: continue
        w/=D; t=np.cross(d,w); sa=r/D; ca=np.sqrt(1-sa*sa)
        for sg in (1,-1):
            n=ca*t-sg*sa*w     # 接平面の法線（C を通り、軸との距離 r、軸は n の +sg 側）… n·(x0−C) = −sg r
            e=np.maximum(np.abs(h(A[i])@R[i].T@n),np.abs(h(B[i])@R[i].T@n)); k=np.where(e*f<tol)[0]
            # 線分の向きが軸と平行か（線の平面が d を含む）は、端 2 点の距離で足りる
            p=C[i]+ (x0-C[i])@d*d; 
            for q in k:
                T=[]
                for a in (A[i][q],B[i][q]):
                    ray=np.r_[a,1]@R[i].T; aa=ray@ray; b=ray@d; w0=x0-C[i]; den=aa-b*b; T.append(((ray@w0)*b-(w0@d)*aa)/den)
                lo,hi=min(T),max(T)
                if hi-lo>.02 and hi>-.7 and lo<.7 and (ext is None or min(hi,ext[1])-max(lo,ext[0])>.5*(hi-lo)): o.append((i,q,sg,lo,hi))
    return o
def solve(x0,d,r,o,twoedge=False):
    i=np.array([z[0] for z in o]);q=np.array([z[1] for z in o]);sg=np.array([z[2] for z in o]); ra=np.stack([(h(A[a][b:b+1])@R[a].T)[0] for a,b in zip(i,q)]); rb=np.stack([(h(B[a][b:b+1])@R[a].T)[0] for a,b in zip(i,q)])
    u,v=basis(d); c=C[i]
    def tang(x,dd,rr,s):   # 視線と軸の距離 − r を画素で
        w=x-c; out=[]
        for ray in (ra,rb):
            m=np.cross(ray,dd); mn=np.linalg.norm(m,axis=1); dist=(w*m).sum(1)/mn; z=np.abs((w-(w@dd)[:,None]*dd)@np.eye(3)); z=np.linalg.norm(z,axis=1); out.append((dist*s-rr)/z*f)
        return np.r_[out[0],out[1]]
    ref=np.array([np.sign(np.cross((ra[k]+rb[k])/2,d)@(x0-c[k])) for k in range(len(i))])
    if not twoedge:
        F=lambda p:tang(x0+p[0]*u+p[1]*v,(lambda e:e/np.linalg.norm(e))(d+p[2]*u+p[3]*v),r+p[4],ref)
        s=least_squares(F,np.zeros(5),loss='soft_l1',f_scale=1.); p=s.x; dd=d+p[2]*u+p[3]*v; return x0+p[0]*u+p[1]*v,dd/np.linalg.norm(dd),r+p[4],F(p)
    res=np.zeros(2*len(i))
    for g in (1,-1):   # 側ごとに、動かない 1 本の直線
        k=sg==g; 
        if k.sum()<3: continue
        kk=np.r_[k,k]; best=None
        F=lambda p:tang(x0+p[0]*u+p[1]*v,(lambda e:e/np.linalg.norm(e))(d+p[2]*u+p[3]*v),0,ref)[kk]
        for a0 in range(0,360,60):
            s=least_squares(F,[r*np.cos(np.radians(a0)),r*np.sin(np.radians(a0)),0,0],loss='soft_l1',f_scale=1.)
            if best is None or s.cost<best.cost: best=s
        res[kk]=F(best.x)
    return res
rms=lambda e:np.median(np.abs(e))*1.4826
out=[]
for c,x0,d,r in cand:
    ok=True
    for tol in (8,5,3,3):
        o=gather(x0,d,r,tol)
        if len(o)<8: ok=False;break
        x0,d,r,e=solve(x0,d,r,o)
        if not (RMIN*.7<r<RMAX*1.5): ok=False;break
    if not ok: continue
    # 軸の上の範囲：両側がそろう写真の線分が重なる所
    o=gather(x0,d,r,3); g=np.linspace(-.7,.7,281); cov={}
    for i,q,sg,lo,hi in o: cov.setdefault((i,sg),np.zeros(281,bool)); cov[(i,sg)]|=(g>=lo)&(g<=hi)
    both=np.zeros(281); 
    for i in range(N):
        if (i,1) in cov and (i,-1) in cov: both+=cov[(i,1)]&cov[(i,-1)]
    if both.max()<4: continue
    k=both>=max(3,.3*both.max()); j=int(np.argmax(both)); a=b=j
    while a>0 and k[a-1]: a-=1
    while b<280 and k[b+1]: b+=1
    ext=(g[a],g[b]); o=gather(x0,d,r,3,ext); 
    if len(o)<8 or ext[1]-ext[0]<.03: continue
    x0,d,r,e=solve(x0,d,r,o); o=gather(x0,d,r,3,ext); x0,d,r,e=solve(x0,d,r,o); e2=solve(x0,d,r,o,True)
    # 見えているはずの写真（範囲の中央が画面の内側）と、両側がそろった写真
    vis=0;bo=0;seenv=[]
    sides={}
    for i,q,sg,lo,hi in o: sides.setdefault(i,{}).setdefault(sg,0); sides[i][sg]+=min(hi,ext[1])-max(lo,ext[0])
    for i in range(N):
        X=np.stack([x0+t*d for t in np.linspace(ext[0],ext[1],5)]); u,z=proj(i,X); ins=(z>.05)&(u[:,0]>5)&(u[:,1]>5)&(u[:,0]<W-5)&(u[:,1]<715)
        if ins.sum()<4 or np.hypot(*(u[4]-u[0]))<MINLEN: continue
        vis+=1; s=sides.get(i,{}); L0=ext[1]-ext[0]
        if s.get(1,0)>.35*L0 and s.get(-1,0)>.35*L0: bo+=1; seenv.append(i)
    # 視線の向き（軸に垂直な面内）の広がり
    if not seenv: continue
    u_,v_=basis(d); an=np.degrees(np.arctan2((C[seenv]-x0)@v_,(C[seenv]-x0)@u_))%360; an.sort(); gap=np.diff(np.r_[an,an[0]+360]).max(); 
    mid=x0+(ext[0]+ext[1])/2*d
    out.append(dict(x=mid,d=d,r=r,L=ext[1]-ext[0],n=len(o),vis=vis,both=bo,span=360-gap,cyl=rms(e),edge=rms(e2),nh=c,seen=seenv,o=o,x0=x0,ext=ext))
out.sort(key=lambda z:-z['both']); keep=[]
def same(z,y):
    w=z['x']-y['x']; t=w@y['d']; return abs(z['d']@y['d'])>.98 and np.linalg.norm(w-t*y['d'])<max(.006,.6*max(z['r'],y['r'])) and abs(t)<(z['L']+y['L'])/2
for z in out:
    if not any(same(z,y) for y in keep): keep.append(z)
import pickle; pickle.dump(keep,open(outd+'/cand.pkl','wb'))
if os.environ.get('CAND'): keep=pickle.load(open(outd+'/cand.pkl','rb'))
print('確かめる候補',len(keep))
# ---- 検証：写真ごとに「軸に平行で、基準の軸から距離 h の接平面の線に、輪郭があるか」E_i(h) を 1 度だけ表にする。
#   円柱        E_i(n_i·Δ + r) と E_i(n_i·Δ − r)    （3 変数 Δ2・r）
#   動かない稜 2 本  E_i(n_i·Δ1) と E_i(n_i·Δ2)      （4 変数）
#  どちらも点数は Σ √(E·E)。同じ表を引くだけなので、公平に比べられる。金属の反射の境目（円柱の内側の線）は、外側の輪郭より点数が低い
T_MIN=float(os.environ.get('TMIN','2.0')); NEST=1.35; LIFT=1.5
HS=.0005; HM=.07; hs=np.arange(-HM,HM+HS/2,HS); NB=4; NT=24
grays={}
def gray(i):
    if i not in grays:
        g=cv2.imread(os.path.join(scan,names[i])); g=cv2.resize(g,(W,g.shape[0]*W//g.shape[1]),interpolation=cv2.INTER_AREA); grays[i]=cv2.GaussianBlur(cv2.cvtColor(g,cv2.COLOR_BGR2GRAY),(0,0),.8).astype(np.float32)
    return grays[i]
def table(i,x0,d,ext):
    L0=ext[1]-ext[0]; ts=np.linspace(ext[0]+.06*L0,ext[1]-.06*L0,NB*NT); w=x0-C[i]; w=w-(w@d)*d; D=np.linalg.norm(w)
    if D<.12: return None
    w=w/D; t=np.cross(d,w); sa=hs/D; ca=np.sqrt(1-sa*sa); Tn=ca[:,None]*w+sa[:,None]*t; base=x0-w*D+(D*ca)[:,None]*Tn
    X=(base[:,None]+ts[None,:,None]*d); u,z=proj(i,X.reshape(-1,3)); u=u.reshape(len(hs),-1,2); z=z.reshape(len(hs),-1)
    if z.min()<.05: return None
    c=u[len(hs)//2]; H0=720
    if (c<3).any() or (c[:,0]>W-4).any() or (c[:,1]>H0-4).any() or np.hypot(*(c[-1]-c[0]))<MINLEN: return None
    g=gray(i); v=cv2.remap(g,u[...,0].astype(np.float32),u[...,1].astype(np.float32),1,borderMode=cv2.BORDER_REPLICATE)
    pp=np.hypot(*(u[-1]-u[0]).mean(0))/(len(hs)-1); k=max(1,int(round(1/pp)))       # 1 画素ぶんの差
    dv=np.zeros_like(v); dv[k:-k]=v[2*k:]-v[:-2*k]; b=dv.reshape(len(hs),NB,NT); G=np.abs(b.mean(2)); Ab=np.abs(b).mean(2); e=(G/(Ab+2)*np.clip(G/8,0,1)).mean(1)
    # その場の山だけを残し、±1 画素（か 0.5 mm）の幅を持たせる
    ph=max(2,int(round(3/pp))); e=np.where(e>=dil(e,ph)-1e-6,e,0); e=dil(e,max(1,int(round(1/pp))))
    n=ca[:,None]*t-sa[:,None]*w     # 距離 h の接平面の法線（軸の側から外へ）。Δ だけ動いた軸の距離は n·Δ
    return e,t,pp
def dil(e,k): return np.max([np.roll(e,j) for j in range(-k,k+1)],0)
def compare(x0,d,r0,ext):
    T=[(i,)+q for i in range(N) for q in [table(i,x0,d,ext)] if q is not None]
    if len(T)<10: return None
    E=np.array([q[1] for q in T]); u,v=basis(d); n=np.array([[q[2]@u,q[2]@v] for q in T]); m=len(T); I=np.arange(m)
    look=lambda h:E[I.reshape((-1,)+(1,)*(h.ndim-1)),np.clip(np.round((h+HM)/HS).astype(int),0,len(hs)-1)]*(np.abs(h)<HM)
    g=np.arange(-.03,.0301,.0015); gx,gy=np.meshgrid(g,g); D2=np.c_[gx.ravel(),gy.ravel()]; nd=n@D2.T
    rs=np.arange(.004,.045,.001); pk=[]
    for r in rs: q=np.sqrt(look(nd+r)*look(nd-r)).mean(0); k=int(q.argmax()); pk.append((q[k],r,D2[k]))
    chance=float(np.median([q[0] for q in pk])); best=max(pk,key=lambda q:q[0])     # chance：この場所の模様なら、でたらめな円柱でもこれくらい合う
    # 入れ子：いちばん合う円柱をすっぽり含む、もう 1 つの山があれば外側を採る（内側は反射の境目。輪郭は必ずいちばん外）
    for q in pk[::-1]:
        if q[1]>best[1]+.002 and q[1]<2.6*best[1] and np.hypot(*(q[2]-best[2]))<=q[1]-best[1]+.0025 and q[0]>.65*best[0] and q[0]>NEST*chance and all(q[0]>=y[0] for y in pk if abs(y[1]-q[1])<.0025): best=q; break
    s0,r,dl=best
    for st in (.0005,.00025):
        for a in np.arange(-3,4)*st:
            for b in np.arange(-3,4)*st:
                for c in np.arange(-3,4)*st:
                    q=n@(dl+[a,b]); s=np.sqrt(look(q+r+c)*look(q-r-c)).mean()
                    if s>s0: s0,nb=s,(dl+[a,b],r+c)
        if 'nb' in dir() or True:
            try: dl,r=nb
            except NameError: pass
    q=n@dl; each=np.sqrt(look(q+r)*look(q-r)); seen=[T[k][0] for k in range(m) if each[k]>.3]
    # 円柱と「動かない 2 本の稜」：ある向きの写真で決め、別の向きの写真で採点する（稜も、狭い向きの範囲なら円柱の輪郭をまねできるため）。稜は、軸から 1.3 r 以内
    st=max(.0005,r/14); g=np.arange(-1.3*r,1.3*r+st/2,st); gx,gy=np.meshgrid(g,g); D3=np.c_[gx.ravel(),gy.ravel()]; D3=D3[np.hypot(*D3.T)<=1.3*r]+dl; A=np.sqrt(look(n@D3.T)); far=np.hypot(D3[:,None,0]-D3[None,:,0],D3[:,None,1]-D3[None,:,1])>=.7*r
    near_=D3[np.hypot(*(D3-dl).T)<=.5*r]; rr=np.arange(.75*r,1.26*r,st/2); nq=n@near_.T; Cy=np.stack([np.sqrt(look(nq+a)*look(nq-a)) for a in rr],2).reshape(m,-1); rk=np.argsort(np.argsort(np.arctan2(n[:,1],n[:,0]))); half=(rk*4//m)%2==0;   # 見る向きの順に 4 つに分け、1・3 番目で決めて 2・4 番目で採点（と、その逆）
    s0=se=0.; ci=np.zeros(m); ei=np.zeros(m)
    for tr in (half,~half):
        ci[~tr]=Cy[~tr][:,Cy[tr].mean(0).argmax()]; Gm=A[tr].T@A[tr]; Gm[~far]=0; a,b=np.unravel_index(Gm.argmax(),Gm.shape); ei[~tr]=A[~tr][:,a]*A[~tr][:,b]
    # 写真ごとの点数の差の検定（隠れて見えない写真は差が 0 になるだけで、結論を薄めない）
    s0,se=ci.mean(),ei.mean(); df=ci-ei; tv=float(df.mean()/(df.std()/np.sqrt(m)+1e-6))
    return s0,se,best[0],r,x0+dl[0]*u+dl[1]*v,seen,[q_[0] for q_ in T],each,chance,tv
def grid(z):
    """すぐ近く（6 r か 6 cm）に並ぶ、平行で軸の違う候補の数。格子・すのこ・縞は多い"""
    c=0
    for y in cands:
        w=y['x']-z['x']; t=w@z['d']; o=np.linalg.norm(w-t*z['d']); c+=abs(y['d']@z['d'])>.99 and .7*z['r']<o<max(.06,4*z['r']) and abs(t)<(y['L']+z['L'])/2
    return c
cands=[dict(x=z['x'],d=z['d'],L=z['L']) for z in keep]
# ---- 陰影：軸に沿って一様な写真（ざらざらの写真は、手前の物に隠れているか一様でない面）だけで、断面の明暗の変化が狭い幅に集まるか
SMOOTH=.45; CONC=.28
def shade(z):
    """(なめらかな写真の割合, いちばん急な 12 % の幅に集まる明暗の変化の割合の中央)"""
    x0,d,r,ext=z['x0'],z['d'],z['r'],z['ext']; ss=np.linspace(-1.2,1.2,97); inn=np.abs(ss)<=.85; L0=ext[1]-ext[0]; ts=np.linspace(ext[0]+.12*L0,ext[1]-.12*L0,48); n=0; cc=[]
    for i in z['views']:
        w=x0-C[i]; w=w-(w@d)*d; D=np.linalg.norm(w)
        if D<1.5*r: continue
        w/=D; t=np.cross(d,w); sa=ss*r/D; ca=np.sqrt(1-sa*sa); Tn=ca[:,None]*w+sa[:,None]*t; X=x0-w*D+(D*ca)[:,None]*Tn
        u,q=proj(i,(X[:,None]+ts[None,:,None]*d).reshape(-1,3)); u=u.reshape(len(ss),-1,2).astype(np.float32)
        if np.hypot(*(u[-1]-u[0]).mean(0))/1.2<12: continue
        v=np.log(cv2.remap(gray(i),u[...,0],u[...,1],1)+6); p=np.median(v,1); k0=v[inn]-p[inn,None]; k0=k0-np.median(k0,0); n+=1
        if np.median(np.abs(k0))>.05 or np.ptp(p[inn])<.15: continue
        tv=np.abs(np.diff(p[inn])); cc.append(np.convolve(tv,np.ones(int(round(.12*len(tv)))),'valid').max()/tv.sum())
    return (len(cc)/n,float(np.median(cc))) if n>=12 and len(cc)>=6 else (0.,1.)
# ---- 親の形に埋まっている物は円柱ではない（床板の木目、面に貼ったラベル、箱の中の偶然の一致）。面に置いた本物の円柱なら、軸は面から r だけ離れる（面に半分埋まった丸棒は見落とす）。床は floor.txt、箱は box.txt
FLOOR=float(open(hout+'/floor.txt').read()) if os.path.exists(hout+'/floor.txt') else None
HULL=None
if os.path.exists(hout+'/box.txt'):
    from scipy.spatial import ConvexHull
    HULL=ConvexHull(np.loadtxt(hout+'/box.txt')).equations
def buried(z):
    X=z['x0']+np.outer(np.linspace(z['ext'][0],z['ext'][1],9),z['d'])
    if FLOOR is not None and np.median(X[:,1])-FLOOR<.75*z['r']: return '床'
    if HULL is not None and np.median((X@HULL[:,:3].T+HULL[:,3]).max(1))<.75*z['r']: return '箱の面か中'
    return ''
good=[]
for z in keep:
    x0,d,ext=z['x0'],z['d'],z['ext']; q=compare(x0,d,z['r'],ext)
    if q is None: continue
    sc,se,raw,r,x1,seen,vis,each,ch,tv=q; x1=x1+((x0-x1)@d)*d; u_,v_=basis(d); an=np.sort(np.degrees(np.arctan2((C[seen]-x1)@v_,(C[seen]-x1)@u_))%360) if seen else np.zeros(1); span=360-np.diff(np.r_[an,an[0]+360]).max()
    z.update(x=x1+(ext[0]+ext[1])/2*d,x0=x1,r=r,both=len(seen),vis=len(vis),span=span,cyl=sc,edge=se,lift=raw/ch,t=tv,seen=seen,each=each,views=vis); good.append(z)
good.sort(key=lambda z:-z['lift']); keep=[]
for z in good:
    if not any(same(z,y) for y in keep): keep.append(z)
print('%-3s %-20s %-20s %6s %5s %9s %5s %5s %5s'%('番','中心[mm]','向き','半径','長さ','両側/可視','範囲°','円柱','稜')+' 偶然比')
for n,z in enumerate(keep):
    z['grid']=grid(z); z['smooth'],z['conc']=shade(z); base=z['both']>=6 and z['vis']>=12 and z['span']>90 and z['lift']>LIFT and z['grid']<4
    # 陰影が読めるなら陰影で、読めない（つやも明暗もない）なら輪郭の検定で決める。陰影で角と出た物は、輪郭が合っても円柱としない
    z['how']='陰影' if z['smooth']>SMOOTH else '輪郭'; z['in']=buried(z); z['ok']=base and not z['in'] and (z['conc']<CONC if z['how']=='陰影' else z['cyl']>.1 and z['t']>T_MIN and z['conc']>=1)
    if n<int(os.environ.get('SHOW','14')) or z['ok']: print('%-3d %-20s %-20s %6.1f %5.0f %4d/%-4d %5.0f %5.3f %5.3f %s'%(n,np.round(z['x']*1e3).astype(int),np.round(z['d'],2),z['r']*1e3,z['L']*1e3,z['both'],z['vis'],z['span'],z['cyl'],z['edge'],'%.2f 並び %d t %.1f なめらか %.2f 集まり %.2f %s '%(z['lift'],z['grid'],z['t'],z['smooth'],z['conc'],z['in'] or z['how'])+('★円柱' if z['ok'] else '')))
print('円柱',sum(z['ok'] for z in keep),'/ 調べた候補',len(keep))
import pickle; pickle.dump([{k:v for k,v in z.items() if k!='o'} for z in keep],open(outd+'/cyl.pkl','wb'))

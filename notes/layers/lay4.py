# 2層の重なりの判定で切り抜きの解像度を上げる： lay.py <名前> <枚数>
# 観測 I = a*F + (1-a)*s*B。B（奥の層）は他の写真から予測。s は影（色によらず同じ比率で暗くなる）
from com import *
import scipy.sparse as sp,scipy.sparse.linalg as sl
REC.update({'盆栽':('syn/B1/','syn/oB1',3.),'生け花':('syn/I1/','syn/oI1',3.)})
name=sys.argv[1];o=Rec(name);syn=o.D.startswith('syn');floor=float(open(o.O+'/floor.txt').read().split()[0]);out='w/lay4_'+o.O.replace('/','_');res={};add=lambda k,v:res.setdefault(k,[]).append(v)
VW=np.unique(np.linspace(0,len(o.P)-1,min(int(sys.argv[2]),len(o.P))).astype(int));R0=np.abs(o.G[0]-o.c).max(0)*1.15
if syn: T=np.load(o.D+'truth.npz');tv=np.concatenate([T[k] for k in T.files if k.endswith('|V')]);o.c=(tv.max(0)+tv.min(0))/2;R0=(tv.max(0)-tv.min(0))/2*1.12;TZ=np.load(o.D+'z.npy')
# --- 1) 今の案：色の領域 → 粗い立体（p2.py と同じ）
def feat(i): k=o.ob[:,0]==i;return (o.ob[k,1]+.5)*s-.5,(o.ob[k,2]+.5)*s-.5,o.ob[k,3:]
def mask(i):
    u,v,X=feat(i);fg=(np.abs(X-o.c)<R0).all(1)&(X[:,1]>floor+.008);im=o.img(i);lb,n=slic(im,16);lab=cv2.cvtColor(im,cv2.COLOR_BGR2LAB);c=np.bincount(lb.ravel(),minlength=n).clip(1);m=np.stack([np.bincount(lb.ravel(),lab[...,k].ravel().astype(float),n)/c for k in range(3)],1)
    e=np.unique(np.concatenate([np.c_[lb[:,:-1].ravel(),lb[:,1:].ravel()],np.c_[lb[:-1].ravel(),lb[1:].ravel()]]),axis=0);e=e[e[:,0]!=e[:,1]];li=lb[v.astype(int).clip(0,H-1),u.astype(int).clip(0,W-1)]
    w=np.exp(-np.linalg.norm(m[e[:,0]]-m[e[:,1]],axis=1)/6)+1e-4;g=sp.coo_matrix((w,(e[:,0],e[:,1])),(n,n));g=g+g.T;d=np.bincount(li,minlength=n)*1.;y=np.bincount(li,fg*2.-1,n)
    return sl.spsolve((sp.diags(np.asarray(g.sum(1)).ravel()+d+1e-6)-g).tocsc(),y)[lb]>0
iou=lambda a,b:100*(a&b).sum()/max(1,(a|b).sum());N=72;ax=[np.linspace(o.c[k]-R0[k],o.c[k]+R0[k],N) for k in range(3)];ax[1]=np.linspace(max(floor,o.c[1]-R0[1]),o.c[1]+R0[1],N);X=np.stack(np.meshgrid(*ax,indexing='ij'),-1).reshape(-1,3);vx=max(a[1]-a[0] for a in ax)
def hull(ms,th):
    a=np.zeros(len(X));b=np.zeros(len(X))
    for i,m in ms.items(): u,v,q=o.proj(X,i);k=(u>1)&(v>1)&(u<W-2)&(v<H-2)&(q>.05);b[k]+=1;a[k]+=m[v[k].astype(int),u[k].astype(int)]
    return (a>=th*b)&(b>=len(ms)*.4)
def shade(h,i,grow=0):
    u,v,q=o.proj(X[h],i);r=int(np.ceil(vx*o.K[0]/np.median(q)/2))+1+grow;m=np.zeros((H,W),np.uint8);k=(u>1)&(v>1)&(u<W-2)&(v<H-2);m[v[k].astype(int),u[k].astype(int)]=1;return cv2.dilate(m,np.ones((2*r+1,)*2))>0
cf=out+'_c.pkl'
if os.path.exists(cf): ms,h=pickle.load(open(cf,'rb'))
else:
    ms={i:mask(i) for i in VW};h=hull(ms,.6);q={i:iou(shade(h,i),ms[i]) for i in ms};c=np.median(list(q.values()));k={i:ms[i] for i in ms if q[i]>=c-12};h=hull(k if len(k)>7 else ms,.65);pickle.dump((ms,h),open(cf,'wb'))
S={i:shade(h,i,6) for i in VW}   # この外は必ず背景。余裕 6 画素
# --- 2) 奥の層の予測：他の写真の「物でない所」だけから。床の面か、奥の壁の深さ
img={i:cv2.cvtColor(o.img(i),cv2.COLOR_BGR2Lab) for i in VW};F32={i:o.img(i).astype(np.float32) for i in VW}
def back(i):
    y,x=np.nonzero(cv2.dilate(S[i].astype(np.uint8),np.ones((41,41))));ry=o.ray(x.astype(float),y.astype(float))@o.R[i].T;zf=np.where(ry[:,1]<-.03,(floor-o.t[i][1])/ry[:,1],99.);nb=sorted([j for j in VW if j!=i],key=lambda j:np.linalg.norm(o.t[j]-o.t[i]))[:16]
    def look(Xw):
        a=np.full((len(nb),len(x),3),np.nan,np.float32)
        for n,j in enumerate(nb):
            u,v,q=o.proj(Xw,j);k=(q>.05)&(u>2)&(v>2)&(u<W-3)&(v<H-3);ui,vi=np.where(k,u,0),np.where(k,v,0);k&=~S[j][vi.astype(int),ui.astype(int)];L_=len(ui);p_=-L_%512;sh=lambda q:np.pad(q.astype(np.float32),(0,p_)).reshape(-1,512);c=cv2.remap(F32[j],sh(ui),sh(vi),1).reshape(-1,3)[:L_];a[n,k]=c[k]
        return a
    def sc(a): # 写真どうしの合い方（明るさの比は写真ごとに自由）
        n=np.isfinite(a[...,0]).sum(0);ix=np.maximum(n-1,0)//2;md=lambda q:np.take_along_axis(np.sort(q,0),ix[None,:,None],0)[0];m=md(a);d=md(np.abs(a-m)).mean(1)*1.48;d=np.where(np.isfinite(d),d,99.);return m,np.where(n>=3,d,99.),n
    B=np.full((H,W,3),np.nan,np.float32);E=np.full((H,W),99.,np.float32);C=[(zf<2.5,zf)]+[(zf>1.0,np.full(len(x),z)) for z in(1.1,1.3,1.6,2.,2.6,3.5)]
    for k,z in C:
        if not k.any(): continue
        m,d,n=sc(look(o.t[i]+ry*z[:,None]));b=np.full((H,W,3),np.nan,np.float32);e=np.full((H,W),99.,np.float32);b[y,x]=m;e[y,x]=np.where(k,d,99);w=(e<90).astype(np.float32);ea=np.where(w>0,cv2.boxFilter(np.where(e<90,e,0),-1,(15,15))/np.maximum(cv2.boxFilter(w,-1,(15,15)),1e-3),99);t=ea<E;E[t]=ea[t];B[t]=b[t]
    return B,E
def decide(i):
    B,E=back(i);I=F32[i];ok=np.isfinite(B[...,0])&(E<12);Bz=np.where(ok[...,None],B,0);w=ok.astype(np.float32);bx=lambda a,r:cv2.boxFilter(a,-1,(r,r),normalize=False);nz=4+.04*I.mean(2)+.6*np.minimum(E,15);W3=np.maximum(bx(w,3),1)
    c1=bx(((I-Bz)**2).sum(2)/nz**2*w,3)/W3/3
    # 影：色によらず同じ比 g で暗く、しかも奥の模様がそのまま見える（7x7 の相関）
    g=np.clip(bx((I*Bz).sum(2)*w,7)/(bx((Bz*Bz).sum(2)*w,7)+1),0,1.5);r2=bx(((I-g[...,None]*Bz)**2).sum(2)/nz**2*w,3)/W3/3
    n=np.maximum(bx(w,7),1);L1,L2=I.mean(2)*w,Bz.mean(2)*w;m1,m2=bx(L1,7)/n,bx(L2,7)/n;v1,v2=bx(L1*L1,7)/n-m1*m1,bx(L2*L2,7)/n-m2*m2;cr=(bx(L1*L2,7)/n-m1*m2)/np.sqrt((v1+6)*(v2+6))
    sh=ok&(r2<2)&(cr>.45)&(g>.2)&(g<1.02);
    c2=np.where(sh,np.minimum(c1,1.),c1);flat=(v1<30)&(v2<30);see=ok&(c2<1.6)&((cr>.4)|(flat&(c1<1.2)))   # see：奥の模様が実際に見えている
    ring=ok&~S[i];core=ok&(cv2.erode((ms[i]&S[i]).astype(np.uint8),np.ones((9,9)))>0);hit=(see|(c2<2.5))[ring].mean() if ring.sum()>300 else 0.;bad=see[core].mean() if core.sum()>100 else 0.
    return ok,c1,c2,g,B,E,see,hit,bad
def refine(i):
    ok,c1,c2,g,B,E,see,hit,bad=decide(i);inn=S[i];tr_=hit>.75;add('自己採点：背景を背景と言えた%',100*hit);add('自己採点：物を背景と誤る%',100*bad);add('2層を採用した写真%',100.*tr_)
    see=cv2.morphologyEx(see.astype(np.uint8),cv2.MORPH_OPEN,np.ones((2,2)))>0
    if tr_: L=inn&~see&(~ok|(c2>2)|ms[i]);sf=inn&ok&(cv2.erode((c2>6).astype(np.uint8),np.ones((3,3)))>0);q=np.where(~inn|(see&(c2<1.3)),0,np.where(see,2,np.where(sf&ms[i],1,np.where((ok&(c2>2.5))|ms[i],3,2))))
    else: L=ms[i]&inn;k=np.ones((5,5));sf=cv2.erode(L.astype(np.uint8),np.ones((9,9)))>0;q=np.where(~inn|~(cv2.dilate(L.astype(np.uint8),np.ones((13,13)))>0),0,np.where(sf,1,np.where(L,3,2)))
    y,x=np.nonzero(inn);a,b,e,f=max(y.min()-40,0),y.max()+40,max(x.min()-40,0),x.max()+40;qq=q.astype(np.uint8)[a:b,e:f].copy();im=cv2.bilateralFilter(o.img(i)[a:b,e:f],5,18,2);G=L
    try: cv2.grabCut(im,qq,None,np.zeros((1,65)),np.zeros((1,65)),3,cv2.GC_INIT_WITH_MASK);G=np.zeros((H,W),bool);G[a:b,e:f]=(qq&1)>0;G&=inn
    except cv2.error: pass
    if G.sum()<.4*L.sum(): G=L
    n,lb,st,_=cv2.connectedComponentsWithStats(G.astype(np.uint8),connectivity=8);return (ok,c1,c2,g,B,E),L,(st[lb,4]>=12)&G
grid={}
val=[i for i in VW] if syn else list(VW[::4]);keep={};TH=(('2層の判定（影を見ない）',1),('2層の判定＋影',2))
def truth(i):
    if syn: k=int(o.P[i][0][-8:-4]);return cv2.resize((TZ[k]>0).astype(np.float32),(W,H),interpolation=cv2.INTER_AREA)>.5
    return o.depth(i)>0
el=lambda r:cv2.getStructuringElement(2,(r,r))
def score(nm,m,M):
    gap=(cv2.morphologyEx(M.astype(np.uint8),cv2.MORPH_CLOSE,el(31))>0)&~M;add(nm+'｜一致%',iou(m,M));add(nm+'｜すき間の埋まり%',100*(gap&m).sum()/max(1,gap.sum()));add(nm+'｜物の抜け%',100*(M&~m).sum()/M.sum());add(nm+'｜物の外の余分%',100*(m&~M&~gap).sum()/M.sum())
    eg=lambda a:cv2.morphologyEx(a.astype(np.uint8),cv2.MORPH_GRADIENT,np.ones((3,3)))>0;d=cv2.distanceTransform((~eg(m)).astype(np.uint8),2,5);add(nm+'｜輪郭のずれ 画素',d[eg(M)].mean())
el=lambda r:cv2.getStructuringElement(2,(r,r))
for ps in(1,2):
    P2={i:refine(i) for i in VW};t='%d巡目 '%ps
    for i in val:
        M=truth(i)
        if M.sum()<1500: continue
        keep[i]=P2[i][0];grid[i]=P2[i][1:]
        if ps==1:
            score('色の領域（1枚）',ms[i],M)
            inn=S[i];y,x=np.nonzero(inn);a,b,e,f=max(y.min()-5,0),y.max()+5,max(x.min()-5,0),x.max()+5
            q0=np.where(~inn,0,np.where(shade(h,i),3,2)).astype(np.uint8)[a:b,e:f].copy();cv2.grabCut(cv2.bilateralFilter(o.img(i)[a:b,e:f],5,18,2),q0,None,np.zeros((1,65)),np.zeros((1,65)),3,cv2.GC_INIT_WITH_MASK);G0=np.zeros((H,W),bool);G0[a:b,e:f]=(q0&1)>0;score('色の分布だけ',G0,M)
        add(t+'奥の層が見えた割合%',100*(keep[i][0]&S[i]).sum()/S[i].sum());score(t+'2層の判定だけ',P2[i][1],M);score(t+'2層＋色',P2[i][2],M)
    mm={i:P2[i][2] for i in VW}
    if ps==1:   # 細かくした切り抜きで立体を作り直し、「物かもしれない範囲」を狭める
        N=130;ax=[np.linspace(o.c[k]-R0[k],o.c[k]+R0[k],N) for k in range(3)];ax[1]=np.linspace(max(floor,o.c[1]-R0[1]),o.c[1]+R0[1],N);X=np.stack(np.meshgrid(*ax,indexing='ij'),-1).reshape(-1,3);vx=max(a[1]-a[0] for a in ax);dl={i:cv2.dilate(m.astype(np.uint8),np.ones((5,5)))>0 for i,m in mm.items()};h=hull(dl,.6);S1=S;S={i:shade(h,i,4)&S1[i] for i in VW}
show(name,res)
pickle.dump((ms,h,S,mm,None),open(out+'.pkl','wb'))
i=min(keep,key=lambda i:abs(S[i].sum()-np.quantile([S[k].sum() for k in keep],.8)));M=truth(i);im=o.img(i);cut=lambda m:np.where(m[...,None],im,(255,200,255)).astype(np.uint8);y,x=np.nonzero(S[i]);a,b,e,f=max(y.min()-8,0),y.max()+8,max(x.min()-8,0),x.max()+8
g=(np.clip(keep[i][3],0,1.2)/1.2*255).astype(np.uint8);cv2.imwrite(out+'.jpg',np.hstack([v[a:b,e:f] for v in(im,cut(M),cut(ms[i]),np.nan_to_num(keep[i][4]).clip(0,255).astype(np.uint8),cut(grid[i][0]),cut(grid[i][1]))]))

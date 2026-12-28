# 2層の重なりの判定で切り抜きの解像度を上げる： lay.py <名前> <枚数>
# 観測 I = a*F + (1-a)*s*B。B（奥の層）は他の写真から予測。s は影（色によらず同じ比率で暗くなる）
from com import *
import scipy.sparse as sp,scipy.sparse.linalg as sl
REC.update({'盆栽':('syn/B1/','syn/oB1',3.),'生け花':('syn/I1/','syn/oI1',3.)})
name=sys.argv[1];o=Rec(name);syn=o.D.startswith('syn');floor=float(open(o.O+'/floor.txt').read().split()[0]);out='w/lay_'+o.O.replace('/','_');res={};add=lambda k,v:res.setdefault(k,[]).append(v)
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
    y,x=np.nonzero(S[i]);ry=o.ray(x.astype(float),y.astype(float))@o.R[i].T;zf=np.where(ry[:,1]<-.03,(floor-o.t[i][1])/ry[:,1],99.);nb=sorted([j for j in VW if j!=i],key=lambda j:np.linalg.norm(o.t[j]-o.t[i]))[:16]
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
    B,E=back(i);I=F32[i];ok=np.isfinite(B[...,0])&(E<40);Bz=np.where(ok[...,None],B,0);w=ok.astype(np.float32);bx=lambda a,r:cv2.boxFilter(a,-1,(r,r),normalize=False);nz=4+.04*I.mean(2)+.6*np.minimum(E,15)
    def stat(shadow):
        # 影の比 s：5x5 の最小二乗、色によらず1つ。0.2〜1.25 に限る。χ²＝残差/雑音
        num=bx((I*Bz).sum(2)*w,5);den=bx((Bz*Bz).sum(2)*w,5)+1;g=np.clip(num/den,.2,1.25) if shadow else 1.
        r=((I-(g if np.isscalar(g) else g[...,None])*Bz)**2).sum(2)/nz**2*w;return bx(r,3)/np.maximum(bx(w,3),1)/3,g
    return ok,stat(False)[0],*stat(True),B,E
grid={}
val=[i for i in VW] if syn else list(VW[::4]);keep={};TH=(('2層の判定（影を見ない）',1),('2層の判定＋影',2))
def truth(i):
    if syn: k=int(o.P[i][0][-8:-4]);return cv2.resize((TZ[k]>0).astype(np.float32),(W,H),interpolation=cv2.INTER_AREA)>.5
    return o.depth(i)>0
el=lambda r:cv2.getStructuringElement(2,(r,r))
def score(nm,m,M):
    gap=(cv2.morphologyEx(M.astype(np.uint8),cv2.MORPH_CLOSE,el(31))>0)&~M;add(nm+'｜一致%',iou(m,M));add(nm+'｜すき間の埋まり%',100*(gap&m).sum()/max(1,gap.sum()));add(nm+'｜物の抜け%',100*(M&~m).sum()/M.sum());add(nm+'｜物の外の余分%',100*(m&~M&~gap).sum()/M.sum())
    eg=lambda a:cv2.morphologyEx(a.astype(np.uint8),cv2.MORPH_GRADIENT,np.ones((3,3)))>0;d=cv2.distanceTransform((~eg(m)).astype(np.uint8),2,5);add(nm+'｜輪郭のずれ 画素',d[eg(M)].mean())
for i in val:
    M=truth(i)
    if M.sum()<1500: continue
    t0=time.time();ok,c1,c2,g,B,E=decide(i);add('秒/枚',time.time()-t0);keep[i]=(ok,c1,c2,g,B,E);inn=S[i]
    score('色の領域（1枚）',ms[i],M);score('粗い立体の影',shade(h,i),M)
    for t in(2.,3.,5.): score('2層・影なし χ²>%g'%t,inn&(~ok|(c1>t)),M);score('2層・影あり χ²>%g'%t,inn&(~ok|(c2>t)),M)
    # 2層の判定を種にして、色の分布で細部を決める（元の解像度）
    L=inn&(~ok|(c2>3));sure_b=(ok&(c2<1.3))|~inn;sure_f=cv2.erode((inn&ok&(c2>8)).astype(np.uint8),np.ones((3,3)))>0;q=np.where(~inn|sure_b,0,np.where(sure_f,1,np.where(L,3,2))).astype(np.uint8);y,x=np.nonzero(inn);a,b,e,f=max(y.min()-5,0),y.max()+5,max(x.min()-5,0),x.max()+5;qq=q[a:b,e:f].copy()
    try: cv2.grabCut(cv2.bilateralFilter(o.img(i)[a:b,e:f],5,18,2),qq,None,np.zeros((1,65)),np.zeros((1,65)),3,cv2.GC_INIT_WITH_MASK);G=np.zeros((H,W),bool);G[a:b,e:f]=(qq&1)>0
    except cv2.error: G=L
    score('2層＋影＋色の分布',G,M);grid[i]=(L,G)
    q0=np.where(~inn,0,np.where(shade(h,i),3,2)).astype(np.uint8)[a:b,e:f].copy();cv2.grabCut(cv2.bilateralFilter(o.img(i)[a:b,e:f],5,18,2),q0,None,np.zeros((1,65)),np.zeros((1,65)),3,cv2.GC_INIT_WITH_MASK);G0=np.zeros((H,W),bool);G0[a:b,e:f]=(q0&1)>0;score('色の分布だけ',G0,M)
print('奥の層が予測できた画素（粗い切り抜きの中）%%: %.0f'%(100*np.median([(keep[i][0]&S[i]).sum()/S[i].sum() for i in keep])));show(name,res)
pickle.dump((ms,h,S,grid,{i:keep[i][2:4] for i in keep}),open(out+'.pkl','wb'))
i=min(keep,key=lambda i:abs(S[i].sum()-np.quantile([S[k].sum() for k in keep],.8)));M=truth(i);im=o.img(i);cut=lambda m:np.where(m[...,None],im,(255,200,255)).astype(np.uint8);y,x=np.nonzero(S[i]);a,b,e,f=max(y.min()-8,0),y.max()+8,max(x.min()-8,0),x.max()+8
g=(np.clip(keep[i][3],0,1.2)/1.2*255).astype(np.uint8);cv2.imwrite(out+'.jpg',np.hstack([v[a:b,e:f] for v in(im,cut(M),cut(ms[i]),np.nan_to_num(keep[i][4]).clip(0,255).astype(np.uint8),cut(grid[i][0]),cut(grid[i][1]))]))

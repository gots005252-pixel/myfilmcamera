# 網目：手前の網と奥の面の2層。網の面にそろえると、網は写真どうしで同じ、穴は奥がずれて食い違う → 分散の検定（F 検定）で穴を決める
import numpy as np,cv2
rng=np.random.default_rng(0);f=700.*1.35;S=1200;half=.012;px=2*half/S  # 網の面 24mm 角を 0.02mm 刻みの正解で
g=np.linspace(-half,half,S);X,Y=np.meshgrid(g,g)
def mesh(x,y,p=.00248,w=.0006): a=(x+y)/2**.5;b=(x-y)/2**.5;return (np.abs((a/p)%1-.5)>.5-w/p/2)|(np.abs((b/p)%1-.5)>.5-w/p/2)
tx=cv2.GaussianBlur(rng.normal(0,1,(900,900)).astype(np.float32),(0,0),9);tx/=tx.std();fr=cv2.GaussianBlur(rng.normal(0,1,(900,900)).astype(np.float32),(0,0),4);fr/=fr.std()
def smp(t,x,y): return cv2.remap(t,((x/.09+.5)*900).astype(np.float32),((y/.09+.5)*900).astype(np.float32),1)
def view(i,n,gapz,dist,contrast,front):
    az=2*np.pi*i/n+.3;r=np.radians(rng.uniform(5,28));C=dist*np.array([np.sin(r)*np.cos(az),np.sin(r)*np.sin(az),np.cos(r)]);pit=dist/f   # 1画素の大きさ
    ox,oy=rng.uniform(-.5,.5,2)*pit;ss=5;n_=int(2*half/pit)+4;u=(np.arange(n_*ss)/ss-n_/2)*pit;U,V=np.meshgrid(u+ox,u+oy)
    m=mesh(U,V);k=(-gapz-C[2])/(0-C[2]);bx,by=C[0]+(U-C[0])*k,C[1]+(V-C[1])*k;I=np.where(m,front+4*smp(fr,U,V),60+contrast*smp(tx,bx,by));I=cv2.GaussianBlur(cv2.resize(I.astype(np.float32),(n_,n_),interpolation=cv2.INTER_AREA),(0,0),.6)+rng.normal(0,3,(n_,n_));e=rng.normal(0,.2,2)*pit
    return lambda x,y:cv2.remap(I.astype(np.float32),((x-ox+e[0])/pit+n_/2-.5).astype(np.float32),((y-oy+e[1])/pit+n_/2-.5).astype(np.float32),cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE)
tr=mesh(X,Y);c=slice(120,-120);iou=lambda a:100*(a&tr)[c,c].sum()/(a|tr)[c,c].sum()
def otsu(a): b=np.clip((a-np.percentile(a,1))/(np.percentile(a,99)-np.percentile(a,1))*255,0,255).astype(np.uint8);t,_=cv2.threshold(b,0,255,cv2.THRESH_OTSU);return b<=t
print('網の線 0.6mm、間隔 2.48mm、奥まで 24mm。一致＝網の線の形が正解と重なる割合')
for nm,front,con in(('網が奥より暗い',35,14),('網と奥の明るさが同じ',60,20)):
    for dist in(.35,.6):
        r={}
        for t in range(3):
            A=np.stack([v(X,Y) for v in(view(i,16,.024,dist,con,front) for i in range(16))])
            for n in(1,4,8,16):
                a=A[:n];r.setdefault((n,'平均'),[]).append(max(iou(otsu(a.mean(0))),iou(~otsu(a.mean(0)))))
                if n>1: q=cv2.GaussianBlur(a.var(0,ddof=1),(0,0),.0002/px/2);r.setdefault((n,'分散'),[]).append(iou(otsu(np.log(q+1))))
        print(nm,'距離 %.0fcm（1画素 %.2fmm）:'%(dist*100,dist/f*1000),'、'.join('%d枚 %s %.0f%%'%(*k,np.mean(v)) for k,v in r.items()),flush=True)
# 層の数：奥行きごとの一致の山を、雑音と区別して数える（1〜3層）
print('層の数の判定（各40回）')
def scene(K):
    zs=np.sort(rng.choice(np.arange(0,.05,.008),K,replace=False));T=[rng.normal(0,1,(260,260)).astype(np.float32) for _ in zs];T=[cv2.GaussianBlur(t,(0,0),1.6) for t in T];T=[t/t.std()*12+rng.uniform(40,130) for t in T];Al=[cv2.GaussianBlur(rng.normal(0,1,(260,260)).astype(np.float32),(0,0),2.2) for _ in zs];Al=[(a>np.quantile(a,1-c)) for a,c in zip(Al,[.4,.45,1][-K:] if K>1 else [1])]
    I=[]
    B=[(0,0)]+[(np.cos(t)*b,np.sin(t)*b) for t,b in zip(np.linspace(0,6.28,11,endpoint=False),np.tile([.08,.14,.2],4))]
    yy,xx=np.mgrid[0:120,0:120].astype(np.float32)
    for bx,by in B:
        im=None
        for z,t,a in list(zip(zs,T,Al))[::-1]:
            d=700*z/.45;u,v=(xx+70-bx*d).astype(np.float32),(yy+70-by*d).astype(np.float32);c=cv2.remap(t,u,v,1);m=cv2.remap(a.astype(np.float32),u,v,1);im=c if im is None else im*(1-m)+c*m
        I.append(im+rng.normal(0,3,im.shape))
    return zs,B,np.stack(I).astype(np.float32)
def count(B,I):
    yy,xx=np.mgrid[0:120,0:120].astype(np.float32);Z=np.arange(-.006,.058,.001);bx=lambda a:cv2.boxFilter(a,-1,(5,5));votes=[]
    m0=bx(I[0]);v0=bx(I[0]**2)-m0**2;sc=[]
    for z in Z:
        d=700*z/.45;C=[]
        for (x,y),im in zip(B[1:],I[1:]): q=cv2.remap(im,(xx+x*d).astype(np.float32),(yy+y*d).astype(np.float32),1);m=bx(q);C.append((bx(I[0]*q)-m0*m)/np.sqrt((v0+9)*(bx(q*q)-m*m+9)))
        sc.append(np.median(C,0))
    sc=np.stack(sc)[:,15:-15,15:-15];w=sc.argmax(0);ok=sc.max(0)>.45;h=np.bincount(w[ok],minlength=len(Z)).astype(float);h=np.convolve(h,[1,1,1],'same')/max(1,w.size);p=[]
    while h.max()>.03: j=h.argmax();p.append(Z[j]);h[max(0,j-4):j+5]=0
    return np.array(sorted(p))
for K in(1,2,3):
    n=[];e=[]
    for _ in range(40): zs,B,I=scene(K);p=count(B,I);n.append(len(p)==K);e+= [np.abs(zs-q).min()*1000 for q in p]
    print('正解 %d層：層の数が合った %.0f%%、深さのずれ 中央 %.1f mm'%(K,100*np.mean(n),np.median(e)),flush=True)

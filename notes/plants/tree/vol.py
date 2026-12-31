exec(open('ev.py').read())
# 2. 枝の色らしさ（最初は「葉の色から遠い」。2 回目からは見つけた枝の色で学び直す）
def otsu(v): h,e=np.histogram(v,256,(-20,20));p=h/h.sum();w=np.cumsum(p);m=np.cumsum(p*e[:-1]);s=(m[-1]*w-m)**2/(w*(1-w)+1e-9);return e[np.argmax(s)]
v=np.concatenate([FA[i][::3,::3,0][(TB[i][::3,::3]<.1)&(FA[i][::3,::3,1]>3)] for i in range(N)]).astype(np.float32);v=v[np.abs(v)<20]
th=otsu(v);log('葉と枝の色の境目 %.2f'%th,np.percentile(v,[5,25,50,75,95]).round(1))
v=v[(v>th)&(v<8)];md=np.median(v);log('枝の色の中心 %.2f'%md);th2=max(th,md-2.2)
def barkp(i): q=FA[i].astype(np.float32);f=lambda x:1/(1+np.exp(-np.clip(x,-30,30)));return f((q[...,0]-th-.7)/.8)*f((th+12-q[...,0])/.8)*f((q[...,1]-2.5)/.6)   # 葉の緑でも、空・壁の青や灰色でもない
# 3. 向きつきの帯：中が枝の色、両わきがそうでない。太さ（画素）ごと
SC=np.array([1.4,2.,2.8,4.,5.6,8.,11.2,16.,22.4,32.,45.,64.]);NTH=12
def kern(s,th,off):
    h=int(np.ceil(2.6*s+off*s+1));y,x=np.mgrid[-h:h+1,-h:h+1];c,q=np.cos(th),np.sin(th);a=x*c+y*q;b=-x*q+y*c
    k=np.exp(-.5*(a/(1.6*s))**2)*(1/(1+np.exp((np.abs(b-off*s)-(.75 if off==0 else .42)*s)/.25)));return (k/k.sum()).astype(np.float32)
KC=[[ (kern(s,np.pi*a/NTH,0),kern(s,np.pi*a/NTH,1.75),kern(s,np.pi*a/NTH,-1.75)) for a in range(NTH)] for s in(1.4,2.)]
def bands(p,tb,lf): # 出力：太さごとの応答 0〜255 と向き。片側が葉・反対側が机の細い帯は、葉のふちの混ざった色なので弱める
    o=[];q=p
    for l in range(6):
        for m in range(2):
            b=np.full(q.shape,-1.,np.float32);a=np.zeros(q.shape,np.uint8);x=np.zeros(q.shape,np.float32)
            for k in range(NTH):
                c,u,v=[cv2.filter2D(q,-1,z,borderType=cv2.BORDER_REPLICATE) for z in KC[m][k]];r=c-np.maximum(np.maximum(u,v)*.9,.5*(u+v)*1.1);g=r>b;b[g]=r[g];a[g]=k
                if l==0: t1,t2,l1,l2=[cv2.filter2D(w,-1,KC[m][k][e]) for w in(tb,lf) for e in(1,2)];h=np.maximum(t1*l2,t2*l1);x[g]=h[g]
            if l==0: b=b*(1-.8*np.clip(x*1.6-.15,0,1))
            o.append((np.clip(b,0,1)*255).astype(np.uint8));o.append(a)
        q=cv2.pyrDown(q)
    return o
from concurrent.futures import ThreadPoolExecutor

# 写真（ラスタ）を素材ごとに塗り分ける。学習の見本は、面の標本（素材の番号つき）を写真へ投影した画素から自動で作る
import numpy as np,cv2;from sklearn.ensemble import ExtraTreesClassifier
def feats(L): # 半分の大きさ：色（3 段階の広さ）、肌理の強さと向きのそろい方
    s=cv2.resize(L,None,fx=.5,fy=.5,interpolation=cv2.INTER_AREA);g=s[...,0];o=[cv2.GaussianBlur(s,(0,0),q) for q in(.8,2.5,6)];d=g-cv2.GaussianBlur(g,(0,0),2.);o+=[np.log1p(np.sqrt(cv2.GaussianBlur(d*d,(0,0),q)))[...,None] for q in(1.5,4)];gx,gy=cv2.Sobel(g,cv2.CV_32F,1,0),cv2.Sobel(g,cv2.CV_32F,0,1);a,b,c=(cv2.GaussianBlur(q,(0,0),2.5) for q in(gx*gx,gy*gy,gx*gy));o.append((np.sqrt((a-b)**2+4*c*c)/(a+b+4))[...,None]);return np.dstack(o)
def visible(vw,X,N,k,scene,step,cm=.2): z=vw.zbuf(scene,k,step);u,v,d=vw.proj(X,k);V=vw.t[k]-X;c=(V*N).sum(1)/np.linalg.norm(V,axis=1);m=(d>.05)&(u>4)&(v>4)&(u<vw.W-5)&(v<vw.H-5)&(c>cm);ui,vi=np.where(m,u,0).round().astype(int),np.where(m,v,0).round().astype(int);return m&(d<z[vi,ui]+.005),ui,vi
def paint(vw,X,N,lab,step,far=True,trees=60,seed=0): # lab：0=背景（机など）、1..=素材。戻り：写真ごとの確率 (H/2,W/2,クラス)
    rng=np.random.default_rng(seed);A,B=[],[];n=len(vw.lab);K=lab.max()+1;Fs=[feats(L) for L in vw.lab]
    for k in range(n):
        m,u,v=visible(vw,X,N,k,X,step);i=np.nonzero(m)[0];i=rng.permutation(i)[:2500];A.append(Fs[k][v[i]//2,u[i]//2]);B.append(lab[i])
        if far: # 物から離れた画素は背景
            q=np.zeros((vw.H//2,vw.W//2),np.uint8);j=np.nonzero(m&(lab>0))[0];q[v[j]//2,u[j]//2]=1;q=cv2.dilate(q,np.ones((41,41)));y,x=np.nonzero(q==0);j=rng.permutation(len(y))[:700];A.append(Fs[k][y[j],x[j]]);B.append(np.zeros(len(j),int))
    A,B=np.concatenate(A),np.concatenate(B);c=ExtraTreesClassifier(trees,min_samples_leaf=8,max_depth=18,class_weight='balanced_subsample',n_jobs=2,random_state=0).fit(A,B);o=[]
    for f in Fs: p=c.predict_proba(f.reshape(-1,f.shape[2])).reshape(f.shape[:2]+(-1,)).astype(np.float32);o.append(p)
    return o,c

def snap_edges(vw,P,band=9,merge=None): # 塗り分けの境目を、帯の中のいちばん強い明暗・色の縁へ寄せる（分水嶺）。戻り：クラスの番号の絵（半分の大きさ）
    out=[]
    for k,q in enumerate(P):
        q=q.astype(np.float32);c=q.argmax(2).astype(np.uint8)
        if merge is not None: c=merge[c]
        c=cv2.medianBlur(c,5);K=int(c.max())+1;mk=np.zeros(c.shape,np.int32);e=np.ones((band,band),np.uint8)
        for a in range(K): m=cv2.erode((c==a).astype(np.uint8),e,borderType=cv2.BORDER_REPLICATE);mk[m>0]=a+1
        L=cv2.resize(vw.lab[k],(c.shape[1],c.shape[0]),interpolation=cv2.INTER_AREA);L=cv2.GaussianBlur(L,(0,0),.8);L=np.clip(np.dstack([L[...,0],128+(L[...,1]-128)*2.5,128+(L[...,2]-128)*2.5]),0,255).astype(np.uint8);cv2.watershed(L,mk);b=mk<=0;r=np.where(b,1,mk)-1
        # 細い部分（侵食で消えた所）は元の分類を残す
        lost=np.zeros(c.shape,bool)
        for a in range(1,K): op=cv2.dilate(cv2.erode((c==a).astype(np.uint8),e),np.ones((band+4,band+4),np.uint8));lost|=(c==a)&(op==0)
        r=np.where(lost,c,r).astype(np.uint8);out.append(cv2.medianBlur(r,3))
    return out

def halo(S,thin=3,near=1,to=5,sz=5): # 物の縁にできる「細い帯」（混ざった色が別の素材に見える所）を、分からない所（to）にする
    o=[]
    for s in S: m=(s==thin).astype(np.uint8);op=cv2.dilate(cv2.erode(m,np.ones((sz,sz))),np.ones((sz+2,sz+2)));nr=cv2.dilate(np.isin(s,near).astype(np.uint8),np.ones((9,9)));r=s.copy();r[(m>0)&(op==0)&(nr>0)]=to;o.append(r)
    return o

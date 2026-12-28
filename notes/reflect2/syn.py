import sys;sys.path[:0]=['/home/claude/refl'];import os;os.chdir('/home/claude')
from core import *;from rd import load;import cv2,pickle
sr=lambda a:np.clip(a,0,1)**(1/2.2);P=np.load('refl/in/pose.npz');f=float(P['f']);V=[i for i in range(40) if os.path.exists('refl/in/%02d.exr'%i) or os.path.exists('refl/in/%02d.npz'%i)];rng=np.random.default_rng(0);EX=1.5
A={i:load(i) for i in V};ph={}
for i in V: # 8bit JPEG の写真（白飛び・雑音・ぼけ）
    a=sr(cv2.GaussianBlur(A[i]['I'],(0,0),.6)*EX)*255+np.random.default_rng(i).normal(0,1.5,A[i]['I'].shape);_,b=cv2.imencode('.jpg',a.clip(0,255).astype(np.uint8)[...,::-1],[1,93]);ph[i]=cv2.imdecode(b,1)[...,::-1]
R,T=P['R'],P['t'];Tn=T+rng.normal(0,.0005,T.shape)   # 撮影位置の誤差 0.5mm
W_,H_=960,540;cv2.setNumThreads(2)
def rem(a,u,v): p=-len(u)%512;g=lambda q:np.pad(q.astype(np.float32),(0,p)).reshape(-1,512);return cv2.remap(a.astype(np.float32),g(u),g(v),1).reshape(-1,a.shape[2] if a.ndim==3 else 1)[:len(u)]
def collect(X,N,o,nz=2.):
    n=len(V);p=len(X);I=np.zeros((n,p,3),np.float32);W=np.zeros((n,p),np.float32);Dt=np.zeros((n,p,3),np.float32);St=Dt.copy()
    for k,i in enumerate(V):
        for t_,tr in((Tn[i],0),(T[i],1)):
            q=(X-t_)@R[i];u=f*q[:,0]/q[:,2]+W_/2-.5;v=f*q[:,1]/q[:,2]+H_/2-.5;ok=(q[:,2]>.05)&(u>3)&(v>3)&(u<W_-4)&(v<H_-4);uu,vv=np.where(ok,u,0),np.where(ok,v,0)
            if tr: XX=A[i]['X'][np.round(vv).astype(int),np.round(uu).astype(int)];d=np.linalg.norm(XX-X,axis=1);W[k]=ok&(d<.0025);Dt[k]=rem(A[i]['D'],uu,vv);St[k]=rem(A[i]['S'],uu,vv)
            else: I[k]=(rem(cv2.GaussianBlur(ph[i].astype(np.float32),(0,0),.7),uu,vv)/255)**2.2/EX;c=rem(ph[i],uu,vv);sat=c.max(1)>250
        W[k]*=np.where(sat,.3,1.)
    Nn=N+rng.normal(0,np.radians(nz),N.shape);Nn/=np.linalg.norm(Nn,axis=1,keepdims=True);cs,r=geo(X,Nn,Tn[V]);W*=cs>.25;return I,W,cs,r,Dt,St
names={1:'黒い半つやの箱',2:'金属の手すり',3:'陶器のマグ'};out={}
for o in(1,2,3):
    X=[];N=[]
    for i in V[::3]: m=np.nonzero((A[i]['id']==o).ravel())[0];m=rng.choice(m,min(400,len(m)),False);X.append(A[i]['X'].reshape(-1,3)[m]);N.append(A[i]['N'].reshape(-1,3)[m])
    X,N=np.concatenate(X),np.concatenate(N);I,W,cs,r,Dt,St=collect(X,N,o);k=(W>0).sum(0)>=8;X,N,I,W,cs,r,Dt,St=X[k],N[k],I[:,k],W[:,k],cs[:,k],r[:,k],Dt[:,k],St[:,k];bn,bw=basis(r)
    D0=np.stack([wmed(Dt[...,c],W) for c in range(3)],-1);e=lambda q:255*np.abs(sr(q*EX)-sr(D0*EX)).mean(-1);ho=np.arange(2,len(V),5);Wt=W.copy();Wt[ho]=0;h=np.zeros(W.shape,bool);h[ho]=1;h&=(W>0)&((Wt>0).sum(0)>4)
    D,E,_,a=fit_gloss(I,Wt,cs,bn,bw);Tm,Em,_=fit_metal(I,Wt,bn,bw);M0=np.stack([wmed(I[...,c],Wt) for c in range(3)],-1);er=lambda q:float(np.mean(np.minimum(np.abs(sr(I*EX)-sr(q*EX)).mean(2)[h],.2))*255);pe=[er(np.broadcast_to(M0,I.shape)),er(D+a[...,None]*look(E,bn,bw)),er(Tm*look(Em,bn,bw))]
    print('==',names[o],'点',len(X),'｜予測誤差 色だけ %.1f 色＋反射 %.1f 金属 %.1f → %s'%(*pe,['つや消し','つやのある塗装・陶器','金属'][int(np.argmin([pe[0]*.97,pe[1],pe[2]]))]))
    D,E,_,a=fit_gloss(I,W,cs,bn,bw);med=np.stack([wmed(I[...,c],W) for c in range(3)],-1);p20=np.stack([wmed(I[...,c],W,.2) for c in range(3)],-1);w=W>0;one=np.where(w,255*np.abs(sr(I*EX)-sr(D0*EX)).mean(2),0).sum()/w.sum();one9=np.quantile((255*np.abs(sr(I*EX)-sr(D0*EX)).mean(2))[w],.9)
    if o!=2:
        Sp=np.clip(I-D,0,None);print('面の色の誤差(8bit) 1枚の写真 %.1f（悪い1割は %.0f 以上）、中央値 %.1f、暗い側20%% %.1f、分離 %.1f ｜悪い1割 %.0f %.0f %.0f'%(one,one9,e(med).mean(),e(p20).mean(),e(D).mean(),*[np.quantile(e(q),.9) for q in(med,p20,D)]))
        print('反射の量：正解との相関 %.2f、反射の地図だけ %.2f'%(np.corrcoef(Sp.mean(2)[w]**.5,St.mean(2)[w]**.5)[0,1],np.corrcoef((a[...,None]*look(E,bn,bw)).mean(2)[w]**.5,St.mean(2)[w]**.5)[0,1]))
    else:
        Tm,Em,_=fit_metal(I,W,bn,bw);sel=[];Gc=np.full((len(X),3),np.nan)
        # 金属の「実際の色」＝反射率。面の向きの影響の無い正解は光沢の色の出力から
        print('金属：反射の正解との相関 中央値の色 %.2f → 分離 %.2f'%(np.corrcoef(np.broadcast_to(med.mean(1),W.shape)[w]**.5,St.mean(2)[w]**.5)[0,1],np.corrcoef((Tm*look(Em,bn,bw)).mean(2)[w]**.5,St.mean(2)[w]**.5)[0,1]));nt=lambda q:np.std(np.log(q.mean(1)+1e-3));print('面の色のむら（正解は ±15%% ほどの小さなむら）：中央値 ±%.0f%% → 分離 ±%.0f%%'%(100*nt(med),100*nt(Tm)))
        # 「色＋反射」で解いたとき、面の色が正しく 0 に近づくか
        print('金属を「色＋反射」で解いたときの面の色（正解 0）：写真の中央値 %.3f → %.3f'%(np.median(med),np.median(D)))
# 特徴点：角として検出された点が、面の模様か、反射が作った偽物か
F=[];fi=[];lab=[]
for i in V[::2]:
    g=cv2.cvtColor(ph[i],cv2.COLOR_RGB2GRAY);m=cv2.erode(np.isin(A[i]['id'],(1,2,3)).astype(np.uint8),np.ones((13,13)));dil=cv2.morphologyEx(A[i]['id'].astype(np.uint8),cv2.MORPH_GRADIENT,np.ones((11,11)));m[dil>0]=0;c=cv2.goodFeaturesToTrack(g,900,.004,4,mask=m)
    if c is None: continue
    sd=lambda a,x,y:np.std(sr(a[y-4:y+5,x-4:x+5]*EX).mean(2))
    for x,y in c[:,0].astype(int): d_=sd(cv2.GaussianBlur(A[i]['D'],(0,0),.8),x,y);s_=sd(cv2.GaussianBlur(A[i]['I'],(0,0),.8),x,y);F.append((A[i]['X'][y,x],A[i]['N'][y,x],A[i]['id'][y,x],V.index(i)));lab.append((d_,s_))
lab=np.array(lab);ids=np.array([q[2] for q in F]);fake=lab[:,0]<.35*lab[:,1];real=lab[:,0]>.8*lab[:,1];X=np.array([q[0] for q in F]);N=np.array([q[1] for q in F]);vi=np.array([q[3] for q in F])
e1=np.cross(N,[0,1.,0]);e1=np.where(np.linalg.norm(e1,axis=1,keepdims=True)>.2,e1,np.cross(N,[1.,0,0]));e1/=np.linalg.norm(e1,axis=1,keepdims=True);e2=np.cross(N,e1);off=[(a,b) for a in(-1.5,0,1.5) for b in(-1.5,0,1.5)];XX=np.concatenate([X+(a*e1+b*e2)*1.4e-3 for a,b in off]);NN=np.concatenate([N]*9);I,W,cs,r,Dt,St=collect(XX,NN,0);n=len(X);I=I.reshape(len(V),9,n,3);W=W.reshape(len(V),9,n);
W[vi,:,np.arange(n)]=0   # 検出した写真は使わない
wv=W.min(1);cnt=(wv>0).sum(0);L=np.log(I.mean(3)+.004);L=L-L.mean(1,keepdims=True);mean=(L*wv[:,None]).sum(0)/np.maximum(wv.sum(0),1e-6);I0,_,_,_,_,_=collect(XX,NN,0);L0=np.log(I0.mean(2).reshape(len(V),9,n)+.004);L0-=L0.mean(1,keepdims=True);me=L0[vi,:,np.arange(n)];sc=(me*mean.T).sum(1)/np.maximum((me**2).sum(1),1e-6)   # 検出した写真の模様が、他の写真の平均にどれだけ残るか
def auc(s,y): o=np.argsort(s);rk=np.empty(len(s));rk[o]=np.arange(len(s));return (rk[y].mean()-(y.sum()-1)/2)/max(1,(~y).sum())
for q in(1,2,3):
    k=(ids==q)&(cnt>=5);print(names[q],'の特徴点',k.sum(),'反射が作った偽物 %.0f%%'%(100*fake[k].mean()),'本物 %.0f%%'%(100*real[k].mean()))
k=(cnt>=5)&(fake|real);print('偽物を見分ける正しさ（0.5=でたらめ、1=完全）%.2f ／ 模様の残りが 0.3 未満を除くと 偽物の %.0f%% を除去、本物の %.0f%% を残す'%(auc(-sc[k],fake[k]),100*(sc[k&fake]<.3).mean(),100*(sc[k&real]>=.3).mean()))

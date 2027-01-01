# 写真ごとの房の認識（net.py）を全部の写真で束ねる：見えた枚数の多い所から 1 つずつ房を決め、説明のついた山は消す。fuse.py <tag> <網.pt>
from fit import hull;import numpy as np,cv2,pickle,sys,time,os,heapq,numba as nb,torch
from scipy.spatial import cKDTree as KT
from net import Net,norm,ST;from lab import crop
def maps(z,f):
    net=Net();net.load_state_dict(torch.load(f));net.eval();Kd=z['Kd'];KM=np.array([[Kd[0],0,Kd[2]],[0,Kd[1],Kd[3]],[0,0,1.]]);dist=np.array([Kd[4],Kd[5],0,0.]) if len(Kd)>5 else None;M=[];KK=[]
    for i in range(len(z['R'])):
        im=cv2.undistort(cv2.imread(z['D']+'/'+z['nm'][i]),KM,dist) if dist is not None else cv2.imread(z['D']+'/'+z['nm'][i]);c,k=crop(im,Kd,z['R'][i],z['t'][i],z['BC'],z['BS'])
        with torch.inference_mode(): o=net(torch.from_numpy(norm(c))[None])[0].numpy()
        o[:2]=1/(1+np.exp(-o[:2]));M.append(o);KK.append(np.r_[k[0]/ST,k[1]/ST,(k[2]+.5)/ST-.5,(k[3]+.5)/ST-.5])
    return M,np.array(KK)
def votemap(o,sg=.9): # 葉の画素が「自分の房の根元はここ」と投票した数（画素で割ってならす）
    l=o[1];h,w=l.shape;yy,xx=np.nonzero(l>.5);u=xx+o[2][yy,xx]*12;v=yy+o[3][yy,xx]*12;a=np.zeros((h,w),np.float32);x0,y0=np.floor(u).astype(int),np.floor(v).astype(int)
    for dx in(0,1):
        for dy in(0,1): x,y=x0+dx,y0+dy;g=(x>=0)&(y>=0)&(x<w)&(y<h);np.add.at(a,(y[g],x[g]),((1-np.abs(u-x))*(1-np.abs(v-y)))[g])
    return cv2.GaussianBlur(a,(0,0),sg)
@nb.njit(fastmath=True)
def samp(X,R,t,K,H,OFF,out): # H：全写真を 1 列に、OFF：(始まり, 高さ, 幅)
    s=0.
    for i in range(len(t)):
        a,b,c=X[0]-t[i,0],X[1]-t[i,1],X[2]-t[i,2];z=R[i,0,2]*a+R[i,1,2]*b+R[i,2,2]*c;u=K[i,0]*(R[i,0,0]*a+R[i,1,0]*b+R[i,2,0]*c)/z+K[i,2];v=K[i,1]*(R[i,0,1]*a+R[i,1,1]*b+R[i,2,1]*c)/z+K[i,3];o,h,w=OFF[i];out[i]=0
        if z<.05 or not(u>=0 and v>=0 and u<w-1 and v<h-1): continue
        x,y=int(u),int(v);p,q=u-x,v-y;k=o+y*w+x;out[i]=(1-q)*((1-p)*H[k]+p*H[k+1])+q*((1-p)*H[k+w]+p*H[k+w+1]);s+=out[i]
    return s
@nb.njit(parallel=True,fastmath=True)
def score(P,R,t,K,H,OFF):
    S=np.zeros(len(P))
    for j in nb.prange(len(P)): S[j]=samp(P[j],R,t,K,H,OFF,np.zeros(len(t)))
    return S
@nb.njit(fastmath=True)
def climb(X,R,t,K,H,OFF,st): # 近くのいちばん高い所へ
    o=np.zeros(len(t));b=samp(X,R,t,K,H,OFF,o)
    while st>.00012:
        mv=False
        for q in range(3):
            for g in(-1,1):
                Y=X.copy();Y[q]+=g*st;s=samp(Y,R,t,K,H,OFF,o)
                if s>b: b=s;X=Y;mv=True
        if not mv: st*=.5
    return X,b
@nb.njit(fastmath=True)
def erase(X,R,t,K,H,OFF,sg): # この房で説明のついた山を消す
    for i in range(len(t)):
        p=R[i].T@(X-t[i])
        if p[2]<.05: continue
        u=K[i,0]*p[0]/p[2]+K[i,2];v=K[i,1]*p[1]/p[2]+K[i,3];o,h,w=OFF[i];m=int(3*sg)+1
        for y in range(max(int(v)-m,0),min(int(v)+m+2,h)):
            for x in range(max(int(u)-m,0),min(int(u)+m+2,w)): H[o+y*w+x]*=1-np.exp(-((x-u)**2+(y-v)**2)/(2*sg*sg))
def select(G,z,KK,Hm,n=900,mn=1.2,sep=.0018,sg=1.3):
    OFF=np.zeros((len(Hm),3),np.int64);o=0
    for i,h in enumerate(Hm): OFF[i]=(o,*h.shape);o+=h.size
    H=np.concatenate([h.ravel() for h in Hm]).astype(np.float64);R,t=np.ascontiguousarray(z['R']).astype(float),np.ascontiguousarray(z['t']).astype(float);S=score(G,R,t,KK,H,OFF);hp=[(-s,j) for j,s in enumerate(S) if s>mn];heapq.heapify(hp);T=[];V=[];b=np.zeros(len(t))
    while hp and len(T)<n:
        s,j=heapq.heappop(hp);s2=samp(G[j],R,t,KK,H,OFF,b)
        if s2<-s-1e-3: # 消された分だけ下がった：並べ直す
            if s2>mn: heapq.heappush(hp,(-s2,j))
            continue
        X,s3=climb(G[j].astype(float),R,t,KK,H,OFF,.0008)
        if not T or np.min(np.linalg.norm(np.array(T)-X,axis=1))>sep: T.append(X);V.append(s3)
        erase(X,R,t,KK,H,OFF,sg)
    return np.array(T),np.array(V)
def states(T,z,KK,M,Hm): # 軸と長さ：房の根元のまわりの葉の答えを、よく見える写真を重く平均
    A=np.zeros((len(T),3));L=np.zeros(len(T));W=np.zeros(len(T))+1e-6;w_=np.zeros((len(T),len(M)),np.float32)
    for i,o in enumerate(M):
        p=(T-z['t'][i])@z['R'][i];u=(KK[i,0]*p[:,0]/p[:,2]+KK[i,2]).astype(np.float32);v=(KK[i,1]*p[:,1]/p[:,2]+KK[i,3]).astype(np.float32);g=lambda a:cv2.remap(a.astype(np.float32),u[None],v[None],1,borderValue=0)[0]
        # その根元へ投票した葉だけを使う
        for dx in range(-9,10,2):
            for dy in range(-9,10,2):
                x=np.round(u+dx).astype(int);y=np.round(v+dy).astype(int);k=(x>=0)&(y>=0)&(x<o.shape[2])&(y<o.shape[1]);x,y=np.where(k,x,0),np.where(k,y,0);e=np.hypot(x+o[2][y,x]*12-u,y+o[3][y,x]*12-v);w=k*o[1][y,x]*np.exp(-e*e/(2*1.5**2));a=o[4:7][:,y,x].T@z['R'][i].T;A+=w[:,None]*a;L+=w*o[7][y,x]/80;W+=w;w_[:,i]+=w
    L=L/W;c=np.linalg.norm(A,axis=1)/W;return A/(np.linalg.norm(A,axis=1)[:,None]+1e-9),L,c,(w_>1.5).sum(1)
def report(nm,T,Cn,V,ax=None,A=None): # 正解の房との距離
    k=KT(Cn);o=np.zeros(3);d,j=k.query(T)
    for _ in range(20): d,j=k.query(T+o);m=d<np.median(d);o=o+np.median(Cn[j[m]]-(T+o)[m],0)
    d,j=k.query(T+o);r=KT(T+o).query(Cn)[0];hv=V>np.median(V);f=lambda a:' '.join('%d'%(100*(a<q).mean()) for q in(.002,.003,.005));print(nm,'房 %d（正解 %d）'%(len(T),len(Cn)),'正しさ 2/3/5 mm',f(d),'再現 全部',f(r),'よく写る半分',f(r[hv]),'写りにくい半分',f(r[~hv]),'' if A is None else '軸のずれ %.0f 度（よく写る %.0f）'%tuple(np.degrees(np.median(np.arccos((A[q]*ax[j[q]]).sum(1).clip(-1,1)))) for q in(d<.003,(d<.003)&hv[j])),flush=True);return d,j,o

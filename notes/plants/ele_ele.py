# 要素の認識（まとめ版）。共通部：読み込み・素材分け・正解。 使い方：<scan> <Harness の出力> <面 npz> <使う写真の数>
import sys,os,time,json,pickle;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2,numba as nb_,scipy.sparse as S_
from scipy.spatial import cKDTree as KT
from scipy.ndimage import find_objects,gaussian_filter
from skimage.segmentation import watershed
from skimage.morphology import h_maxima
from skimage.measure import label
src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")])
D,O,SURF,NU=sys.argv[1],sys.argv[2],sys.argv[3],int(sys.argv[4]);TAG=os.path.basename(O)
LL=[l.split() for l in open(O+'/poses.txt')];K=[float(x) for x in LL[-1][1:]];LL=LL[:-1];Ra=np.array([np.array(p[1:10],float).reshape(3,3) for p in LL]);ta=np.array([p[10:13] for p in LL],float)
fl=float(open(O+'/floor.txt').read().split()[0]);q=np.load(SURF);VS,FS=q['V'].astype(float),q['F'].astype(np.int64)
sel=np.unique(np.linspace(0,len(LL)-1,NU).astype(int));N=len(sel);R=Ra[sel].copy();t=ta[sel].copy();im0=[cv2.imread(D+'/'+LL[i][0]) for i in sel];H,W=im0[0].shape[:2];RS=W/1280;K=[K[0]*RS,K[1]*RS,(K[2]+.5)*RS-.5,(K[3]+.5)*RS-.5,K[4],K[5]];k4=np.array(K[:4]);KM=np.array([[K[0],0,K[2]],[0,K[1],K[3]],[0,0,1]])
G=np.stack([cv2.undistort(a,KM,np.array([K[4],K[5],0,0.])) for a in im0]);del im0
ZS=np.stack([np.where(np.isfinite(z:=rast((VS-t[i])@R[i],FS,*k4,W,H)[0]),z,0) for i in range(N)]).astype(np.float32)
NZ=float(np.median([np.median(np.abs(cv2.Laplacian(cv2.cvtColor(g,cv2.COLOR_BGR2GRAY).astype(np.float32),cv2.CV_32F)))/3. for g in G[::4]]));print('写真',N,W,H,'雑音の目安 %.1f'%NZ,flush=True)
def lab_(i): h=float(np.clip(NZ*2.2,3,9));return cv2.cvtColor(cv2.fastNlMeansDenoisingColored(G[i],None,h,h,5,15).astype(np.float32)/255,cv2.COLOR_BGR2LAB)
_c='/tmp/LB_%s_%d.npy'%(TAG,NU)
if os.path.exists(_c): LB=np.load(_c)
else: LB=np.stack([lab_(i) for i in range(N)]).astype(np.float32);np.save(_c,LB)
def feat(d): return np.stack([d[...,0]*.1,60*d[...,1]/(d[...,0]+8),60*d[...,2]/(d[...,0]+8)],-1).astype(np.float32)
def lift(i,uv,z): return np.c_[(uv[:,0]-K[2])/K[0]*z,(uv[:,1]-K[3])/K[1]*z,z]@R[i].T+t[i]
def proj(X,i): p=(X-t[i])@R[i];return np.c_[K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]],p[:,2]
GR=np.zeros((N,H,W,6),np.float32)   # 明るさに対する比で見た色の傾き
for i in range(N):
    d=cv2.GaussianBlur(LB[i],(0,0),.8)
    for b in range(3):
        for c in(0,1): GR[i,...,b*2+c]=cv2.Sobel(d[...,b],cv2.CV_32F,1-c,c,ksize=3)/8/(d[...,0]+6)*RS
# 正解（採点だけに使う）
T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')];ix=[int(p[0][-8:-4]) for p in LL];B_=tp['t'][ix];ma,mb=ta.mean(0),B_.mean(0);U_,Sg,Vh=np.linalg.svd((B_-mb).T@(ta-ma));E_=np.diag([1,1,np.sign(np.linalg.det(U_@Vh))]);Q_=U_@E_@Vh;sc_=(Sg*np.diag(E_)).sum()/((ta-ma)**2).sum();TV={c:(T[c+'|V']-mb)@Q_/sc_+ma for c in cl};TT={c:T[c+'|T'] for c in cl}
rng=np.random.default_rng(0)
def samp(V,F,n): a=V[F];w=np.linalg.norm(np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]),axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None]
INS=[];KI=[];allV=[];allF=[];FI=[];off=0
for c in cl:
    F=TT[c];nv=len(TV[c]);g=S_.coo_matrix((np.ones(len(F)*2),(np.r_[F[:,0],F[:,1]],np.r_[F[:,1],F[:,2]])),(nv,nv));m_,l=S_.csgraph.connected_components(g,False);l=l[F[:,0]]
    if c not in('葉','花びら'): l=l*0
    for k in np.unique(l): FI.append((l==k).sum());INS.append((c,F[l==k]));KI.append(c);allF.append(F[l==k]+off)
    allV.append(TV[c]);off+=nv
KI=np.array(KI);NI=len(KI);AV=np.concatenate(allV);AF=np.concatenate(allF).astype(np.int64);FI=np.repeat(np.arange(NI),FI)
def visible(): # 3 枚以上の写真で半分以上見えているか
    n=np.zeros(NI,int);hw,hh=W//2,H//2;kh=np.array([K[0]/2,K[1]/2,(K[2]+.5)/2-.5,(K[3]+.5)/2-.5])
    for i in range(0,N):
        d=rast((AV-t[i])@R[i],AF,*kh,hw,hh)[1];c=np.bincount(FI[d[d>=0]],minlength=NI)
        for k in np.nonzero(c>25*RS*RS/2)[0]:
            if KI[k] not in('葉','花びら'): continue
            f=AF[FI==k];u,inv=np.unique(f,return_inverse=True);a=(rast((AV[u]-t[i])@R[i],inv.reshape(-1,3),*kh,hw,hh)[1]>=0).sum();n[k]+=c[k]>.5*a
    return n
VN=visible();SEEN=VN>=3;TOT={c:(int((KI==c).sum()),int(((KI==c)&SEEN).sum())) for c in('葉','花びら') if c in KI};print('正解の数（全部, 見えている物）',TOT,flush=True)
TPk=[samp(TV[c],F,400) for c,F in INS];TI=np.repeat(np.arange(NI),400);TKT=KT(np.concatenate(TPk));TO={c:KT(samp(TV[c],TT[c],40000)) for c in cl}
def judge(Q): # 正解 1 枚と、互いに 6 割以上が 2.5 mm 以内
    d,j=TKT.query(Q,8);k_=TI[j];k_=np.where(d<.0025,k_,-1);b=(0,0)
    for k in np.unique(k_[k_>=0]):
        if KI[k] not in('葉','花びら'): continue
        pr=(k_==k).any(1).mean()
        if pr>.6: cv=(KT(Q).query(TPk[k])[0]<.0025).mean();d_=np.linalg.norm(Q.mean(0)-TPk[k].mean(0));b=max(b,(min(pr,cv)-d_*20,k)) if cv>.6 else b
    return (b[1],b[0]>0)
def rep_(nm,J,c):
    ok=[j[0] for j in J if j[1]];s=set(k for k in ok if KI[k]==c);print('  %s：%d 個置いて 正しい %d（%.0f%%）｜見えている%s %d/%d（%.0f%%）、全部では %d/%d'%(nm,len(J),len(ok),100*len(ok)/max(1,len(J)),c,sum(SEEN[k] for k in s),TOT[c][1],100*sum(SEEN[k] for k in s)/max(TOT[c][1],1),len(s),TOT[c][0]),flush=True)

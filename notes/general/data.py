# 記録と Harness の出力を読む（合成も実物も同じ）。D=記録 O=出力 NP=枚数
import sys,os,json,struct;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2,numba as nb
from scipy.spatial import cKDTree as KT
W,H=1280,720
def src(): # rast は loop.py と同じ
    s=open('/home/claude/team/notes/plants/loop_loop.py').read();return s[s.index("@nb_.njit(fastmath=True)\ndef rast"):s.index("old=backtest")].replace('nb_.','nb.')
exec(src())
class Dt: pass
def load(D,O,NP):
    d=Dt();L=[l.split() for l in open(O+'/poses.txt')];d.K=np.array([float(x) for x in L[-1][1:]]);L=L[:-1];L=[L[i] for i in np.unique(np.linspace(0,len(L)-1,NP).astype(int))];d.L=L;N=d.N=len(L)
    d.R=np.array([np.array(p[1:10],float).reshape(3,3) for p in L]);d.t=np.array([p[10:13] for p in L],float);K=d.K;KM=np.array([[K[0],0,K[2]],[0,K[1],K[3]],[0,0,1]])
    d.I=np.stack([cv2.undistort(cv2.resize(cv2.imread(D+'/'+p[0]),(W,H),interpolation=cv2.INTER_AREA),KM,np.array([K[4],K[5],0,0.])) for p in L]);d.fl=float(open(O+'/floor.txt').read().split()[0])
    from backtest import load_glb
    g=load_glb(O+'/model.glb');d.V,d.F=g[0].astype(float),g[1].astype(np.int64);d.hold=np.arange(N)%8==3;d.tr=np.nonzero(~d.hold)[0];d.te=np.nonzero(d.hold)[0]
    d.Z=np.stack([rast((d.V-d.t[i])@d.R[i],d.F,*K[:4],W,H)[0] for i in range(N)]);d.box=[]
    a,b=d.V.min(0)-.012,d.V.max(0)+.012;c=np.array([[x,y,z] for x in(a[0],b[0]) for y in(a[1],b[1]) for z in(a[2],b[2])])
    for i in range(N): p=(c-d.t[i])@d.R[i];z=np.maximum(p[:,2],.05);u=K[0]*p[:,0]/z+K[2];v=K[1]*p[:,1]/z+K[3];d.box.append([int(max(u.min(),0)),int(min(u.max(),W-1))+1,int(max(v.min(),0)),int(min(v.max(),H-1))+1])
    d.BG=[]
    for i in range(N): # 物の輪郭の内側はまわりの色で埋める（遠い背景の代わり）
        x0,x1,y0,y1=d.box[i];m=cv2.dilate(np.isfinite(d.Z[i]).astype(np.uint8),np.ones((13,13)))[y0:y1,x0:x1];f=.25;im=d.I[i][y0:y1,x0:x1];s=cv2.resize(im,None,fx=f,fy=f,interpolation=cv2.INTER_AREA);q=cv2.dilate(cv2.resize(m,(s.shape[1],s.shape[0])),np.ones((3,3)));e=cv2.resize(cv2.inpaint(s,q,5,cv2.INPAINT_TELEA),(im.shape[1],im.shape[0]));d.BG.append(np.where(m[...,None]>0,e,im))
    d.true=None
    if os.path.exists(D+'/truth.npz'):
        T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')];ix=[int(p[0][-8:-4]) for p in L];B=tp['t'][ix];t=d.t;ma,mb=t.mean(0),B.mean(0);U,S,Vh=np.linalg.svd((B-mb).T@(t-ma));E=np.diag([1,1,np.sign(np.linalg.det(U@Vh))]);Q=U@E@Vh;s=(S*np.diag(E)).sum()/((t-ma)**2).sum()
        TV=[(T[c+'|V']-mb)@Q/s+ma for c in cl];of=np.cumsum([0]+[len(v) for v in TV]);TF=[T[c+'|T'].astype(np.int64) for c in cl];d.cl=cl;d.true=(np.concatenate(TV),np.concatenate([f+o for f,o in zip(TF,of)]));d.ZT=np.stack([rast((d.true[0]-t[i])@d.R[i],d.true[1],*K[:4],W,H)[0] for i in range(N)])
        rng=np.random.default_rng(0);P,Pn=map(np.concatenate,zip(*[samp(v,f,40000,rng) for v,f in zip(TV,TF)]));lb=np.repeat(np.arange(len(cl)),40000);vis=np.zeros(len(P),int)
        for i in range(N): p=(P-t[i])@d.R[i];u=np.round(K[0]*p[:,0]/p[:,2]+K[2]).astype(int);v=np.round(K[1]*p[:,1]/p[:,2]+K[3]).astype(int);g=(u>=0)&(v>=0)&(u<W)&(v<H);vis[g]+=np.abs(d.ZT[i][v[g],u[g]]-p[g,2])<.0015
        d.P,d.lb,d.vis,d.Pn=P,lb,vis,Pn;d.tt=KT(P)
    return d
def samp(V,F,n,rng):
    a=V[F];c=np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]);w=np.linalg.norm(c,axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None],c[k]/(w[k][:,None]+1e-15)
def shape(d,M,cov=None,Mn=None): # M=面の上の点、cov(i)=写真 i で物に覆われた所。正解との比較
    M=M[M[:,1]>d.fl+.006];e=d.tt.query(M)[0]*1e3;h=KT(M).query(d.P)[0]*1e3;r=[100*(h[(d.lb==q)&(d.vis>=3)]<2).mean() for q in range(len(d.cl))];g,mi=[],[]
    if cov is not None:
        for i in d.te: a=np.isfinite(d.ZT[i]);c=cov(i);cz=cv2.morphologyEx(a.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(31,31)))>0;gp=cz&~a;g.append((gp&c).sum()/max(gp.sum(),1));mi.append((a&~c).sum()/a.sum())
    ang=None
    if Mn is not None: j=KT(M0:=Mn[0]).query(d.P)[1];c=np.abs((Mn[1][j]*d.Pn).sum(1)).clip(0,1);ok=(d.vis>=3)&(np.linalg.norm(M0[j]-d.P,axis=1)<.003);ang=[round(float(x),1) for x in np.degrees(np.percentile(np.arccos(c[ok]),[50,90]))]
    return dict(ang=ang,near={c:round(x) for c,x in zip(d.cl,r)},mean=round(float(np.mean(h[d.vis>=3]<2)*100),1),med=round(float(np.median(h[d.vis>=3])),2),extra4=round(100*(e>4).mean()),prec2=round(100*(e<2).mean()),gap=round(100*np.mean(g)) if g else None,miss=round(100*np.mean(mi)) if mi else None)

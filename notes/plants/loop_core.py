# 実物で：面で範囲を絞る点拾いと面の作り直し。正解が無いので、使っていない写真での一致を見る： real.py <scan> <Harness の出力> <枚数> <回数>
import sys,os,time,json;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
src=open('loop.py').read();exec(src[:src.index("g2=open(")])
from scipy.spatial import cKDTree as KT
D,O,NP=sys.argv[1],sys.argv[2],int(sys.argv[3])
L=[l.split() for l in open(O+'/poses.txt')];K=[float(x) for x in L[-1][1:]];L=L[:-1];L=[L[i] for i in np.unique(np.linspace(0,len(L)-1,NP).astype(int))];N=len(L);R=np.array([np.array(p[1:10],float).reshape(3,3) for p in L]);t=np.array([p[10:13] for p in L],float)
W,H=1280,720;KM=np.array([[K[0],0,K[2]],[0,K[1],K[3]],[0,0,1]]);G=np.stack([cv2.undistort(cv2.resize(cv2.imread(D+'/'+p[0]),(W,H),interpolation=cv2.INTER_AREA),KM,np.array([K[4],K[5],0,0.])) for p in L]);I=np.stack([cv2.GaussianBlur(cv2.cvtColor(a,cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for a in G]);CL=np.stack([cv2.cvtColor(cv2.GaussianBlur(a,(0,0),.7).astype(np.float32)/255,cv2.COLOR_BGR2LAB) for a in G])
fl=float(open(O+'/floor.txt').read().split()[0]);u0,v0=np.meshgrid(np.arange(W),np.arange(H));s2=open('guide2.py').read()
from backtest import load_glb
g=load_glb(O+'/model.glb');V0,F0=g[0].astype(float),g[1].astype(np.int64);a0,b0=V0.min(0)-.012,V0.max(0)+.012;C0=(a0+b0)/2;obj=np.zeros((N,H,W),bool)
ln=lambda k:[l for l in s2.split('\n') if l.startswith(k)][0]
exec(ln('def table').replace('.4)','.4+0*0)'));STEP=.001;EIG=2e-6
exec(s2[s2.index("def cand("):s2.index("EIG=2e-6")])
def box(i): c=np.array([[x,y,z] for x in(a0[0],b0[0]) for y in(fl,b0[1]) for z in(a0[2],b0[2])]);p=(c-t[i])@R[i];p[:,2]=np.maximum(p[:,2],.05);u=K[0]*p[:,0]/p[:,2]+K[2];v=K[1]*p[:,1]/p[:,2]+K[3];return max(u.min(),8),min(u.max(),W-9),max(v.min(),8),min(v.max(),H-9)
from skimage.measure import marching_cubes
from scipy.ndimage import gaussian_filter
s5=open('guide5.py').read();s6=open('guide6.py').read()
exec(s5[s5.index("@nb_.njit(parallel=True)\ndef fill"):s5.index("def dense(")]);exec(s5[s5.index("@nb_.njit(parallel=True)\ndef fuse"):s5.index("def surf(")])
import scipy.sparse as S_
exec(s6[s6.index("@nb_.njit"):s6.index("vx=.0012")])
from scipy.ndimage import map_coordinates
vx=max(.0012,(np.prod(b0-a0)/1.6e7)**(1/3));lo=np.array([a0[0],fl+.003,a0[2]]);n=((b0-lo)/vx).astype(int);print('升 %.2f mm'%(vx*1e3),n)
hold=np.arange(N)%8==3;tr_=np.nonzero(~hold)[0];k4=np.array(K[:4]);P0=set(tr_.tolist())
exec(src[src.index("@nb_.njit(fastmath=True)\ndef sc1"):src.index("CD={i:")])
CD={i:cand(i,'eig').astype(np.int64) for i in range(N)};exec(src[src.index("def back("):src.index("def rnd(")])
r2=open('refit.py').read();exec(open('diag.py').read().split("def fus(")[1].join(["def fus(",""]).split("Dt=vt")[0])
exec(r2[r2.index("@nb_.njit"):r2.index("def ev(")]);exec(r2[r2.index("def full("):r2.index("D14=")])
a1=open('a1.py').read();exec(a1[:a1.index("def dq(")])
c0=open('c0.py').read();NB={};exec(c0[c0.index("def nb2"):c0.index("NBo=")]);NB2={i:nb2(i) for i in range(N)}
c0=c0[c0.index("def near"):c0.index("def scr(")].replace("Y=X_[k];d=tt.query(Y[Y[:,1]>fl+.005])[0]*1e3","d=np.zeros(k.sum())").replace("点の正しさ(2mm) %.0f%% %d 点","(%.0f) %d 点");exec(c0)

TRU=os.path.exists(D+'/truth.npz')
if TRU:
    T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')];ix=[int(p[0][-8:-4]) for p in L];B_=tp['t'][ix];ma,mb=t.mean(0),B_.mean(0);U_,Sg,Vh=np.linalg.svd((B_-mb).T@(t-ma));E_=np.diag([1,1,np.sign(np.linalg.det(U_@Vh))]);Q_=U_@E_@Vh;sc_=(Sg*np.diag(E_)).sum()/((t-ma)**2).sum();TV=[(T[c+'|V']-mb)@Q_/sc_+ma for c in cl];of_=np.cumsum([0]+[len(v) for v in TV]);TF=np.concatenate([T[c+'|T']+o for c,o in zip(cl,of_)]);VT=np.concatenate(TV);kk=K[:4]+[0,0]
    Z=np.stack([rast((VT-t[i])@R[i],TF.astype(np.int64),*K[:4],W,H)[0] for i in range(N)]);obj=np.isfinite(Z)
rng=np.random.default_rng(0)
def samp(V,F,n): a=V[F];w=np.linalg.norm(np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]),axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None]
if TRU:
    P=np.concatenate([samp(v,T[c+'|T'],40000) for v,c in zip(TV,cl)]);lb=np.repeat(np.arange(len(cl)),40000);tt=KT(P);exec(s5[s5.index("def gaps("):s5.index("if __name__")]);render=lambda V,F,a,b,c,R,t,k,W,H:(None,None,rast((V-t)@R,F.astype(np.int64),*k[:4],W,H)[0])
    # 見えている正解の点（3 枚以上に写る）
    vis=np.zeros(len(P),int)
    for i in range(N): p_=(P-t[i])@R[i];u_=np.round(K[0]*p_[:,0]/p_[:,2]+K[2]).astype(int);v_=np.round(K[1]*p_[:,1]/p_[:,2]+K[3]).astype(int);g_=(u_>=0)&(v_>=0)&(u_<W)&(v_<H);vis[g_]+=np.abs(Z[i][v_[g_],u_[g_]]-p_[g_,2])<.0015
    def tru(V,F): M=samp(V,F,250000);M=M[M[:,1]>fl+.006];d=tt.query(M)[0]*1e3;h=KT(M).query(P)[0]*1e3;return '2mm以内 '+' '.join('%s %.0f'%(c,100*(h[(lb==q)&(vis>=3)]<2).mean()) for q,c in enumerate(cl))+'｜物陰(1〜5枚) %.0f'%(100*(h[(vis>=1)&(vis<=5)]<2).mean())+'｜余分4mm超 %.0f 膜 %.0f 抜け %.0f'%(100*(d>4).mean(),*gaps(V,F))

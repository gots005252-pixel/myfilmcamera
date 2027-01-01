# 実物で：面で範囲を絞る点拾いと面の作り直し。正解が無いので、使っていない写真での一致を見る： real.py <scan> <Harness の出力> <枚数> <回数>
import sys,os,time,json;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
src=open('loop.py').read();exec(src[:src.index("g2=open(")])
from scipy.spatial import cKDTree as KT
D,O,NP,NR_=sys.argv[1],sys.argv[2],int(sys.argv[3]),int(sys.argv[4])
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
vx=max(.0012,(np.prod(b0-a0)/1.6e7)**(1/3));lo=np.array([a0[0],fl+.003,a0[2]]);n=((b0-lo)/vx).astype(int);print('升 %.2f mm'%(vx*1e3),n)
hold=np.arange(N)%8==3;tr_=np.nonzero(~hold)[0];k4=np.array(K[:4]);P0=set(tr_.tolist())
exec(src[src.index("@nb_.njit(fastmath=True)\ndef sc1"):src.index("CD={i:")])
CD={i:cand(i,'eig').astype(np.int64) for i in range(N)};exec(src[src.index("def back("):src.index("def rnd(")])
r2=open('refit.py').read();exec(open('diag.py').read().split("def fus(")[1].join(["def fus(",""]).split("Dt=vt")[0])
exec(r2[r2.index("@nb_.njit"):r2.index("def ev(")]);exec(r2[r2.index("def full("):r2.index("D14=")])
a1=open('a1.py').read();exec(a1[:a1.index("def dq(")])
c0=open('c0.py').read();NB={};exec(c0[c0.index("def nb2"):c0.index("NBo=")]);NB2={i:nb2(i) for i in range(N)}
c0=c0[c0.index("def near"):c0.index("def scr(")].replace("Y=X_[k];d=tt.query(Y[Y[:,1]>fl+.005])[0]*1e3","d=np.zeros(k.sum())").replace("点の正しさ(2mm) %.0f%% %d 点","(%.0f) %d 点");exec(c0)
def agree2(ZR,NR,ref): # 比べる画素を両方の形で共通にする
    r=[]
    for i in np.nonzero(hold)[0]:
        q=CD[i];q=q[ref[i][q[:,1],q[:,0]]];D_,NN,nd=hints(i,q,ZR,NR,False);s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,NB2[i],q,D_,NN,nd,0.,STEP,3,CL[i],25.);k=tx>1;r.append(((s[k]>.75).mean(),s[k].mean()))
    return np.mean(r,0)
def shade(V,F,i): z,d=rast((V-t[i])@R[i],F.astype(np.int64),*K[:4],W,H);nn=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]])@R[i];nn/=np.linalg.norm(nn,axis=1)[:,None]+1e-12;c=np.abs(nn@np.array([.4,-.5,-.77]));im=np.where(d>=0,60+190*c[np.maximum(d,0)],20);return cv2.merge([im.astype(np.uint8)]*3)
v0_=views(V0,F0);ref=v0_[2];print('アプリの形：一致 %.0f%% 似方の平均 %.3f'%(100*agree2(*v0_[:2],ref)[0],agree2(*v0_[:2],ref)[1]),flush=True)
V_,F_,vw,mem=V0,F0,v0_,{};AG=[agree2(*v0_[:2],ref)[0]]
for r in range(NR_):
    V_,F_,PTS,bad,ex=rnd2(V_,F_,vw,mem);vw=views(V_,F_);a=agree2(*vw[:2],ref);d=KT(V_).query(V0)[0]*1e3;print('回 %d：一致 %.0f%% 似方 %.3f 前の形からの動き 中央 %.2f 9割 %.2f mm 三角形 %d %s'%(r+1,100*a[0],a[1],*np.percentile(d,[50,90]),len(F_),ex),flush=True)
exec(open('gate.py').read())
np.savez('/home/claude/run/loop_%s.npz'%os.path.basename(O),V=V_,F=F_,P=np.concatenate([lift(i,*PTS[i]) for i in PTS]),A=np.array([AG[0],a[0]]))   # P＝2 枚以上で測れた点
V_,F_,w=merge_(V0,F0,v0_,PTS,vw,V_,F_);a=agree2(*views(V_,F_)[:2],ref);print('場所ごとの採否のあと：一致 %.0f%% 似方 %.3f'%(100*a[0],a[1]),flush=True)
hs=np.nonzero(hold)[0];row=[]
for i in hs[[1,len(hs)//2]]:
    b=[int(x) for x in box(i)];c=np.s_[b[2]:b[3],b[0]:b[1]];row.append(np.hstack([cv2.resize(a[c],(520,520)) for a in(G[i],shade(V0,F0,i),shade(V_,F_,i))]))
cv2.imwrite('/tmp/real_%s.jpg'%os.path.basename(O),np.vstack(row));np.savez('/tmp/real_%s.npz'%os.path.basename(O),V=V_,F=F_)

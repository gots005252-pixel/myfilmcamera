# 読み込み：<scan> <Harness の出力 | true> <写真の数> [記号]。正解は採点だけに使う
import sys,os,time,json,pickle,heapq,numpy as np,cv2,numba as nb
from scipy.spatial import cKDTree as KT
from scipy.ndimage import gaussian_filter,label
T0=time.time();D,O,NU=sys.argv[1],sys.argv[2],int(sys.argv[3]);TAG=os.path.basename(D.rstrip('/'))+('t' if O=='true' else '')
js=json.load(open(D+'/scan.json')) if os.path.exists(D+'/scan.json') else None
def log(*a): print('%5.0f s '%(time.time()-T0),*a,flush=True)
if O=='true':
    if js is None: js=json.load(open('t1/scan.json'));c=js['colorIntrinsics'];c.update(fx=c['fx']*2,cx=959.5,cy=539.5);tp=np.load('t1/true_pose.npz')
    else: tp=np.load(D+'/true_pose.npz')
    c=js['colorIntrinsics'];K=[c['fx'],c['fx'],c['cx'],c['cy'],0,0];R=tp['R'];t=tp['t'];nm=['photos/%04d.jpg'%i for i in range(len(R))];fl=0.
else:
    LL=[l.split() for l in open(O+'/poses.txt')];K=[float(x) for x in LL[-1][1:]];LL=LL[:-1];nm=[l[0] for l in LL];R=np.array([np.array(p[1:10],float).reshape(3,3) for p in LL]);t=np.array([p[10:13] for p in LL],float);fl=float(open(O+'/floor.txt').read().split()[0])
ok=[i for i in range(len(nm)) if os.path.exists(D+'/'+nm[i])];ok=[ok[j] for j in np.unique(np.linspace(0,len(ok)-1,NU).astype(int))]
nm=[nm[i] for i in ok];R=R[ok].copy();t=t[ok].copy();N=len(nm);I0=[cv2.imread(D+'/'+n) for n in nm];H,W=I0[0].shape[:2]
if O!='true': RS=W/1280;K=[K[0]*RS,K[1]*RS,(K[2]+.5)*RS-.5,(K[3]+.5)*RS-.5,K[4],K[5]]
k4=np.array(K[:4],float);KM=np.array([[K[0],0,K[2]],[0,K[1],K[3]],[0,0,1.]])
if O!='true': I0=[cv2.undistort(a,KM,np.array([K[4],K[5],0,0.])) for a in I0]
def proj(X,i): p=(X-t[i])@R[i];return np.c_[K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]],p[:,2]
BC=np.array(js['box']['center']);BS=js['box']['size']
# 正解の骨組み
SKT=None
if os.path.exists(D+'/skel.npz') or os.path.exists('t1/skel.npz') and 'p2' in D:
    z=np.load(D+'/skel.npz' if os.path.exists(D+'/skel.npz') else 't1/skel.npz');P=z['P']
    if O=='true': s_,Q_,m1,m2=1.,np.eye(3),0,0
    else:
        tp=np.load(D+'/true_pose.npz');B=tp['t'][[int(n[-8:-4]) for n in nm]];m1,m2=t.mean(0),B.mean(0);U,S,Vh=np.linalg.svd((B-m2).T@(t-m1));E=np.diag([1,1,np.sign(np.linalg.det(U@Vh))]);Q_=U@E@Vh;s_=((t-m1)**2).sum()/(S*np.diag(E)).sum()
    P=(P-m2)@Q_*s_+m1;e=np.cumsum(z['n']);SKT=[dict(P=P[b-n:b],r=z['r'][b-n:b]*s_,pa=int(a),pk=int(k),od=int(o)) for b,n,a,k,o in zip(e,z['n'],z['pa'],z['pk'],z['od'])]
log('写真',N,W,H)

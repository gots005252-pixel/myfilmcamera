import sys;src=open('loop.py').read();exec(src[:src.index("g2=open(")])
from backtest import load_glb
O,D='/home/claude/i0','/home/claude/ik';L=[l.split() for l in open(O+'/poses.txt')];K=[float(x) for x in L[-1][1:]];L=L[:-1];g=load_glb(O+'/model.glb');q=np.load('/tmp/ik_final.npz');W,H=1280,720;row=[];T=np.load(D+'/truth.npz')
def sh(V,F,R,t):
    F=F.astype(np.int64);z,d=rast((V-t)@R,F,*K[:4],W,H);n=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]])@R;n/=np.linalg.norm(n,axis=1)[:,None]+1e-12;c=np.abs(n@np.array([.4,-.5,-.77]));return cv2.merge([np.where(d>=0,60+190*c[np.maximum(d,0)],20).astype(np.uint8)]*3)
off=0
for i in (19,8,35):
    R=np.array(L[i][1:10],float).reshape(3,3);t=np.array(L[i][10:13],float);p=(g[0]-t)@R;u=K[0]*p[:,0]/p[:,2]+K[2];v=K[1]*p[:,1]/p[:,2]+K[3];s=int(max(np.ptp(u),np.ptp(v))/2+15);cu,cv_=int((u.min()+u.max())/2)+s,int((v.min()+v.max())/2)+s
    cut=lambda a:cv2.resize(cv2.copyMakeBorder(a,s,s,s,s,cv2.BORDER_CONSTANT,value=(20,20,20))[cv_-s:cv_+s,cu-s:cu+s],(480,480),interpolation=cv2.INTER_AREA)
    row.append(np.hstack([cut(a) for a in(cv2.convertScaleAbs(cv2.imread(D+'/'+L[i][0]),alpha=1.4),sh(g[0].astype(float),g[1],R,t),sh(q['V1'],q['F1'],R,t),sh(q['V'],q['F'],R,t))]))
f=np.vstack(row)
for k,s in enumerate(('photo','now (v0.133.0)','polygon-guided x2','+ keep old where not better')): cv2.putText(f,s,(8+480*k,24),0,.7,(0,255,255),2)
cv2.imwrite('petal_loop.jpg',f,[1,88])

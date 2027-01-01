import sys,os,numpy as np,trimesh
from scipy.spatial import cKDTree
W='/home/claude/work/out/'
def load(d):
    m=trimesh.load(W+d+'/model.glb',force='mesh');P,f=trimesh.sample.sample_surface(m,150000,seed=0);return np.asarray(P),m.face_normals[f],float(open(W+d+'/floor.txt').read().split()[0])
s,ref=sys.argv[1:3];F,Fn,fy=load(s+'/'+ref)
for d in sorted(os.listdir(W+s)):
    if d==ref or (len(sys.argv)>3 and d not in sys.argv[3:]) or not os.path.exists(W+s+'/'+d+'/model.glb'): continue
    G,Gn,gy=load(s+'/'+d)
    T=cKDTree(F);X=G.copy()
    for it in range(60): # 点と面の距離で剛体を合わせる（外れは Cauchy で軽く）
        r,i=T.query(X[::10]);a=X[::10];n=Fn[i];e=((a-F[i])*n).sum(1);w=1/(1+(e/.001)**2)*(r<.01)
        J=np.hstack([np.cross(a,n),n]);x=np.linalg.solve((J*w[:,None]).T@J+1e-9*np.eye(6),-(J*w[:,None]).T@e)
        R=trimesh.transformations.rotation_matrix(np.linalg.norm(x[:3]),x[:3])[:3,:3] if np.linalg.norm(x[:3])>1e-12 else np.eye(3);X=X@R.T+x[3:]
    ab=cKDTree(X).query(F)[0]*1e3;ba=T.query(X)[0]*1e3;k=F[:,1]>fy+.004
    az=np.degrees(np.arctan2(F[:,0]-np.median(F[:,0]),F[:,2]-np.median(F[:,2])))%360
    sec=k&(az>=60)&(az<120);low=k&(F[:,1]<fy+.3*np.ptp(F[:,1]))
    q=lambda v:'中央%.2f p90 %.1f 3mm超%4.1f%%'%(np.median(v),np.percentile(v,90),100*(v>3).mean())
    print('%-11s 全部→%s | ←%s | 下3割 %4.1f%% | 60-120°側 %4.1f%%'%(d,q(ab[k]),q(ba),100*(ab[low]>3).mean(),100*(ab[sec]>3).mean()))

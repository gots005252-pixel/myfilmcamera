import json,sys,numpy as np
from scipy.spatial.transform import Rotation as Rt
d=json.load(open(sys.argv[1]+'/scan.json'))
F=d['frames']; T=np.array([f['timeNs'] for f in F])/1e9
R=[np.array(f['R']).reshape(3,3) for f in F]; t=np.array([f['t'] for f in F])
fx=d['colorIntrinsics']['fx']/2  # @960
om=[];vel=[];bl=[]
for p in d['photos']:
    tp=p['timeNs']/1e9; i=np.searchsorted(T,tp); i=min(max(i,1),len(T)-1); a,b=i-1,i
    dt=T[b]-T[a]
    dr=Rt.from_matrix(R[a].T@R[b]).as_rotvec()/dt   # cam-frame rad/s (approx)
    v=(t[b]-t[a])/dt
    om.append(dr); vel.append(v); bl.append(p['blurPx'])
om=np.array(om); vel=np.array(vel)
w=np.linalg.norm(om,axis=1); 
# RS: rows read over tr; skew top-bottom from rotation about x (vertical pan) and y (horizontal)
for tr in (0.010,0.020,0.030):
    sk=fx*w*tr
    print('readout %2d ms: skew px@960 top-bottom p50 %.2f p90 %.2f max %.2f'%(tr*1e3,*np.percentile(sk,[50,90,100])))
print('ang vel deg/s p50 %.1f p90 %.1f'%tuple(np.degrees(np.percentile(w,[50,90]))))
print('lin vel m/s p50 %.3f p90 %.3f'%tuple(np.percentile(np.linalg.norm(vel,axis=1),[50,90])))
print('blurPx p50 %.2f p90 %.2f'%tuple(np.percentile(bl,[50,90])))
print('frame dt ms p50 %.1f'%(np.median(np.diff(T))*1e3))

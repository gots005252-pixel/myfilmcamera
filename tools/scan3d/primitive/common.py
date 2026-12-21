import json,numpy as np,cv2
import os
D=os.environ.get('SCAN','data/Scan_20261220_231930')+'/'
d=json.load(open(D+'scan.json'));K=d['colorIntrinsics']
Rz=np.load('Rz.npy')
S=0.5
Km=np.array([[K['fx'],0,K['cx']],[0,K['fy'],K['cy']],[0,0,1]])*np.array([[S],[S],[1]])
photos=d['photos']
def pose(p):
    R=np.array(p['R']).reshape(3,3);t=np.array(p['t']);return R,t
def proj(p,Xw):
    R,t=pose(p);X=(Xw-t)@R  # world->cam
    uv=X@Km.T;return uv[:,:2]/uv[:,2:3],X[:,2]
def box_world(b):
    u0,u1,w0,w1,h,yaw=b
    c,s=np.cos(yaw),np.sin(yaw);Ry=np.array([[c,0,s],[0,1,0],[-s,0,c]])
    C=np.array([[u,y,w] for u in(u0,u1) for y in(0,h) for w in(w0,w1)])
    return C@(Rz@Ry).T
_cache={}
def dt(i):
    if i not in _cache:
        g=cv2.imread(D+photos[i]['file'],0);g=cv2.resize(g,None,fx=S,fy=S,interpolation=cv2.INTER_AREA)
        e=cv2.Canny(cv2.GaussianBlur(g,(5,5),0),40,100)
        _cache[i]=np.minimum(cv2.distanceTransform(255-e,cv2.DIST_L2,3),10)
    return _cache[i]
def sil_pts(p,C,n=40):
    uv,z=proj(p,C)
    if (z<0.05).any():return None
    hull=cv2.convexHull(uv.astype(np.float32))[:,0]
    pts=[];
    for a,b in zip(hull,np.roll(hull,-1,0)):
        for t in np.linspace(0,1,n,endpoint=False):pts.append(a+(b-a)*t)
    return np.array(pts)
def score(b,idx):
    C=box_world(b);r=[]
    for i in idx:
        pts=sil_pts(photos[i],C)
        if pts is None:continue
        D_=dt(i);x=np.clip(pts[:,0].astype(int),0,D_.shape[1]-1);y=np.clip(pts[:,1].astype(int),0,D_.shape[0]-1)
        inside=(pts[:,0]>=0)&(pts[:,0]<D_.shape[1])&(pts[:,1]>=0)&(pts[:,1]<D_.shape[0])
        r.append(D_[y,x][inside])
    r=np.concatenate(r);return r.mean(),np.median(r),(r<2).mean()
def faces(b):
    C=box_world(b)
    # each face: 4 corners in order, and local (a,b) axes
    F={'u0':[0,1,3,2],'u1':[4,6,7,5],'w0':[0,2,6,4],'w1':[1,5,7,3],'top':[2,3,7,6]}
    return C,F
def face_frame(C,idx):
    o=C[idx[0]];ea=C[idx[1]]-o;eb=C[idx[3]]-o
    n=np.cross(ea,eb);n/=np.linalg.norm(n)
    cen=C[idx].mean(0)
    if n@(cen-((C.mean(0))))<0:n=-n
    return o,ea,eb,n
def rectify(i,C,idx,mm=0.25):
    o,ea,eb,n=face_frame(C,idx)
    La,Lb=np.linalg.norm(ea),np.linalg.norm(eb)
    W,H=int(La*1000/mm),int(Lb*1000/mm)
    src=np.array([[0,0],[W,0],[W,H],[0,H]],np.float32)
    Xw=np.array([o,o+ea,o+ea+eb,o+eb])
    uv,z=proj(photos[i],Xw)
    R,t=pose(photos[i]);v=t-C[idx].mean(0);cosang=(v@n)/np.linalg.norm(v)
    Hm=cv2.getPerspectiveTransform(src,(uv/S).astype(np.float32))
    im=cv2.imread(D+photos[i]['file'])
    return cv2.warpPerspective(im,Hm,(W,H),flags=cv2.WARP_INVERSE_MAP|cv2.INTER_LINEAR),cosang

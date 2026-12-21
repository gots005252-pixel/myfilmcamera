from common import *
import glob
b=np.load('box.npy');C,F=faces(b)
MM=0.25
def frame(face):
    o,ea,eb,n=face_frame(C,F[face]);return o,ea/np.linalg.norm(ea),eb/np.linalg.norm(eb),n
def rays_tri(obs):
    A=np.zeros((3,3));y=np.zeros(3)
    for c,q in obs:
        dv=(q-c)/np.linalg.norm(q-c);Pm=np.eye(3)-np.outer(dv,dv);A+=Pm;y+=Pm@c
    X=np.linalg.solve(A,y)
    e=np.array([np.linalg.norm((np.eye(3)-np.outer((q-c)/np.linalg.norm(q-c),(q-c)/np.linalg.norm(q-c)))@(X-c)) for c,q in obs])*1000
    return X,e
def robust(face,obs):
    # obs list of (i, a_mm, b_mm, extra)
    o,ua,ub,n=frame(face)
    R=[(pose(photos[i])[1],o+ua*a/1000+ub*bb/1000) for i,a,bb,_ in obs]
    keep=list(range(len(R)))
    for _ in range(3):
        if len(keep)<4:return None
        X,eall=rays_tri([R[k] for k in keep]);
        eall=np.array([np.linalg.norm((np.eye(3)-np.outer(d:= (q-c)/np.linalg.norm(q-c),d))@(X-c))*1000 for c,q in R])
        s=1.4826*np.median(eall[keep]);keep=[k for k in range(len(R)) if eall[k]<max(3*s,1.0)]
    X,_=rays_tri([R[k] for k in keep])
    return dict(a=(X-o)@ua*1000,b=(X-o)@ub*1000,depth=(X-o)@n*1000,res=float(np.median(eall[keep])),n=len(keep),N=len(R),keep=keep)
def views(face):
    d={'w1':'rect','w0':'rectb'}[face]
    return {int(f[-8:-4]):cv2.imread(f) for f in sorted(glob.glob(d+'/*.png'))}
def prep(im):
    g=cv2.cvtColor(im,cv2.COLOR_BGR2GRAY);return cv2.createCLAHE(3.0,(8,8)).apply(g)
def patch_track(face,ref,pts,half=30,search=50,thr=0.6):
    V=views(face);G={i:prep(v) for i,v in V.items()};out={}
    for name,(a,bb) in pts.items():
        x,y=int(a/MM),int(bb/MM);T=G[ref][y-half:y+half+1,x-half:x+half+1]
        obs=[(ref,a,bb,1.0)]
        if T.std()<4:out[name]=('textureless',None);continue
        for i,g in G.items():
            if i==ref:continue
            y0,x0=max(y-half-search,0),max(x-half-search,0)
            Sx=g[y0:y+half+search+1,x0:x+half+search+1]
            if Sx.shape[0]<T.shape[0] or Sx.shape[1]<T.shape[1]:continue
            r=cv2.matchTemplate(Sx,T,cv2.TM_CCOEFF_NORMED);_,mx,_,ml=cv2.minMaxLoc(r)
            if mx>thr:obs.append((i,(x0+ml[0]+half)*MM,(y0+ml[1]+half)*MM,mx))
        out[name]=('ok',robust(face,obs)) if len(obs)>=5 else ('few views',len(obs))
    return out
def circles(face,roi,rmin,rmax,p2=20,blur=5):
    V=views(face);obs=[];rad=[]
    x0,y0,x1,y1=[int(v/MM) for v in roi]
    for i,im in V.items():
        g=cv2.medianBlur(cv2.cvtColor(im,cv2.COLOR_BGR2GRAY),blur)[y0:y1,x0:x1]
        c=cv2.HoughCircles(g,cv2.HOUGH_GRADIENT,1,1000,param1=60,param2=p2,minRadius=int(rmin/MM),maxRadius=int(rmax/MM))
        if c is not None:
            x,y,r=c[0,0];obs.append((i,(x+x0)*MM,(y+y0)*MM,r*MM))
    res=robust(face,obs)
    if res:
        o,ua,ub,n=frame(face)
        rr=[];
        for k in res['keep']:
            i,_,_,ra=obs[k];hc=(pose(photos[i])[1]-o)@n;rr.append(ra*(hc-res['depth']/1000)/hc)
        res['r']=np.mean(rr);res['rsd']=np.std(rr)
    return res
def fmt(r):
    if r is None:return 'insufficient'
    s='a=%.1f b=%.1f depth=%+.1fmm res=%.1fmm views %d/%d'%(r['a'],r['b'],r['depth'],r['res'],r['n'],r['N'])
    if 'r' in r:s+=' r=%.1f±%.1f'%(r['r'],r['rsd'])
    return s

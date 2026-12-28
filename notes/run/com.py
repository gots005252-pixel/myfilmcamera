import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2,time,warnings,os,pickle;warnings.filterwarnings('ignore');cv2.setNumThreads(1)
from backtest import load_glb,render
REC={'リンゴ':('S5/Scan_20261227_173243/','jA',3.),'スピーカー':('S/','jS',3.),'岩':('S4/Scan_20261226_101404/','jR',5.),'水飲み場':('S2/Scan_20261223_123932/','jF',10.)}
W,H,s=960,540,.75;yy,xx=np.mgrid[0:H,0:W]
class Rec:
    def __init__(o,name):
        o.name=name;o.D,o.O,o.tol=REC[name];O=o.O;L=[l.split() for l in open(O+'/poses.txt')]
        K=[float(x) for x in (L[-1][1:] if L[-1][0]=='K' else open(O+'/intr.txt').read().split()[:6])];o.P=[l for l in L if l[0]!='K']
        o.K=[K[0]*s,K[1]*s,(K[2]+.5)*s-.5,(K[3]+.5)*s-.5,K[4],K[5]];o.ob=np.loadtxt(O+'/obs.txt');o.G=load_glb(O+'/textured.glb')
        o.R=[np.array(p[1:10],float).reshape(3,3) for p in o.P];o.t=[np.array(p[10:13],float) for p in o.P];o.c=np.median(o.G[0],0);o.im={};o.z={}
    def img(o,i):
        if i not in o.im: o.im[i]=cv2.resize(cv2.imread(o.D+o.P[i][0]),(W,H),interpolation=cv2.INTER_AREA)
        return o.im[i]
    def depth(o,i):
        f='w/z_%s_%d.npy'%(o.O,i)
        if not os.path.exists(f): _,_,z=render(o.G[0],o.G[1],None,None,None,o.R[i],o.t[i],o.K,W,H);np.save(f,np.where(np.isfinite(z),z,0).astype(np.float32))
        return np.load(f)
    def proj(o,X,i):
        K=o.K;q=(X-o.t[i])@o.R[i];z=q[...,2];x=q[...,0]/z;y=q[...,1]/z;r=x*x+y*y;d=1+K[4]*r+K[5]*r*r;return K[0]*x*d+K[2],K[1]*y*d+K[3],z
    def ray(o,x,y):
        K=o.K;a=(x-K[2])/K[0];b=(y-K[3])/K[1];c,d=a,b
        for _ in range(6): r=c*c+d*d;f=1+K[4]*r+K[5]*r*r;c,d=a/f,b/f
        return np.stack([c,d,np.ones_like(c)],-1)
    def nbr(o,i,n=4,lo=5,hi=22):
        v=lambda k:(o.t[k]-o.c)/np.linalg.norm(o.t[k]-o.c);a=np.array([np.degrees(np.arccos(np.clip(v(i)@v(k),-1,1))) for k in range(len(o.P))])
        k=[j for j in np.argsort(np.abs(a-12)) if lo<a[j]<hi];out=[]
        for j in k:
            if all(np.linalg.norm(o.t[j]-o.t[m])>.02 for m in out): out.append(j)
            if len(out)==n: break
        return out or [j for j in np.argsort(a) if a[j]>3][:n]
def slic(im,size):
    lab=cv2.GaussianBlur(cv2.cvtColor(im,cv2.COLOR_BGR2LAB),(3,3),0);a=cv2.ximgproc.createSuperpixelSLIC(lab,cv2.ximgproc.SLICO,size);a.iterate(8);a.enforceLabelConnectivity(25);return a.getLabels().astype(int),a.getNumberOfSuperpixels()
def show(name,res):
    print('==',name)
    for k,v in res.items(): print('  %-40s %.3g'%(k,np.nanmedian(v)))
    sys.stdout.flush()

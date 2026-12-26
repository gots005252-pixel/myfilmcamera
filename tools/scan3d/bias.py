# 写真ごとの、箱の輪郭と模型のずれ [mm]：SCAN=<Scan_dir> python3 bias.py <Harness の出力>…
import sys,os;sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import numpy as np,cv2
from backtest import load_glb
from concurrent.futures import ThreadPoolExecutor
SCAN=os.environ.get('SCAN','/home/claude/S')+'/'
cache={}
def grad(f):
  if f not in cache:
    g=cv2.cvtColor(cv2.resize(cv2.imread(SCAN+f),(960,540),interpolation=cv2.INTER_AREA),6); g=cv2.GaussianBlur(np.sqrt(g.astype(np.float32)/255),(0,0),1.2)
    cache[f]=(cv2.Sobel(g,5,1,0),cv2.Sobel(g,5,0,1))
  return cache[f]
def run(glb,pd,quiet=False,R0=40):
  pos=load_glb(glb)[0].astype(float) if isinstance(glb,str) else glb; h=cv2.convexHull
  L=open(pd+'/poses.txt').read().split('\n'); K=[float(x) for x in [l for l in L if l.startswith('K')][0].split()[1:]]; ps=[l.split() for l in L if l and l[0]!='K']
  def one(p):
    R=np.array(p[1:10],float).reshape(3,3);t=np.array(p[10:13],float);q=(pos-t)@R;x=q[:,0]/q[:,2];y=q[:,1]/q[:,2];r=x*x+y*y;d=1+K[4]*r+K[5]*r*r
    u=np.stack([(K[0]*x*d+K[2]+.5)*.75-.5,(K[1]*y*d+K[3]+.5)*.75-.5],1).astype(np.float32); H=h(u)[:,0]; gx,gy=grad(p[0]); P=[];N=[]
    c=H.mean(0)
    for a,b in zip(H,np.roll(H,-1,0)):
      l=np.linalg.norm(b-a); 
      if l<15: continue
      n=np.array([b[1]-a[1],a[0]-b[0]])/l; n*=np.sign(n@(a-c)); s=np.arange(4,l-4,3)/l; P.append(a+(b-a)*s[:,None]); N.append(np.repeat(n[None],len(s),0))
    P=np.vstack(P);N=np.vstack(N); best=(-1,0,0); z=np.median(q[:,2])
    ins=lambda X:(X[:,0]>2)&(X[:,1]>2)&(X[:,0]<957)&(X[:,1]<537)
    def sc(dx,dy):
      X=P+[dx,dy];m=ins(X); 
      if m.sum()<0.4*len(P): return -1
      X=X[m].astype(np.float32)[None]; g=cv2.remap(gx,X[...,0],X[...,1],1)[0]*N[m,0]+cv2.remap(gy,X[...,0],X[...,1],1)[0]*N[m,1]; return float(np.minimum(np.abs(g),.25).mean())
    for dx in range(-R0,R0+1,2):
      for dy in range(-R0,R0+1,2):
        v=sc(dx,dy); 
        if v>best[0]: best=(v,dx,dy)
    for dx in np.arange(best[1]-1.5,best[1]+1.6,.5):
      for dy in np.arange(best[2]-1.5,best[2]+1.6,.5):
        v=sc(dx,dy)
        if v>best[0]: best=(v,dx,dy)
    v=t-pos.mean(0); return p[0][7:11],best[1],best[2],1000*np.hypot(best[1],best[2])*z/(K[0]*.75),np.degrees(np.arctan2(v[1],np.hypot(v[0],v[2]))),np.degrees(np.arctan2(v[0],v[2])),best[0],sc(0,0)
  with ThreadPoolExecutor(2) as e: r=list(e.map(one,ps))
  m=np.array([x[3] for x in r]); el=np.array([x[4] for x in r])
  if not quiet:
    for x in r: print(x[0],'dx %5.1f dy %5.1f  %4.1f mm  el %3.0f az %4.0f  s %.3f/%.3f'%x[1:])
  print(pd,'偏り[mm] 中央 %.2f 9割 %.2f 最大 %.1f 3mm超 %d/%d'%(np.median(m),np.quantile(m,.9),m.max(),(m>3).sum(),len(m)),' 仰角別中央',[(a,'%.1f'%np.median(m[(el>=a)&(el<b)]),int(((el>=a)&(el<b)).sum())) for a,b in ((-10,10),(10,30),(30,50),(50,90)) if ((el>=a)&(el<b)).any()]); return r
if __name__=='__main__':
  for d in sys.argv[1:]: run(d+'/textured.glb',d,quiet=len(sys.argv)>2)

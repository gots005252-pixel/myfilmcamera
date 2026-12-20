import sys; sys.path.insert(0,'/home/claude/an3')
from common import *
import pickle
P,kk=load(); W=960
side=sys.argv[1]; n,d=(FN,FD) if side=='front' else (BN,BD)
tag=sys.argv[2] if len(sys.argv)>2 else 'A'
REF,OTH={'frontA':('0089',['0087','0086','0084','0082']),'frontB':('0086',['0084','0087','0059','0082']),'frontC':('0087',['0089','0086','0092']),'backA':('0101',['0099','0102','0069','0043']),'backB':('0099',['0101','0069','0043','0102'])}[side+tag]
res=.0008; x0,x1,y0,y1=-.09,.05,.02,.22
pts=grid(n,d,x0,x1,y0,y1,res)
cl=cv2.createCLAHE(3.0,(8,8)); cache={}
def gray(k):
    if k not in cache: cache[k]=cl.apply(cv2.cvtColor(img(k,W),cv2.COLOR_BGR2GRAY))
    return cache[k]
import common
def warpc(k,p):
    R,t=P[k]; K,_=Kmat(kk,W)
    pc=(p.reshape(-1,3)-t)@R; z=pc[:,2]; x=pc[:,0]/z; y=pc[:,1]/z
    r2=x*x+y*y; dd=1+kk[4]*r2+kk[5]*r2*r2
    u=K[0,0]*x*dd+K[0,2]; v=K[1,1]*y*dd+K[1,2]; sh=p.shape[:2]
    o=cv2.remap(gray(k).astype(np.float32),u.reshape(sh).astype(np.float32),v.reshape(sh).astype(np.float32),cv2.INTER_LINEAR,borderMode=cv2.BORDER_CONSTANT,borderValue=-1)
    ok=(z>.02)&(u>3)&(u<W-4)&(v>3)&(v<W*9//16-4)
    return o,ok.reshape(sh)
def bf(a): return cv2.boxFilter(a,-1,(7,7),borderType=cv2.BORDER_REPLICATE)
hs=np.arange(-40,61)
nv=len(OTH)
cost=np.full((len(hs),)+pts.shape[:2],-1,np.float32); 
for i,h in enumerate(hs):
    p=pts+h*1e-3*n
    r,okr=warpc('photos/%s.jpg'%REF,p); r=r.copy()
    mr=bf(r); vr=bf(r*r)-mr*mr
    s=np.zeros(r.shape,np.float32); cnt=np.zeros(r.shape,np.float32)
    for o in OTH:
        g,okg=warpc('photos/%s.jpg'%o,p)
        mg=bf(g); vg=bf(g*g)-mg*mg; cv=bf(r*g)-mr*mg
        z=cv/np.sqrt(np.maximum(vr*vg,1e-3))
        m=okr&okg&(vr>16)&(vg>16)   # 画素の標準偏差 4 以上
        s+=np.where(m,z,0); cnt+=m
    cost[i]=np.where(cnt>=2,s/np.maximum(cnt,1),-1)
best=cost.argmax(0); cf=cost.max(0)
# subpixel
bi=np.clip(best,1,len(hs)-2); r,c=np.indices(best.shape)
y0_,y1_,y2_=cost[bi-1,r,c],cost[bi,r,c],cost[bi+1,r,c]
den=y0_-2*y1_+y2_; off=np.where(np.abs(den)>1e-6,0.5*(y0_-y2_)/den,0); off=np.clip(off,-.5,.5)
H=(hs[bi]+off).astype(np.float32)
valid=(cf>=.6)&(best>0)&(best<len(hs)-1)
M=np.where(valid,H,np.nan).astype(np.float32)
pickle.dump(dict(maps=[M],conf=cf,x0=x0,y1=y1,res=res,hs=hs),open(f'sweep_{side}{tag}.pkl','wb'))
print('valid',valid.mean())

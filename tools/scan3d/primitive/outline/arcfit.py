# 前面の縁の円弧（接しない一般の円弧）：前の面の点 A=(s1,zf) と側面の点 B=(0,zf-d) を半径 R で外へふくらむ弧で結ぶ。
# 証拠：①縁より内側の前から見た写真での弧の輪郭線 ②正面寄りの写真での弧の両端の折れ線（A・B の線）
import sys,io,contextlib,json;sys.path.insert(0,'.')
with contextlib.redirect_stdout(io.StringIO()):
    import fillet as Fm
import numpy as np
from scipy.optimize import minimize
P=Fm.P;c3=Fm.c3;VF=[k for k in range(len(P)) if Fm.A0.az(k)[1]>0.6]
def geom(s1,d,R,zf):
    A=np.array([s1,zf]);B=np.array([0,zf-d]);m=(A+B)/2;ch=np.linalg.norm(A-B)
    if R<ch/2+0.05:R=ch/2+0.05
    u=(A-B)/ch;nrm=np.array([u[1],-u[0]])   # 内側（+s、−z）へ
    if nrm@np.array([1,-1])<0:nrm=-nrm
    ce=m+nrm*np.sqrt(R*R-ch*ch/4);return A,B,ce,R
def sil(g,cs,cz):
    A,B,ce,R=g;q=np.array([cs,cz])-ce;dd=np.linalg.norm(q)
    if dd<=R:return None
    a=np.arccos(R/dd);b=np.arctan2(q[1],q[0]);ta=np.arctan2(*(A-ce)[::-1]);tb=np.arctan2(*(B-ce)[::-1])
    lo,hi=sorted([ta,tb])
    for t in(b+a,b-a):
        t=(t+np.pi)%(2*np.pi)-np.pi
        if lo-1e-6<=t<=hi+1e-6:return ce+R*np.array([np.cos(t),np.sin(t)])
    return None
out={}
for nm in('左','右'):
    E=Fm.EDG[nm];VS=[k for k in range(len(P)) if -E['s'](Fm.cams[k])>20 and Fm.cams[k][2]>20]
    def f(p,vs=VS,vf=VF):
        s1,d,R,zf=p
        if s1<0.3 or d<0.3:return 1
        g=geom(s1,d,R,zf);r=[]
        for k in vs:
            c=Fm.cams[k];pt=sil(g,-E['s'](c),c[2])
            if pt is not None:r.append(c3(E['line'](pt[0],pt[1]),[k]))
        sv=np.mean(r) if len(r)>3 else 1
        cr=(c3(E['line'](s1,zf),vf)+c3(E['line'](0.02,zf-d),vf))/2
        return 0.5*sv+0.5*cr
    G=sorted((f([s1,d,R,zf]),s1,d,R,zf) for s1 in(2,4,7,10) for d in(4,8,12,16) for R in(8,14,25) for zf in(-1,0,1.5))
    best=min((minimize(f,list(g[1:]),method='Nelder-Mead',options=dict(initial_simplex=[list(g[1:])]+[list(np.array(g[1:])+np.eye(4)[i]*[1,1.5,3,0.7][i]) for i in range(4)],maxiter=800)) for g in G[:3]),key=lambda r:r.fun)
    p=best.x;ev=lambda K:[k for k in K if k%2==0];od=lambda K:[k for k in K if k%2==1]
    A,B,ce,R=geom(*p)
    out[nm]=dict(s1=p[0],d=p[1],R=R,zf=p[3],center=ce.tolist(),cost=best.fun,even=f(p,ev(VS),ev(VF)),odd=f(p,od(VS),od(VF)),
                 sens={'R×0.7':f([p[0],p[1],R*0.7,p[3]]),'R×1.5':f([p[0],p[1],R*1.5,p[3]]),'R→∞に近い(弦)':f([p[0],p[1],200,p[3]])})
    print(nm,{k:(np.round(v,2).tolist() if not isinstance(v,dict) else {a:round(b,3) for a,b in v.items()}) for k,v in out[nm].items()},flush=True)
json.dump(out,open('arcfit.json','w'),ensure_ascii=False,default=float)

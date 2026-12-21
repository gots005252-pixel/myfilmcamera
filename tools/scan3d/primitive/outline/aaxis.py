# 3 番目の半軸 a（口へ向かう x）：板との境（足元の半楕円 a×b）と、斜めの写真での楕円体の輪郭（法線が視線に直交する所）
import sys,numpy as np,json;sys.path.insert(0,__import__('os').path.dirname(__file__))
from darc import *
D=json.load(open('darc.json'));xo=(D['右']['xo']+D['左']['xo'])/2;yc=(D['右']['yc']+D['左']['yc'])/2;b=(D['右']['b']+D['左']['b'])/2;c=(D['右']['c']+D['左']['c'])/2;z0=(D['右']['z0']+D['左']['z0'])/2
print('D 面（左右の平均）xo %.2f yc %.2f b %.2f c %.2f z0 %.2f → 頂 %+.1f'%(xo,yc,b,c,z0,z0+c))
VF=[k for k in range(len(P)) if az(k)[1]>0.5]
def foot(a,sg,N=100):t=np.linspace(-np.pi/2,np.pi/2,N);return np.c_[xc+sg*(xo-a*np.cos(t)),yc+b*np.sin(t),np.full(N,z0)]
def contour(a,sg,k,N=100):
    # 楕円体の内側の半分の上で、視線と法線が直交する点を v ごとに 1 つ（u を二分探索）
    cam=P[k]['t'];pts=[]
    for v in np.linspace(-np.pi/2+0.05,np.pi/2-0.05,N):
        def g(u):
            X=np.array([xc+sg*(xo-a*np.sin(u)*np.cos(v)),yc+b*np.sin(v),z0+c*np.cos(u)*np.cos(v)])
            nrm=np.array([-sg*np.sin(u)*np.cos(v)/a,np.sin(v)/b,np.cos(u)*np.cos(v)/c]);Xw=W3(X[None])[0]
            nw=nrm[0]*e1+nrm[1]*(eb/np.linalg.norm(eb))+nrm[2]*n;return (Xw-cam)@nw,X
        us=np.linspace(0,np.pi/2,40);vals=[g(u)[0] for u in us];s=np.sign(vals);ch=np.where(s[:-1]!=s[1:])[0]
        if len(ch):lo,hi=us[ch[0]],us[ch[0]+1]
        else:continue
        for _ in range(20):
            mid=(lo+hi)/2
            if np.sign(g(mid)[0])==np.sign(g(lo)[0]):lo=mid
            else:hi=mid
        pts.append(g(lo)[1])
    return np.array(pts)
res=[]
for a in np.arange(10,26,1.0):
    cf=np.mean([c3(foot(a,sg),VF) for sg in(1,-1)])
    # 輪郭：右の写真で左のお椀（口側の面が見える）、左の写真で右のお椀
    cc=[]
    for sg,views in((-1,VR),(1,VL)):
        for k in views:
            X=contour(a,sg,k)
            if len(X)>20:cc.append(c3(X,[k]))
    res.append((a,round(cf,3),round(float(np.mean(cc)),3)));print('a',a,'足元',res[-1][1],'輪郭',res[-1][2],flush=True)
json.dump(dict(xo=xo,yc=yc,b=b,c=c,z0=z0,sweep=res),open('aaxis.json','w'),default=float)

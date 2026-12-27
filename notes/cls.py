import numpy as np
def S():
    q=np.loadtxt('tS/now/box.txt');c=q.mean(0);U,s,ax=np.linalg.svd(q-c);b=(q-c)@ax.T;lo,hi=b.min(0),b.max(0);p=np.loadtxt('tS/now/pts.txt');x=(p[:,:3]-c)@ax.T;y=x-(lo+hi)/2;h=(hi-lo)/2;o=np.abs(y)-h
    n=(o<.012).all(1)&(p[:,1]>.012);f=np.argmax(o,1);sg=np.take_along_axis(y,f[:,None],1)[:,0]>0;e=np.take_along_axis(o,f[:,None],1)[:,0]*1e3;face=f*2+sg;return p[n],e[n],face[n]
def M():
    p=np.loadtxt('tM/now/pts.txt');h=np.array([-13,82])/1e3;best=None
    r=lambda y,k:np.interp(y,np.linspace(-.013,.082,7),np.array([33.9,34.8,36,37.3,38.5,39.5,40.4])/1e3)
    y=p[:,1];g=(y>0)&(y<.078);from scipy.optimize import least_squares
    q=p[g]; o=np.array([-.002,.018]); a=lambda v:np.hypot(q[:,0]-v[0]-v[2]*q[:,1],q[:,2]-v[1]-v[3]*q[:,1])-r(q[:,1],0)-v[4]
    m=np.abs(a([*o,0,0,0]))<.012; 
    for _ in range(6): s=least_squares(lambda v:a(v)[m],[*o,0,0,0] if _==0 else s.x,loss='soft_l1',f_scale=.0007,x_scale=[.001,.001,.02,.02,.001]);m=np.abs(a(s.x))<.01
    print('マグ 合わせ',np.round(s.x*1e3,2)); return q[m],a(s.x)[m]*1e3,np.zeros(m.sum(),int)
D={}
for nm,f in(('スピーカー',S),('マグ',M)):
    p,e,face=f()
    for k in np.unique(face):
        m=face==k; e[m]-=np.median(e[m][p[m][:,6]<np.quantile(p[m][:,6],.5)]); print(nm,'面',k,m.sum(),'点 ずれの中央 %.2f'%np.median(abs(e[m])))
    sg=p[:,6]*1e3; rms=p[:,7]; D[nm]=(p,e,face,sg,rms)
    print(nm,'予測（幾何のみ×0.5px）で分けた 5 等分：', [ '%.2f→%.2f'%(np.median(sg[i])*.5,np.median(abs(e[i]))) for i in np.array_split(np.argsort(sg),5)])
    s2=sg*np.maximum(rms,.35); D[nm]+=(s2,)
    print(nm,'予測（幾何×残差）　　で分けた 5 等分：', [ '%.2f→%.2f'%(np.median(s2[i]),np.median(abs(e[i]))) for i in np.array_split(np.argsort(s2),5)])
    from scipy.stats import spearmanr
    print(nm,'順位の相関 枚数 %.2f 交会角 %.2f 残差 %.2f 幾何 %.2f 幾何×残差 %.2f'%tuple(spearmanr(v,abs(e)).statistic for v in(-p[:,3],-p[:,4],rms,sg,s2)))
np.save('w/cls.npy',np.array([D],dtype=object),allow_pickle=True)

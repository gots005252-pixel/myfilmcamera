import sys;sys.path.insert(0,'/home/claude/seg2')
from sparse import *
def blend(vw,XP,NP,XS,NS,scene,step,use,sc,near=80,z=0.): # 場所ごと：まわり near 点の似方の平均で、土台＋要素が負けなければそちら。境目はなだらかに
    z0=np.zeros(len(XP),int);s=lambda X,N:np.maximum(sum(volume(vw,X,N,scene,step,np.zeros(1),use,lab=z0,sp_=q*sc)[0][:,0] for q in(.0009,.0014))/2,-.2);g=s(XS,NS)-s(XP,NP);nn=KT(XS).query(XS,near)[1];ok=(NS[nn]*NS[:,None]).sum(2)>.5;w=ok.sum(1);m=(g[nn]*ok).sum(1)/w;sd=np.sqrt(((g[nn]-m[:,None])**2*ok).sum(1)/w)/np.sqrt(w/6);a=(m>z*sd).astype(float);nb,k=knn(XS,NS)
    for _ in range(4): a=(a+(a[nb]*k).sum(1))/(1+k.sum(1))
    a=a[:,None];X=a*XS+(1-a)*XP;N=a*NS+(1-a)*NP;return X,N/np.linalg.norm(N,axis=1)[:,None],a[:,0]
if __name__=='__main__':
    from base import Rec
    for n,sc in(('リンゴ',1),('岩',2.5),('水飲み場',3)):
        o=Rec(n);step=.0025*sc;q=np.load('r2_%s.npz'%n);r=np.load('r3_%s.npz'%n);vw=Views([cv2.GaussianBlur(cv2.cvtColor(o.img(i),cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for i in range(len(o.f))],o.R,o.t,o.K[0,0],o.K[0,2],o.K[1,2]);vw.fy=o.K[1,1];ix=np.arange(len(o.f));ho=[i for i in ix if (i//3)%3==2];tr=[i for i in ix if i not in ho];X0=q['X0'];weak=q['weak'];print('==',n)
        def out(k,Y,M,ex=''): C,_,c,_=volume(vw,Y,M,X0,step,np.zeros(1),ho,lab=np.zeros(len(Y),int),sp_=.0009*sc);m=q['g']&(c>=3);print('  %-26s 全体 %.3f 弱い所 %.3f 強い所 %.3f%s'%(k,C[m,0].mean(),C[m&weak,0].mean(),C[m&~weak,0].mean(),ex),flush=True)
        out('点ごと',q['XP'],q['NP']);out('土台＋要素＋起伏',r['X'],r['N'])
        for z in(0.,-1.,-2.): X,N,a=blend(vw,q['XP'],q['NP'],r['X'],r['N'],X0,step,tr,sc,z=z);out('場所ごとに選ぶ z=%.0f'%z,X,N,'　土台＋要素の割合 %.0f%%'%(100*a[q['g']].mean()))

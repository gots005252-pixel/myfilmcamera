# 写真ごとに、今の位置に合う点（体1）と、残りの点に合う別の位置（体2）を探す
from m import *
import sys
rng=np.random.default_rng(7)
U=[und(p['kp'])[:,:2]*fx for p in P]   # 焦点距離で正規化した画素
def rodr(w):
    t=np.linalg.norm(w)
    if t<1e-12:return np.eye(3)
    k=w/t;K_=np.array([[0,-k[2],k[1]],[k[2],0,-k[0]],[-k[1],k[0],0]]);return np.eye(3)+np.sin(t)*K_+(1-np.cos(t))*K_@K_
def err(R,p,X,u):
    d=(X-p)@R;return d[:,:2]/np.maximum(d[:,2:],1e-3)*fx-u
def solve(R,p,X,u,it,soft,c):
    R0,p0=R,p;q=np.zeros(6)
    def mv(q):
        E=rodr(q[:3]);return E@R0,E@(p0-c)+c+q[3:]
    for _ in range(it):
        e=err(*mv(q),X,u);J=np.stack([(err(*mv(q+h),X,u)-e)/1e-5 for h in np.eye(6)*1e-5],2)
        w=1/(1+(e**2).sum(1)/2.5**2)**2 if soft else np.ones(len(e))
        s=np.r_[np.full(3,.25/.035**2),np.full(3,.25/.05**2)]
        A_=np.einsum('nia,nib,n->ab',J,J,w)+np.diag(s);b=-np.einsum('nia,ni,n->a',J,e,w)-s*q;q=q+np.linalg.solve(A_,b)
    return mv(q)
def ties(i,ns=25,rad=80):
    a=P[i];best={};cs=sorted((k for k in range(n) if k!=i),key=lambda k:-(a['r'][:,2]@P[k]['r'][:,2]))[:ns]
    for k in cs:
        b=P[k];o=b['ob'];X=o[:,1:].astype(float);D=b['d'][o[:,0].astype(int)];e=err(a['r'],a['p'],X,np.zeros((len(X),2)))
        S=2-2*D@a['d'].T;S[((e[:,None]-U[i][None])**2).sum(2)>rad**2]=9
        j=S.argmin(1);r=np.arange(len(j));d1=S[r,j].copy();S2=S.copy();S2[r,j]=9;d2=S2.min(1);bk=S.argmin(0)
        for m in np.where((d1<.64*d2)&(d1<.5)&(bk[j]==r))[0]:
            if j[m] not in best or best[j[m]][0]>d1[m]:best[j[m]]=(d1[m],X[m])
    return np.array(list(best)),np.array([v[1] for v in best.values()])
def ransac(R,p,X,u,c,tries=600):
    bs=-1;B=None
    for _ in range(tries):
        s=rng.choice(len(X),4,replace=False);q=solve(R,p,X[s],u[s],3,False,c);v=(2.5-np.minimum(2.5,np.linalg.norm(err(*q,X,u),axis=1))).sum()
        if v>bs:bs=v;B=q
    return solve(*B,X,u,8,True,c)
if __name__=='__main__':
    for i in range(n):
        j,X=ties(i);u=U[i][j];e=np.linalg.norm(err(P[i]['r'],P[i]['p'],X,u),axis=1);in1=e<2.5;rest=e>4
        if rest.sum()<12:print(P[i]['no'],len(X),in1.sum(),'残り',rest.sum());continue
        Xr,ur=X[rest],u[rest];c=np.median(Xr,0);q=ransac(P[i]['r'],P[i]['p'],Xr,ur,c);g=np.linalg.norm(err(*q,Xr,ur),axis=1)<2.5
        d=lambda Y:np.median(np.hypot(Y[:,0],Y[:,2]))*1000
        # 偶然：対応を近くの点と入れ替える
        ch=0
        for _ in range(2):
            o=err(P[i]['r'],P[i]['p'],Xr,np.zeros((len(Xr),2)));nn=np.argsort(((o[:,None]-o[None])**2).sum(2),1)[:,1:13];Y=Xr[nn[np.arange(len(Xr)),rng.integers(0,min(12,nn.shape[1]),len(Xr))]];z=ransac(P[i]['r'],P[i]['p'],Y,ur,c,200);ch=max(ch,(np.linalg.norm(err(*z,Y,ur),axis=1)<2.5).sum())
        O=np.array([[0,.05,0.]]);mv=(err(*q,O,0)-err(P[i]['r'],P[i]['p'],O,0))[0]/fx*((O-P[i]['p'])@P[i]['r'])[0,2]*1000
        f=g.sum()>max(15,3*ch)
        print(P[i]['no'],'候補',len(X),'体1',in1.sum(),'(距離 %.0f)'%d(X[in1]),'残り',rest.sum(),'体2',g.sum(),'(距離 %.0f)'%(d(Xr[g]) if g.any() else 0),'偶然',ch,'物の所の動き %.1f mm'%np.hypot(*mv),'<<<' if f else '',flush=True)

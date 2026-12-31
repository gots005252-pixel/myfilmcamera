# どの物差しが「どちらの形が正しいか」を当てるか（正解つき 4 場面で確かめる）
import sys;import warnings;warnings.simplefilter('ignore');from mesh import *;from agree import zs
def floorz(d): # 床の奥行き
    K=d.K;u,v=np.meshgrid(np.arange(W),np.arange(H));r=np.stack([(u-K[2])/K[0],(v-K[3])/K[1],np.ones((H,W))],-1);o=[]
    for i in range(d.N): w=r@d.R[i].T;q=(d.fl-d.t[i][1])/np.where(np.abs(w[...,1])<1e-6,1e-6,w[...,1]);X=w*q[...,None]+d.t[i];c=(d.V.min(0)+d.V.max(0))/2;rad=np.linalg.norm(d.V.max(0)-d.V.min(0));ok=(q>.05)&(np.linalg.norm(X-c,axis=-1)<rad*1.2);o.append(np.where(ok,q,0).astype(np.float32))
    return o
def warp(d,Z,FZ,i,js,col,gr): # 面（無い所は床、床も無ければ埋めた背景）で隣の写真を写した絵。戻り：色の差、似方5、似方9
    K=d.K;x0,x1,y0,y1=d.box[i];s=np.s_[y0:y1,x0:x1];u0,v0=np.meshgrid(np.arange(x0,x1),np.arange(y0,y1));z=Z[i][s];cov=np.isfinite(z);z=np.where(cov,z,FZ[i][s]);X=np.stack([(u0-K[2])/K[0]*z,(v0-K[3])/K[1]*z,z],-1)@d.R[i].T+d.t[i];A=col[i][s];E=[];S={5:[],9:[]}
    for j in js:
        p=(X-d.t[j])@d.R[j];zz=np.maximum(p[...,2],.01);u=(K[0]*p[...,0]/zz+K[2]).astype(np.float32);v=(K[1]*p[...,1]/zz+K[3]).astype(np.float32);b=cv2.remap(col[j],u,v,1,borderValue=(-999,)*3);zj=cv2.remap(np.where(np.isfinite(Z[j]),Z[j],9).astype(np.float32),u,v,0,borderValue=0);vis=(zj>p[...,2]-.004)&(z>0)&(b[...,0]>-1);E.append(np.where(vis,np.abs(A-b).mean(-1),np.nan))
        ga,gb=gr[i][s],cv2.remap(gr[j],u,v,1)
        for w in S: p_=lambda q:cv2.boxFilter(q,-1,(w,w));ma,mb=p_(ga),p_(gb);S[w].append(np.where(vis,(p_(ga*gb)-ma*mb)/np.sqrt(np.maximum(p_(ga*ga)-ma*ma,1)*np.maximum(p_(gb*gb)-mb*mb,1)),np.nan))
    E=np.sort(np.stack(E),0)[:3].mean(0);bg=np.abs(A-cv2.GaussianBlur(d.BG[i].astype(np.float32),(0,0),1.)).mean(-1);E=np.where(np.isnan(E),np.where(cov,60.,bg),E);o=[cv2.GaussianBlur(np.minimum(E,60).astype(np.float32),(0,0),1.)]
    for w in S: q=np.stack(S[w]);q=np.where(np.isnan(q),-1,q);o.append(np.sort(q,0)[-3:].mean(0).clip(0,1))
    return o,X,cov
def cells(d,ZA,ZB,cell,lo,m,only=None):
    FZ=floorz(d);col=[cv2.GaussianBlur(a.astype(np.float32),(0,0),1.) for a in d.I];gr=[cv2.cvtColor(a,cv2.COLOR_BGR2GRAY) for a in col];dirs=d.R[:,:,2];te=set(d.te);S=np.zeros((4,)+tuple(m));C=np.zeros(m)
    for i in d.tr:
        c=np.degrees(np.arccos(np.clip(dirs@dirs[i],-1,1)));js=[j for j in np.argsort(c) if c[j]>4 and j not in te][:6];a,XA,ca=warp(d,ZA,FZ,i,js,col,gr);b,XB,cb=warp(d,ZB,FZ,i,js,col,gr);x0,x1,y0,y1=d.box[i];za,zb=ZA[i][y0:y1,x0:x1],ZB[i][y0:y1,x0:x1];df=(ca!=cb)|(ca&cb&(np.abs(np.where(ca,za,0)-np.where(cb,zb,0))>.0005))
        V=[(a[0]-b[0])/np.sqrt(col[i][y0:y1,x0:x1].mean(-1)+8),b[1]-a[1],b[2]-a[2]]
        if d.true is not None: zt=d.ZT[i][y0:y1,x0:x1];t=np.isfinite(zt);er=lambda z,c:np.where(c&t,np.abs(np.where(c,z,0)-np.where(t,zt,0)).clip(0,.005),np.where(c|t,.005,0));V.append((er(za,ca)-er(zb,cb))*1e3)
        else: V.append(np.zeros_like(V[0]))
        for X,q in((XA,df&ca),(XB,df&cb)):
            c_=np.floor((X[q]-lo)/cell).astype(int);o=((c_>=0)&(c_<m)).all(1);k=tuple(c_[o].T);np.add.at(C,k,1)
            for r in range(4): np.add.at(S[r],k,V[r][q][o])
    from scipy.ndimage import gaussian_filter as G;c=G(C,.7);return np.stack([G(s,.7)/np.maximum(c,1e-9) for s in S]),C,c
if __name__=='__main__':
    for t,f in(('ik','ik4'),('sm','sm3'),('lg','lg3'),('v2','f_v2')):
        d=load('../'+t,'../h_'+t,60 if t=='v2' else 72);m=np.load(f+'_m.npz') if os.path.exists(f+'_m.npz') else None
        if m is None: V,F,_=mesh(d,np.load(f+'.npz'));np.savez(f+'_m.npz',V=V,F=F);m=dict(V=V,F=F)
        U=1.;cell=.006;lo=d.V.min(0)-.03;n=np.ceil((d.V.max(0)+.03-lo)/cell).astype(int);S,C,c=cells(d,zs(d,d.V,d.F),zs(d,m['V'],m['F']),cell,lo,n);np.savez('j_%s.npz'%t,S=S,C=C);k=C>20;T=S[3][k];wt=C[k]
        def auc(x,y,w): o=np.argsort(x);y=y[o];w=w[o];cn=np.cumsum(w*~y);return (w*y*cn).sum()/((w*y).sum()*(w*~y).sum())
        b=np.abs(T)>.3;print(t,'正解で新が良い升 %.0f %%'%(100*(wt*(T>0))[b].sum()/wt[b].sum()),'当てる力 AUC 色の差 %.2f 似方5 %.2f 似方9 %.2f'%tuple(auc(S[r][k][b],(T>0)[b],wt[b]) for r in range(3)),'0 で切った正答 %s'%[round(100*(wt*((S[r][k]>0)==(T>0)))[b].sum()/wt[b].sum()) for r in range(3)],flush=True)

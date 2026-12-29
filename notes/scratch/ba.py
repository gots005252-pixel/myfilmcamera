from lib import *
import scipy.sparse as sp,scipy.sparse.linalg as sl
FS=((1,1,'天板'),(0,0,'側面-'),(0,1,'側面+'),(2,0,'前後-'),(2,1,'前後+'))
def rod(w): return cv2.Rodrigues(np.asarray(w,float))[0]
def scratch(F,nm,R,t,K,n=30,step=120,half=80): # 戻り：(写真, 塊の番号, u, v)、塊の中心
    X=F[0];D,W=stack(F,nm,R,t,K);Da,Wa,sh=align(D,W,list(D));S0=sum(Wa[k]*Da[k] for k in Da);w0=sum(Wa.values());h,w=X.shape[:2];ys=np.arange(half,max(h-half,half)+1,step);xs=np.arange(half,max(w-half,half)+1,step);C=[(y,x) for y in ys for x in xs];o=[]
    for k in D:
        if not sh[k][2]: continue
        rw=w0-Wa[k];rf=np.where(rw>1e-6,(S0-Wa[k]*Da[k])/np.maximum(rw,1e-9),0)
        for b,(y,x) in enumerate(C):
            s=slice(y-half,y+half),slice(x-half,x+half)
            if (Wa[k][s]>0).mean()<.7: continue
            q=shift(Da[k][s],Wa[k][s],rf[s],rw[s],.0012)
            if not q[2] or q[2]<.25: continue
            dx,dy=q[0]+sh[k][0],q[1]+sh[k][1];P=X[y,x]-dx*PX*F[2]-dy*PX*F[3];u,v,_=proj(P,R[k],t[k],K);o.append((k,b,u,v))
    return o,[X[y,x] for y,x in C],(D,W,sh)
def ba(R,t,K,ci,pi,uv,X,wt,it=12,freeK=True,log=False): # 全部を同時に（姿勢・レンズ・点）。wt：観測の重み（1/画素）
    R,t,K,X=R.copy(),t.copy(),K.copy(),X.copy();nc,npt=len(R),len(X);n=len(ci);lam=1e-4;L=np.array([1,1,1,1,1e-3,1e-3])
    def res(R,t,K,X): q=np.einsum('nj,njk->nk',X[pi]-t[ci],R[ci]);z=q[:,2];x=q[:,0]/z;y=q[:,1]/z;r=x*x+y*y;d=1+K[4]*r+K[5]*r*r;return np.c_[K[0]*x*d+K[2],K[1]*y*d+K[3]]-uv,q,x,y,z,r,d
    c2=lambda e:np.log1p((e**2).sum(1)*wt**2/4).sum()*4
    e,*g=res(R,t,K,X);cost=c2(e)
    for _ in range(it):
        q,x,y,z,r,d=g;w=wt/np.sqrt(1+(e**2).sum(1)*wt**2/4);dd=2*K[4]+4*K[5]*r
        Jx=np.stack([K[0]*(d+x*x*dd),K[0]*x*y*dd,K[1]*x*y*dd,K[1]*(d+y*y*dd)],1).reshape(-1,2,2);Jq=np.zeros((n,2,3));Jq[:,:,0]=Jx[:,:,0]/z[:,None];Jq[:,:,1]=Jx[:,:,1]/z[:,None];Jq[:,:,2]=-(Jx[:,:,0]*x[:,None]+Jx[:,:,1]*y[:,None])/z[:,None]
        # カメラの座標での微小回転 a（R←R exp(a)）・移動 b（t←t+R b）：q' = q − a×q − b
        cr=np.zeros((n,3,3));cr[:,0,1]=-q[:,2];cr[:,0,2]=q[:,1];cr[:,1,0]=q[:,2];cr[:,1,2]=-q[:,0];cr[:,2,0]=-q[:,1];cr[:,2,1]=q[:,0]
        Jc=np.concatenate([Jq@cr,-Jq],2);Jp=Jq@R[ci].transpose(0,2,1);JK=np.zeros((n,2,6));JK[:,0,0]=x*d;JK[:,1,1]=y*d;JK[:,0,2]=1;JK[:,1,3]=1;JK[:,0,4]=K[0]*x*r;JK[:,1,4]=K[1]*y*r;JK[:,0,5]=K[0]*x*r*r;JK[:,1,5]=K[1]*y*r*r;JK*=L
        if not freeK: JK*=0
        rw=(np.arange(2*n).reshape(n,2)[:,:,None]);mk=lambda J,ix,s,N:sp.csr_matrix(((J*w[:,None,None]).ravel(),(np.broadcast_to(rw,J.shape).ravel(),np.broadcast_to((ix[:,None]*s+np.arange(s))[:,None,:],J.shape).ravel())),(2*n,N))
        A=sp.hstack([mk(Jc,ci,6,6*nc),mk(JK,np.zeros(n,int),6,6)]).tocsr();B=mk(Jp,pi,3,3*npt);b=-(e*w[:,None]).ravel();U=(A.T@A).toarray();V=np.zeros((npt,3,3));Jw=Jp*w[:,None,None];np.add.at(V,pi,np.einsum('nji,njk->nik',Jw,Jw));Wm=(A.T@B).tocsr();ga=A.T@b;gb_=B.T@b
        while True:
            Vi=np.linalg.inv(V+lam*np.eye(3)*(np.trace(V,axis1=1,axis2=2)[:,None,None]/3+1e-9)+1e-6*np.eye(3));VI=sp.bsr_matrix((Vi,np.arange(npt),np.arange(npt+1)),(3*npt,3*npt));Y=Wm@VI;S=U+np.diag(lam*np.diag(U)+1e-6)-(Y@Wm.T).toarray()
            # 置き方の自由度：全体の移動・回転・大きさは初めの姿勢へごく弱く引く
            S+=np.diag(np.r_[np.tile([1e2]*3+[1e3]*3,nc)*1e-2,np.full(6,1e-3)]);dc=np.linalg.solve(S,ga-Y@gb_);dp=VI@(gb_-Wm.T@dc);R2=np.array([R[i]@rod(dc[6*i:6*i+3]) for i in range(nc)]);t2=t+np.einsum('nij,nj->ni',R,dc[:6*nc].reshape(-1,6)[:,3:]);K2=K+dc[-6:]*L*(1 if freeK else 0);X2=X+dp.reshape(-1,3);e2,*g2=res(R2,t2,K2,X2);co=c2(e2)
            if co<cost or lam>1e3: break
            lam*=5
        done=cost-co<1e-5*cost
        if co<cost: R,t,K,X,e,g,cost=R2,t2,K2,X2,e2,g2,co;lam=max(lam/5,1e-7)
        if log: print('  ',round(cost,1),lam)
        if done: break
    return R,t,K,X,e
def sift(O):
    a=np.loadtxt(O+'/obs.txt');U,iv=np.unique(a[:,3:],axis=0,return_inverse=True);return a[:,0].astype(int),iv.ravel(),a[:,1:3],U

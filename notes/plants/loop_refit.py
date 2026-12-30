sc=(S*np.diag(E)).sum()/((A-ma)**2).sum()
pe=np.linalg.norm(inv(tp['t'][ix])-t,axis=1)*1e3;print('点が少ない・位置のずれた写真',[(int(i),int(obj[i][P0[i][0][:,1],P0[i][0][:,0]].sum()),round(float(pe[i]),1)) for i in tr_ if obj[i][P0[i][0][:,1],P0[i][0][:,0]].sum()<500 or pe[i]>2.5])
print('写真ごとの点の誤差の中央',[(int(i),round(float(np.median((P0[i][1]-Z[i][P0[i][0][:,1],P0[i][0][:,0]])[obj[i][P0[i][0][:,1],P0[i][0][:,0]]])*1e3),1)) for i in tr_[::4]])
@nb_.njit(parallel=True)
def vmed(V,Nv,D,ZR,R,t,K,use,band,vis,out,cnt,thr):
    for p in nb_.prange(len(V)):
        a=np.empty(len(D));m=0;f=0
        for q in range(len(use)):
            i=use[q];dx=V[p]-t[i];z=0.;x=0.;y=0.;nz=0.
            for k in range(3): z+=R[i,k,2]*dx[k];x+=R[i,k,0]*dx[k];y+=R[i,k,1]*dx[k];nz+=Nv[p,k]*dx[k]
            if z<.05: continue
            c=-nz/np.sqrt(x*x+y*y+z*z);u=int(K[0]*x/z+K[2]+.5);v=int(K[1]*y/z+K[3]+.5)
            if u<0 or v<0 or u>=D.shape[2] or v>=D.shape[1]: continue
            d=D[i,v,u]
            if d<=0: continue
            if abs(ZR[i,v,u]-z)<vis:
                if d-z>.004: f+=1
                if c>.3 and abs(d-z)<band: a[m]=-(d-z)*c;m+=1
        cnt[p]=m;thr[p]=f
        if m>=3: out[p]=np.median(a[:m])
def topo(F,nv):
    g=S_.coo_matrix((np.ones(len(F)*6),(np.r_[F[:,0],F[:,1],F[:,2],F[:,1],F[:,2],F[:,0]],np.r_[F[:,1],F[:,2],F[:,0],F[:,0],F[:,1],F[:,2]])),(nv,nv)).tocsr();g.data[:]=1;return g,np.asarray(g.sum(1)).ravel().clip(1)
def vnor(V,F): fn=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]);o=np.zeros_like(V);[np.add.at(o,F[:,k],fn) for k in range(3)];return o/(np.linalg.norm(o,axis=1)[:,None]+1e-15)
def orient(V,F): # 面積の符号で外向きに
    return F if (V[F[:,0]]*np.cross(V[F[:,1]],V[F[:,2]])).sum()>0 else F[:,::-1]
def zr(V,F): return np.stack([np.where(np.isfinite(z:=rast((V-t[i])@R[i],F.astype(np.int64),*K[:4],W,H)[0]),z,0).astype(np.float32) if i in P0 else np.zeros((H,W),np.float32) for i in range(N)])
def refit(V,F,Dm,its=3,band=.005,cut=1.,lam=.5):
    F=orient(V,F.astype(np.int64)).copy()
    for q in range(its):
        g,dg=topo(F,len(V));nv_=vnor(V,F);o=np.zeros(len(V));c=np.zeros(len(V),np.int64);f=c.copy();vmed(V,nv_,Dm,zr(V,F),R,t,k4,tr_.astype(np.int64),band,.002,o,c,f,) if False else vmed(V,nv_,Dm,zr(V,F),R,t,k4,tr_.astype(np.int64),band,.002,o,c,f)
        w=(c>=3)*1.;
        for _ in range(4): s=g@(o*w);ws=g@w;o=np.where(w+ws>0,(o*w+s)/np.maximum(w+ws,1e-9),0)*1.;w=np.minimum(1,w+(ws>0)*.3)
        V=V+nv_*np.clip(o,-.002,.002)[:,None]*.8
        # ならし（かどを残すため弱く）
        for a in(.5,-.52): V=V+lam*a*((g@V)/dg[:,None]-V)
        # 見通せる所の面を外す
        fs=(g@f+f)/(dg+1);cs=(g@c+c)/(dg+1);bad=fs>cut*cs+1;F=F[~bad[F].all(1)];F=clean(V,F)
    return V,F
def ev(nm,V,F): M=samp(V,F,250000);rep(nm,M[M[:,1]>fl+.006]);print('     すき間を覆う %.0f%%・物の抜け %.0f%%'%gaps(V,F),flush=True)
def full(P,rad,sc): return np.stack([dn(P,i,rad,sc) if i in P else np.zeros((H,W),np.float32) for i in range(N)])
D14=full(P0,14,12.);D8=full(P0,8,5.)
for nm,D_ in(('r14',D14),('r8',D8)):
    t0=time.time();V1,F1=fus(D_) if 'fus' in globals() else (0,0);ev(nm+' 前回の作り方',V1,F1);t1=time.time();V2,F2=refit(V1,F1,D_);ev(nm+' ＋面を点へ寄せ・見通しを外す %.0fs'%(time.time()-t1),V2,F2)

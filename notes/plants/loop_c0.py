def nb2(i,lim=45):
    d=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None];a=np.degrees(np.arccos(np.clip(d@d[i],-1,1)));l=np.linalg.norm(t-C0,axis=1);c=np.abs(a-10)+20*np.abs(np.log(l/l[i]));return np.array([j for j in np.argsort(c) if 3<a[j]<lim and not hold[j]][:6])
NBo=dict(NB);NB2={i:nb2(i) for i in range(N)};print('相手 3 枚未満：前 %d 枚 → 後 %d 枚'%(sum(len(NBo[i])<3 for i in tr_),sum(len(NB2[i])<3 for i in tr_)))
def near(i,SF): return cv2.dilate(SF[i].astype(np.uint8),np.ones((61,61)))>0
def bld(PTS,ZR,SF,bad,rad=8,sc=5.,old=True,cut=1.5,al=.3,its=3):
    Dn=full(PTS,rad,sc);Do=Dn.copy()
    if old:
        for i in tr_: Do[i]=np.where((Dn[i]==0)&~bad[i]&SF[i],ZR[i],Do[i])
    V,F=fus(Do,al=al);return refit(V,F,Dn,its=its,cut=cut)
def rnd2(V,F,vw,mem,th=.75,mg=.05):
    ZR,NR,SF=vw;T0=time.time();P1={};tot=0;st=[];bad=np.zeros((N,H,W),bool)
    for i in tr_:
        q=CD[i];q=q[near(i,SF)[q[:,1],q[:,0]]] if i not in mem else mem[i]['q'];js=NB2[i];z0=ZR[i][q[:,1],q[:,0]];x=np.clip(q[:,0,None]+[o[0] for o in RG[:17]],0,W-1);y=np.clip(q[:,1,None]+[o[1] for o in RG[:17]],0,H-1);sg=ZR[i][y,x]
        if i not in mem: mem[i]=dict(q=q,z=np.zeros(len(q)),ok=np.zeros(len(q),bool),sg=np.full(sg.shape,-1.),n=np.zeros(len(q),int))
        m=mem[i];todo=np.where(m['ok'],np.abs(z0-m['z'])>.001,(np.abs(sg-m['sg'])>.0015).mean(1)>.25);w0=np.nonzero(todo)[0];m['sg'][w0]=sg[w0]
        D,NN,nd=hints(i,q[w0],ZR,NR,False);s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,js,q[w0],D,NN,nd,.0015,STEP/2,3,CL[i],25.);tot+=co.sum();ok=(s>.8)&(su>=3)&(tx>1);w=np.nonzero(~ok&(tx>1))[0]
        D,NN,nd=hints(i,q[w0[w]],ZR,NR,True);s2,z2,su2,ma2,tx2,co,_=srch(I,R,t,k4,i,js,q[w0[w]],D,NN,nd,.004,STEP,3,CL[i],25.);tot+=co.sum();g=(s2>th)&(su2>=3)&(ma2>mg);z[w]=z2;ok[w[g]]=True
        m['z'][w0]=z;m['ok'][w0]=ok;k=m['ok'];P1[i]=(q[k],m['z'][k]);st.append((len(q),len(w0),len(w),g.sum()));b=np.zeros((H,W),np.uint8);e=q[w0[w[~g]]];b[e[:,1],e[:,0]]=1;bad[i]=cv2.dilate(b,np.ones((5,5)))>0
    iv=np.concatenate([np.full(len(P1[i][0]),i) for i in tr_]);X_=np.concatenate([lift(i,*P1[i]) for i in tr_]);k=back(X_,iv)>=2;PTS={}
    for i in tr_: a=k[iv==i];uv,z=P1[i];PTS[i]=(uv[a],split(i,uv[a],z[a]))
    Tm=time.time()-T0;V,F=bld(PTS,ZR,SF,bad);st=np.mean(st,0);Y=X_[k];d=tt.query(Y[Y[:,1]>fl+.005])[0]*1e3
    return V,F,PTS,bad,'｜点/枚 %d・調べた %d・合わず %d・見つけた %d、照合 %.0f 万回/枚、探す %.0f＋面 %.0f s、点の正しさ(2mm) %.0f%% %d 点'%(*st,tot/len(tr_)/1e4,Tm,time.time()-T0-Tm,100*(d<2).mean(),len(d))
def scr(nm,V,F,ex=''): M=samp(V,F,250000);rep(nm,M[M[:,1]>fl+.006]);vw=views(V,F);print('     すき間 %.0f%%・抜け %.0f%%・一致 %.0f%% %s'%(*gaps(V,F),agree(*vw),ex),flush=True);return vw

# 茎・枝：葉・花びらの素材を除いた残りの素材ごとに管を当て、「管でよく覆える素材」だけを茎・枝とする
s=open('run2.py').read();exec(s[:s.index("if __name__=='__main__':")].replace("if os.path.exists(pf)","if True"))
CLS,E_,R_,sm,Pv,Cv=pickle.load(open('/tmp/r2_%s.pkl'%TAG,'rb'));TC=[c for c in cl if c in('枝と茎','幹と枝')][0]
g=np.isfinite(Cv).all(1)
for m in sm: g&=np.linalg.norm(Cv-m,axis=1)>9
P0_,C0_=Pv[g],Cv[g];cv2.setRNGSeed(0);_,lab,cen=cv2.kmeans(C0_.astype(np.float32),4,None,(3,60,.05),5,cv2.KMEANS_PP_CENTERS);lab=lab.ravel();print('残りの素材',[(cen[k].round(0),int((lab==k).sum())) for k in range(4)])
Tq=samp(TV[TC],TT[TC],20000);vis=np.zeros(len(Tq),int)
for i in range(0,N,2): Z_=rast((AV-t[i])@R[i],AF,*k4,W,H)[0];u,z=proj(Tq,i);v=np.round(u).astype(int);q_=(v>=0).all(1)&(v[:,0]<W)&(v[:,1]<H);vis[q_]+=np.abs(Z_[v[q_,1],v[q_,0]]-z[q_])<.0015
Tv=Tq[vis>=3];ALL=[]
for k in range(4):
    Q=P0_[lab==k]
    if len(Q)<150: continue
    O_=[];D_=[];r_=[]
    for rad,r0 in((.006,.0012),(.010,.003),(.022,.008)):
        vs=Q[np.unique(np.round(Q/(rad/6)).astype(int),axis=0,return_index=True)[1]];kt=KT(vs)
        for p in Q[np.unique(np.round(Q/(rad/3)).astype(int),axis=0,return_index=True)[1]]:
            j=kt.query_ball_point(p,rad)
            if len(j)<6: continue
            c=vs[j].mean(0);w=np.linalg.svd(vs[j]-c,full_matrices=False)
            if w[1][0]>1.2*w[1][1]: O_.append(c);D_.append(w[2][0]);r_.append(r0)
    if len(O_)<10: continue
    O_,D_,r_=map(np.array,(O_,D_,r_));X,S=tfit(O_,D_,r_,GR,ZS,R,t,k4,RS,250,False);C=O_+X[:,:3];d=[]
    for a,x in zip(D_,X): h=np.array([0,1.,0]) if abs(a[1])<.8 else np.array([1.,0,0]);e=np.cross(a,h);e/=np.linalg.norm(e);v=a+x[3]*e+x[4]*np.cross(a,e);d.append(v/np.linalg.norm(v))
    d=np.array(d);r=np.exp(X[:,5]);o=S>.45;cov=0.
    if o.sum()>5: # 素材の点が、置いた管の表面に乗る割合
        dd,jj=KT(C[o]).query(Q,12);v=Q[:,None]-C[o][jj];al=np.abs((v*d[o][jj]).sum(-1));pr=np.sqrt(np.maximum((v**2).sum(-1)-al**2,0));cov=((np.abs(pr-r[o][jj])<np.maximum(.0012,.3*r[o][jj]))&(al<np.maximum(.004,r[o][jj]))).any(1).mean()
    print('素材',cen[k].round(0),'管 %d、点数 中央 %.2f、管で覆える割合 %.0f%%'%(len(C),np.median(S),100*cov),flush=True);ALL.append((cov,k,C,d,r,S))
use=[a for a in ALL if a[0]>.55] or [max(ALL,key=lambda a:a[0])];C=np.concatenate([a[2] for a in use]);d=np.concatenate([a[3] for a in use]);r=np.concatenate([a[4] for a in use]);S=np.concatenate([a[5] for a in use])
for th in(.2,.35,.5):
    kp,sg,l,ln=link(C,d,r,S,th)
    if not sg: continue
    c,sf=tpoints(C,r,sg);dr=KT(sf).query(Tv)[0];dp=TO[TC].query(sf)[0];print('しきい値 %.2f：つながり %d 本｜見えている%sの 2 mm 以内 %.0f%%（3 mm %.0f%%）｜置いた管のうち本物の 2 mm 以内 %.0f%%'%(th,(ln>.012).sum(),TC,100*(dr<.002).mean(),100*(dr<.003).mean(),100*(dp<.002).mean()),flush=True)
pickle.dump((C,d,r,S),open('/tmp/tube_%s.pkl'%TAG,'wb'))

exec(open('/home/claude/refl/syn.py').read().split("names={1:")[0])
wd=np.concatenate([((ph[i][A[i]['id']==6]/255.)**2.2/EX)[::50] for i in V]);Lt=np.median(wd,0);print('机の色',np.round(Lt,3))
for o,nm in((3,'陶器のマグ'),(1,'黒い半つやの箱')):
    X=[];N=[];rng=np.random.default_rng(0)
    for i in V[::3]: m=np.nonzero((A[i]['id']==o).ravel())[0];m=rng.choice(m,min(400,len(m)),False);X.append(A[i]['X'].reshape(-1,3)[m]);N.append(A[i]['N'].reshape(-1,3)[m])
    X,N=np.concatenate(X),np.concatenate(N);I,W,cs,r,Dt,St=collect(X,N,o);k=(W>0).sum(0)>=8;X,N,I,W,cs,r,Dt,St=X[k],N[k],I[:,k],W[:,k],cs[:,k],r[:,k],Dt[:,k],St[:,k];bn,bw=basis(r);D0=np.stack([wmed(Dt[...,c],W) for c in range(3)],-1);e=lambda q,j=slice(None):255*np.abs(sr(q*EX)-sr(D0*EX)).mean(-1)[j];sd=np.abs(N[:,1])<.5;w=W>0
    med=np.stack([wmed(I[...,c],W) for c in range(3)],-1);p20=np.stack([wmed(I[...,c],W,.2) for c in range(3)],-1);D,E,_,a=fit_gloss(I,W,cs,bn,bw);S1=np.clip(I-D,0,None);Tb=table(X,r,cs,0.,Lt);D2,E2,_,_=fit_gloss(I-Tb,W,cs,bn,bw);S2=np.clip(I-D2,0,None);cc=lambda s:np.corrcoef(s.mean(2)[w]**.5,St.mean(2)[w]**.5)[0,1]
    b=lambda q:(255*(sr(q*EX)-sr(D0*EX))).mean(0).round(1).tolist()
    print(nm,'面の色の誤差：中央値 %.1f、暗い側 %.1f、分離 %.1f、分離＋机の計算 %.1f'%(e(med).mean(),e(p20).mean(),e(D).mean(),e(D2).mean()),'｜色の偏り RGB 中央値',b(med),'分離',b(D),'＋机',b(D2),'｜反射の相関 %.2f → %.2f'%(cc(S1),cc(S2)))

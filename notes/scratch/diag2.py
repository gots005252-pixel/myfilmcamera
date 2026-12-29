from lib import *
O='/home/claude/q6S';nm,R,t,K=load(O);ax,pos=box(O)
for (i,j,s) in ((1,1,'天板'),(0,0,'側面-'),(0,1,'側面+'),(2,0,'前後-'),(2,1,'前後+')):
    F=face(ax,pos,i,j);D,W=stack(F,nm,R,t,K);Da,Wa,sh=align(D,W,list(D));k=[q for q in sh if sh[q][2]];d=np.array([sh[q][:2] for q in k])*PX*1e3;c=F[0].reshape(-1,3).mean(0);V=t[k]-c;n=V@F[1];T=np.c_[V@F[2]/n,V@F[3]/n]
    # d = c0 + h*T（面の高さの誤差による見かけのずれ）
    if len(k)<6: continue
    A=np.zeros((2*len(k),3));A[::2,0]=1;A[1::2,1]=1;A[::2,2]=T[:,0];A[1::2,2]=T[:,1];x=np.linalg.lstsq(A,d.ravel(),rcond=None)[0]
    for _ in range(10): r=(d.ravel()-A@x).reshape(-1,2);w=np.repeat(1/np.sqrt(1+(np.linalg.norm(r,axis=1)/.3)**2),2);x=np.linalg.lstsq(A*w[:,None],d.ravel()*w,rcond=None)[0]
    r=np.linalg.norm((d.ravel()-A@x).reshape(-1,2),axis=1);r0=np.linalg.norm(d-np.median(d,0),axis=1);print(s,len(k),'高さの誤差 %.2f mm'%x[2],'ずれ 中央 %.2f → 除くと %.2f mm'%(np.median(r0),np.median(r)),'写真',[(q,round(float(e),1)) for q,e in zip(k,r) if e>.7])

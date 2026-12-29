from ba import *
O='/home/claude/q6S';nm,R,t,K=load(O);ax,pos=box(O);ci,pi,uv,X=sift(O);n0=len(ci);F={s:face(ax,pos,i,j) for i,j,s in FS};SCR={s:scratch(F[s],nm,R,t,K) for s in F}
for s in F: o=SCR[s][0];print(s,'塊の観測',len(o),'写真',len({q[0] for q in o}))
def run(use,w):
    c,p,u,P=[ci],[pi],[uv],[X];n=len(X)
    for s in use:
        o,C,_=SCR[s]
        if not o: continue
        a=np.array(o);c.append(a[:,0].astype(int));p.append(n+a[:,1].astype(int));u.append(a[:,2:]);P.append(np.array(C));n+=len(C)
    c,p,u,P=map(np.concatenate,(c,p,u,P));wt=np.r_[np.full(n0,1/.45),np.full(len(c)-n0,w/.45)];r=ba(R,t,K,c,p,u,P,wt);return r,np.linalg.norm(r[4][:n0],axis=1),np.linalg.norm(r[4][n0:],axis=1),(c[n0:],p[n0:],r[3])
def score(s,R1,t1,K1): # 使っていない面 s：新しい姿勢で展開し直して（高さの誤差は除く）写真ごとのずれと 2 群の相関
    D,W=stack(F[s],nm,R1,t1,K1);Da,Wa,sh=align(D,W,list(D));k=[q for q in sh if sh[q][2]];d=np.array([sh[q][:2] for q in k])*PX*1e3;f=F[s];V=t1[k]-f[0].reshape(-1,3).mean(0);z=V@f[1];T=np.c_[V@f[2]/z,V@f[3]/z];A=np.zeros((2*len(k),3));A[::2,0]=1;A[1::2,1]=1;A[::2,2]=T[:,0];A[1::2,2]=T[:,1];y=d.ravel();w=np.ones(len(y))
    for _ in range(15): x=np.linalg.lstsq(A*w[:,None],y*w,rcond=None)[0];r=np.linalg.norm((y-A@x).reshape(-1,2),axis=1);w=np.repeat(1/np.sqrt(1+(r/.3)**2),2)
    return len(k),np.median(r),np.percentile(r,90),split_corr(D,W)
if __name__=='__main__':
    r0,e0,_,_=run([],1);print('傷なしで調整し直し：残差 中央 %.3f px 動き 中央 %.2f mm'%(np.median(e0),1e3*np.median(np.linalg.norm(r0[1]-t,axis=1))),flush=True);base={s:score(s,*r0[:3]) for s in F}
    for w in(1,3):
        for s in F:
            r,e,es,_=run([q for q in F if q!=s],w);v=score(s,*r[:3]);print('重み',w,'取り置き',s,'写真 %d→%d ずれ 中央 %.2f→%.2f 9割 %.2f→%.2f mm 2群の相関 %.2f→%.2f'%sum(((a,b) for a,b in zip(base[s],v)),()),'特徴点の残差 %.3f 傷 %.3f px'%(np.median(e),np.median(es)),flush=True)

# 採点：枝ごとの長さで、段ごとに見つかった割合と、余分
def dens(pl,rs=None,st=.0007):
    o=[];q=[]
    for k,p in enumerate(pl):
        for a,b in zip(p[:-1],p[1:]): n=max(1,int(np.linalg.norm(b-a)/st));f=(np.arange(n)+.5)[:,None]/n;o.append(a*(1-f)+b*f);q.append(np.full(n,k))
    return np.concatenate(o),np.concatenate(q)
def score(pl,name=''):
    Q,qi=dens(pl);kt=KT(Q);T_,ti=dens([b['P'] for b in SKT]);tr=np.concatenate([np.repeat(.5*(b['r'][:-1]+b['r'][1:]),np.maximum(1,(np.linalg.norm(np.diff(b['P'],axis=0),axis=1)/.0007).astype(int))) for b in SKT]);od=np.array([b['od'] for b in SKT])[ti];tol=np.maximum(.003,.5*tr);hit=kt.query(T_)[0]<tol
    d,j=KT(T_).query(Q);pr=(d<np.maximum(.003,.5*tr[j])).mean();log(name,'長さの再現（段 0〜3、3 mm 以内）',[round(100*hit[od==o].mean()) for o in range(max(b['od'] for b in SKT)+1)],'置いた長さ %.0f mm のうち正しい %.0f%%、1〜2 段の細い所を除き 5 mm 超の外れ %.0f%%'%(len(Q)*.7,100*pr,100*(d>.005).mean()));return hit,pr
if SKT:
    pl=[P[p] for p,_ in paths];score(pl,'つないだ枝')
    r_=[]
    for i in(0,N//2,N*2//3):
        im=I0[i].copy();im2=im.copy()
        for b in SKT:
            if b['od']<3: u,_=proj(b['P'],i);cv2.polylines(im2,[np.round(u*8).astype(np.int32)],False,((0,0,255),(0,200,255),(255,200,0))[b['od']],2,8,3)
        for p,_ in paths: u,_=proj(P[p],i);cv2.polylines(im,[np.round(u*8).astype(np.int32)],False,(0,220,255),2,8,3)
        u,_=proj(BC[None],i);x,y=u[0].astype(int);c_=np.s_[max(y-420,0):y+300,max(x-480,0):x+480];r_.append(np.vstack([cv2.resize(a[c_],(760,570)) for a in(im,im2)]))
    cv2.imwrite('o.jpg',np.hstack(r_))

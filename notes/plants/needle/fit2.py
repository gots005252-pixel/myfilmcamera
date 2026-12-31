# 房（松葉が 1 点から放射状に出る、くり返しの要素）を単位に合わせる。使い方：fit2.py <pad> <出力> [房の数] [1 房の本数] [回数]
from fit1 import *
from scipy.ndimage import distance_transform_edt
def main(f,out,NT=700,NK=36,IT=500,seed=0,deep=.004,test_every=100,z=None,TE=True):
    z=z or pickle.load(open(f,'rb'));I,BG,ZL,WT,OX=prep(z);N=len(I);te=np.arange(5,N,10) if TE else np.arange(0);tr=np.setdiff1d(np.arange(N),te);rng=np.random.default_rng(seed);G,F=hull(z);tag=os.path.basename(f)[4:-4];vis=np.load('vis_%s.npy'%tag) if os.path.exists('vis_%s.npy'%tag) else None
    lo=G.min(0)-.0045;g=((G-lo)/.0015+.5).astype(int);V=np.zeros(g.max(0)+4,bool);V[tuple(g.T)]=True;dt=distance_transform_edt(V)*.0015;dg=dt[tuple(g.T)];inside=lambda X:V[tuple(np.clip(((X-lo)/.0015+.5).astype(int),0,np.array(V.shape)-1).T)]
    L=.010
    sd=np.load('sd_%s.npz'%tag);SG,SS=sd['G'],sd['a']
    def place(m,have,sep=float(os.environ.get('SEP','.0027'))): # 放射の中心らしさの高い順に、互いに離して置く
        o=[];kt=KT(SG);dead=np.zeros(len(SG),bool)
        for h in have: dead[kt.query_ball_point(h,sep)]=True
        for i in np.argsort(-SS):
            if dead[i]: continue
            o.append(SG[i]);dead[kt.query_ball_point(SG[i],sep)]=True
            if len(o)>=m: break
        return np.array(o)
    def dirs(c,k): # 先が葉の中に入る向きを選ぶ
        e=rng.normal(size=(len(c),k*4,3))+[0,.6,0];e/=np.linalg.norm(e,axis=-1)[...,None];ok=inside((c[:,None]+e*L).reshape(-1,3)).reshape(len(c),-1);j=np.argsort(~ok,axis=1,kind='stable')[:,:k];return np.take_along_axis(e,j[...,None],1)*L*rng.uniform(.9,1.1,(len(c),k,1))
    T=place(NT,np.zeros((0,3)));D=dirs(T,NK);C=np.tile([.12,.22,.12],(NT,NK,1))*rng.uniform(.6,1.4,(NT,NK,1));O=np.full((NT,NK),.6)
    oT,oD,oC,oO=Adam(T,float(os.environ.get('LT','.00008'))),Adam(D,.0004),Adam(C,.012),Adam(O,.025);t0=time.time();ls=[]
    ab=lambda:(np.repeat(T,NK,0)+D.reshape(-1,3)*.04,np.repeat(T,NK,0)+D.reshape(-1,3))
    def test():
        A,B=ab();r=[];o=j=None
        for j in te: o=np.zeros(I[j].shape,np.float32);one(A,B,C.reshape(-1,3),O.ravel(),z['R'][j],z['t'][j],z['K1'],*OX[j],I[j],BG[j],ZL[j],WT[j],A[:1],A[:1],A[:1],O.ravel()[:1],o,False,RN);m=np.abs(BG[j]-I[j]).sum(-1)>.06;r.append(psnr(o,I[j],m))
        return np.mean(r),o,j
    def rep(it):
        A,B=ab();g=O.ravel()>.25
        if len(te): p,o,j=test();print('%5.0f s 回 %d 誤差 %.0f 取り置き PSNR %.2f 長さ %.1f mm 濃さ %s'%(time.time()-t0,it,np.mean(ls[-40:] or [0]),p,1e3*np.median(np.linalg.norm(D,axis=-1)),np.percentile(O,[10,50,90]).round(2)),flush=True);cv2.imwrite('o.jpg',np.clip(np.hstack([I[j],o])*255*1.4,0,255).astype(np.uint8))
        if len(z.get('LC',[])): nev(A[g],B[g],z['LC'],vis,'  ');TC=z['LC'].reshape(-1,52,7,3)[:,:,:3].mean((1,2));w=T[O.mean(1)>.3];r=T+rng.normal(size=T.shape)*.004;print('   房 %d：正解の房から 2/3 mm 以内 %s｜でたらめにずらす %s、正解の房の再現 3 mm %d%%'%(len(w),[round(100*(KT(TC).query(w)[0]<x).mean()) for x in(.002,.003)],[round(100*(KT(TC).query(r)[0]<x).mean()) for x in(.002,.003)],100*(KT(w).query(TC)[0]<.003).mean()),flush=True)
    rep(0)
    for it in range(IT):
        js=rng.choice(tr,2,replace=False);A,B=ab();gA,gB,gC,gO,l=two(js,A,B,C.reshape(-1,3).copy(),O.ravel().copy(),z['R'],z['t'],z['K1'],OX,I,BG,ZL,WT,RN);ls.append(l.sum());fa=.15**(it/IT)
        gA,gB=gA.sum(0).reshape(NT,NK,3),gB.sum(0).reshape(NT,NK,3);gT=(gA+gB).sum(1);gD=.04*gA+gB;s=np.median(np.abs(gD).sum(-1))+1e-9;ln=np.linalg.norm(D,axis=-1);md=np.median(ln);gD+=((ln-md)/md*3)[...,None]*D/ln[...,None]*s
        oT.step(gT,fa);oD.step(gD,fa);oC.step(gC.sum(0).reshape(C.shape),fa);oO.step(gO.sum(0).reshape(O.shape)-0,fa);np.clip(O,.02,.95,O);np.clip(C,.01,1,C)
        if it%50==49 and it<IT*.75:
            L=md;a,b=np.nonzero(O<.12)   # 消えた松葉は同じ房の中で向きを変える
            if len(a): D[a,b]=dirs(T[a],1)[:,0];O[a,b]=.4;[o.m.__setitem__((a,b),0) for o in(oD,oC,oO)];[o.v.__setitem__((a,b),0) for o in(oD,oC,oO)]
            w=O.mean(1);k=np.argsort(w)[:NT//25];k=k[w[k]<.35]   # 役に立たない房は、まばらな所へ
            if len(k): T[k]=place(len(k),np.delete(T,k,0));D[k]=dirs(T[k],NK);O[k]=.5;C[k]=np.median(C,(0,1));[(o.m.__setitem__(k,0),o.v.__setitem__(k,0)) for o in(oT,oD,oC,oO)]
        if it%test_every==test_every-1 or it==IT-1: rep(it+1)
    np.savez(out,T=T,D=D,C=C,O=O);return T,D,C,O
if __name__=='__main__': a=sys.argv;main(a[1],a[2],*[int(x) for x in a[3:6]])

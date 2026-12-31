# 使い方：fit1.py <pad_*.pkl> <出力> [本数] [回数]
from fit import *
from scipy.spatial import cKDTree as KT
def nev(A,B,LC,w=None,name='',tol=.0015,ang=20,rng=np.random.default_rng(0)): # 1 本ずつの採点：正解の松葉との距離と向き。比べる相手は向きだけでたらめにした物
    TA=LC[:,:3].mean(1);TB=LC[:,6];Td=(TB-TA)/np.linalg.norm(TB-TA,axis=1)[:,None];f=np.linspace(.1,.95,9);TP=(TA[:,None]+(TB-TA)[:,None]*f[None,:,None]).reshape(-1,3);TI=np.repeat(np.arange(len(TA)),9);kt=KT(TP);ca=np.cos(np.radians(ang))
    def hit(P,d): # 点ごとに、近くて向きの合う正解があるか
        r=np.zeros(len(P),bool);D,J=kt.query(P,24,distance_upper_bound=tol)
        for q in range(24): g=np.isfinite(D[:,q]);r[g]|=np.abs((Td[TI[J[g,q]]]*d[g]).sum(1))>ca
        return r
    d=(B-A)/(np.linalg.norm(B-A,axis=1)[:,None]+1e-9);h=lambda d_:np.mean([hit(A+(B-A)*g,d_) for g in(.25,.5,.75)],0).mean()
    e=rng.normal(size=d.shape);e/=np.linalg.norm(e,axis=1)[:,None];pr=h(d);rd=h(e)
    P=(A[:,None]+(B-A)[:,None]*f[None,:,None]).reshape(-1,3);PI=np.repeat(np.arange(len(A)),9);k2=KT(P);D,J=k2.query(.5*(TA+TB),24,distance_upper_bound=tol);r=np.zeros(len(TA),bool)
    for q in range(24): g=np.isfinite(D[:,q]);r[g]|=np.abs((d[PI[J[g,q]]]*Td[g]).sum(1))>ca
    out=dict(本数=len(A),正しさ=round(100*pr),向きでたらめ=round(100*rd),再現=round(100*r.mean()),位置だけ=round(100*(kt.query(.5*(A+B))[0]<tol).mean()))
    if w is not None: out['見える葉の再現']=round(100*r[w>=5].mean())
    print(name,out,flush=True);return out
def psnr(a,b,m): return -10*np.log10(((a-b)[m]**2).mean())
if __name__=='__main__':
    f,out=sys.argv[1:3];NN=int(sys.argv[3]) if len(sys.argv)>3 else 24000;IT=int(sys.argv[4]) if len(sys.argv)>4 else 500
    z=pickle.load(open(f,'rb'));I,BG,ZL,WT,OX=prep(z);N=len(I);te=np.arange(5,N,10);tr=np.setdiff1d(np.arange(N),te);rng=np.random.default_rng(0);G,F=hull(z);print('升',len(G),flush=True)
    vis=np.load('vis_%s.npy'%os.path.basename(f)[4:-4]) if os.path.exists('vis_%s.npy'%os.path.basename(f)[4:-4]) else None
    L0=.010;M=G[rng.integers(len(G),size=NN)]+rng.uniform(-.0008,.0008,(NN,3));d=rng.normal(size=(NN,3))+[0,.5,0];d/=np.linalg.norm(d,axis=1)[:,None]
    A=M-d*L0/2;B=M+d*L0/2;C=np.tile([.12,.22,.12],(NN,1))*rng.uniform(.6,1.4,(NN,1));O=np.full(NN,.6)
    oA,oB,oC,oO=Adam(A,.00025),Adam(B,.00025),Adam(C,.012),Adam(O,.025);t0=time.time();ls=[]
    def test():
        r=[];
        for j in te: o=np.zeros(I[j].shape,np.float32);one(A,B,C,O,z['R'][j],z['t'][j],z['K1'],*OX[j],I[j],BG[j],ZL[j],WT[j],A[:1],A[:1],A[:1],O[:1],o,False,RN);m=np.abs(BG[j]-I[j]).sum(-1)>.06;r.append(psnr(o,I[j],m));
        return np.mean(r),o,j
    print('はじめ',test()[0]);nev(A,B,z['LC'],vis,'はじめ')
    for it in range(IT):
        js=rng.choice(tr,2,replace=False);gA,gB,gC,gO,L=two(js,A,B,C,O,z['R'],z['t'],z['K1'],OX,I,BG,ZL,WT,RN);ls.append(L.sum());fa=.15**(it/IT)
        gA,gB=gA.sum(0),gB.sum(0);s=np.median(np.abs(gA).sum(1))+1e-9;D=B-A;l=np.linalg.norm(D,axis=1);md=np.median(l);k=((l-md)/md*2)[:,None]*D/l[:,None]*s*.6;gA-=k;gB+=k   # 長さは全体の中央へ
        oA.step(gA,fa);oB.step(gB,fa);oC.step(gC.sum(0),fa);oO.step(gO.sum(0),fa);np.clip(O,.02,.95,O);np.clip(C,.01,1,C)
        if it%50==49 and it<IT*.75: # 消えた物・写らない物は、描けていない所へ移す
            bad=np.nonzero(O<.12)[0];q=rng.choice(np.nonzero(O>.3)[0],len(bad));e=rng.normal(size=(len(bad),3))*.0012;A[bad]=A[q]+e;B[bad]=B[q]+e+rng.normal(size=e.shape)*.002;C[bad]=C[q];O[bad]=.4
            for o in(oA,oB,oC,oO): o.m[bad]=0;o.v[bad]=0
        if it%100==99 or it==IT-1: g=O>.25;p,o,j=test();print('%5.0f s 回 %d 誤差 %.0f 取り置き PSNR %.2f 長さ %.1f mm 濃さ %s'%(time.time()-t0,it+1,np.mean(ls[-40:]),p,1e3*md,np.percentile(O,[10,50,90]).round(2)));nev(A[g],B[g],z['LC'],vis,'  ')
    np.savez(out,A=A,B=B,C=C,O=O);cv2.imwrite('o.jpg',np.clip(np.hstack([I[j],o])*255*1.4,0,255).astype(np.uint8))

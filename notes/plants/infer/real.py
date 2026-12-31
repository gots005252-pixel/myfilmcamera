# 写真から認識した木（grow.py の結果）に、見えない枝と葉の推測を足す：<scan> <Harness の出力> 60
s_=open('grow.py').read();exec(s_[:s_.index("CNT=np.zeros((N")])
import infer,leaf,evi
TR0=pickle.load(open('/tmp/tree_%s.pkl'%TAG,'rb'));Kh=np.array([K[0]/2,K[1]/2,(K[2]-1)/2,(K[3]-1)/2]);ZH=ZS[:,:h2,:w2].astype(np.float32);C2=CLS.copy();C2[(C2==0)&(ZH==0)]=0
MG=float(os.environ.get('MG','.008'));kw=dict(x.split('=') for x in sys.argv[4:]);kw={k:float(v) for k,v in kw.items()};sel=np.linspace(0,N-1,32).astype(int);A=(C2[sel],ZH[sel],R[sel],t[sel],Kh,YR2);see=lambda X:infer.look(np.asarray(X,float),*A[:5],MG)
infer.orders(TR0);bi=lambda i:np.stack([cv2.resize(I0[i],(w2,h2),interpolation=cv2.INTER_AREA)[...,k] for k in range(3)],-1)
Q=lambda X:(X-m2)@Q_*s_+m1;T=np.load(D+'/truth.npz');nl=20 if 'b2' in TAG else 7;LC=Q(T['葉|V']).reshape(-1,nl,3)
VT=[];FT=[];o_=0
for c_ in [k[:-2] for k in T.files if k.endswith('|V')]: v=Q(T[c_+'|V']);VT.append(v);FT.append(T[c_+'|T']+o_);o_+=len(v)
VT=np.concatenate(VT);FT=np.concatenate(FT).astype(np.int64);src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."));nv=[np.zeros(len(b['P'])) for b in SKT]
for i in range(N): # 正解の骨組みの点が何枚に写るか（採点だけに使う）
    z_=rast((VT-t[i])@R[i],FT,*Kh,W//2,H//2)[0]
    for b,n_ in zip(SKT,nv): u,d_=proj(b['P'],i);v=np.round((u-.5)/2).astype(int);g=(v>=0).all(1)&(v[:,0]<W//2)&(v[:,1]<H//2);n_[g]+=np.abs(z_[v[g,1],v[g,0]]-d_[g])<b['r'][g]*1.3+.0004
SD=int(os.environ.get('SEED','0'));evi.ev(TR0,TR0,SKT,LC,see,'推測なし');t1=time.time();TR,M,S=infer.infer(TR0,*A,np.random.default_rng(SD),mg=MG,verbose=log,**kw);log('推測 %.0f s'%(time.time()-t1));evi.ev(TR,TR0,SKT,LC,see,'推測',nv)
n=np.bincount([b['od'] for b in TR if b['inf']],minlength=9);T2,_,_=infer.infer(TR0,*A,np.random.default_rng(SD),mg=MG,use_photo=False,use_leaf=False,fixn=n,verbose=lambda *a:0);evi.ev(T2,TR0,SKT,LC,see,'学んだ形をでたらめに置く',nv)
lf=leaf.leaves(TR,*A,np.random.default_rng(1),M['rho'],I=[bi(i) for i in sel],mg=MG,Kc=4,verbose=log);leaf.evl(lf[0],lf[3],LC,see,np.random.default_rng(2),M['rho'],'葉')
pickle.dump(dict(TR=TR,TR0=TR0,lf=lf,SKT=SKT,LC=LC,R=R,t=t,K=K),open('real_%s.pkl'%TAG,'wb'))

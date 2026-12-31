# 写真に写っている枝だけで見た再現（正解の形で隠れを計算。葉に隠れた枝は数えない）
exec(open('load.py').read());src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."))
T=np.load(D+'/truth.npz');V=[];F=[];o=0
for c in [k[:-2] for k in T.files if k.endswith('|V')]: v=(T[c+'|V']-m2)@Q_*s_+m1;V.append(v);F.append(T[c+'|T']+o);o+=len(v)
V=np.concatenate(V);F=np.concatenate(F).astype(np.int64);kh=np.array([K[0]/2,K[1]/2,(K[2]+.5)/2-.5,(K[3]+.5)/2-.5]);sc_=open('score.py').read();exec(sc_[:sc_.index("def score")])
P,qi=dens([b['P'] for b in SKT]);r=np.concatenate([np.interp(np.linspace(0,1,(qi==k).sum()),np.linspace(0,1,len(b['r'])),b['r']) for k,b in enumerate(SKT)]);od=np.array([b['od'] for b in SKT])[qi];n=np.zeros(len(P),int)
for i in range(N):
    z=rast((V-t[i])@R[i],F,*kh,W//2,H//2)[0];u,d=proj(P,i);v=np.round((u-.5)/2).astype(int);g=(v>=0).all(1)&(v[:,0]<W//2)&(v[:,1]<H//2);n[g]+=np.abs(z[v[g,1],v[g,0]]-d[g])<r[g]*1.3+.0004
for f in sys.argv[4:]:
    TR,_=pickle.load(open(f,'rb'));Q,_=dens([b['P'] for b in TR]);h=KT(Q).query(P)[0]<np.maximum(.003,.5*r)
    print(f,'段ごと：4 枚以上に写る割合 %',[round(100*(n[od==o]>=4).mean()) for o in range(od.max()+1)],'写る枝のうち再現 %',[round(100*h[(od==o)&(n>=4)].mean()) if ((od==o)&(n>=4)).any() else None for o in range(od.max()+1)],'10 枚以上に写る枝では',[round(100*h[(od==o)&(n>=10)].mean()) if ((od==o)&(n>=10)).any() else None for o in range(od.max()+1)])

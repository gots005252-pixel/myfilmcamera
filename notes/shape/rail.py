exec(open('/home/claude/shp/sh.py').read())
from real import Rec
o=Rec('水飲み場');C=np.array(o.t);Dt={}
for n in('手すり前','手すり横'):
    d=pickle.load(open('refl/%s.pkl'%n,'rb'));sh=d['sh'];ij=np.stack(np.meshgrid(np.arange(1,sh[0],3),np.arange(2,sh[1],max(1,sh[1]//30)),indexing='ij'),-1).reshape(-1,2);k=ij[:,0]*sh[1]+ij[:,1];X=d['X'].reshape(-1,3)[k];N=d['N'].reshape(-1,3)[k];I=d['I'][:,k].astype(np.float32);W=d['W'][:,k];g=(W>0).sum(0)>=8;Dt[n]=dict(X=X[g],N=N[g],I=I[:,g],W=W[:,g],row=ij[g,0],sh=sh)
Fi=DIR[DIR[:,1]>-.98];rng=np.random.default_rng(0)
for a,b in(('手すり横','手すり前'),('手すり前','手すり横')):
    A,B=Dt[a],Dt[b];cs,r=geo(A['X'],A['N'],C);bn,bw=basis(r);T,E,_=fit_metal(A['I'],A['W'],bn,bw);T0=np.median(T,0);ME=raster(E);MC=cover(r,(A['W']>0).astype(float))
    V=C[:,None]-B['X'][None];V/=np.linalg.norm(V,axis=2,keepdims=True);c=cost_metal(B['I'],B['W'],V,Fi,ME,MC,T0);e=np.degrees(np.arccos(np.clip(Fi[c.argmin(0)]*1@np.eye(3)*1 if 0 else (Fi[c.argmin(0)]*B['N']).sum(1),-1,1)))
    # 比較：写真に写ったという事実だけ（見えた向きの平均）
    mv=(V*B['W'][...,None]).sum(0);mv/=np.linalg.norm(mv,axis=1,keepdims=True);e0=np.degrees(np.arccos(np.clip((mv*B['N']).sum(1),-1,1)))
    ax=np.cross(B['N'][0],B['N'][np.argmin(np.abs(B['N']@B['N'][0]))]);ax/=np.linalg.norm(ax);el=lambda n:np.degrees(np.arctan2(n@np.cross(ax,[0,1.,0])/np.linalg.norm(np.cross(ax,[0,1.,0])),n[:,1]))
    # 長さ方向に同じ形（等断面）と分かれば、行ごとにまとめて決められる
    rows=np.unique(B['row']);cr=np.stack([np.median(c[:,B['row']==q],1) for q in rows],1);nr=Fi[cr.argmin(0)];Nt=np.stack([B['N'][B['row']==q][0] for q in rows]);er=np.degrees(np.arccos(np.clip((nr*Nt).sum(1),-1,1)));w=lambda q:(q+180)%360-180
    tr,es=el(Nt),el(nr);dd=w(es-tr);print('==',a,'の光の地図で',b,'の形を当てる：点',len(e),'向きの誤差 中央 1点ずつ %.0f°、行ごと %.0f°（写った向きの平均だけ %.0f°）'%(np.median(e),np.median(er),np.median(e0)),'｜円周方向の角度だけ：誤差 中央 %.0f°'%np.median(np.abs(dd)))
    s_=np.arange(len(rows))*3/110*2*np.pi*(16.5 if b.endswith('前') else 15.9);ord_=np.argsort(tr);k=np.abs(dd)<60;p=np.polyfit(tr[k],es[k],1);print('   角度の対応（傾き 1 なら正しい丸み）%.2f、相関 %.2f → 半径の推定 %.1f mm（正解 %.1f）'%(p[0],np.corrcoef(tr[k],es[k])[0,1],(16.5 if b.endswith('前') else 15.9)/max(p[0],1e-3),16.5 if b.endswith('前') else 15.9));print('   正解',np.round(tr[ord_][::3]).astype(int).tolist());print('   推定',np.round(es[ord_][::3]).astype(int).tolist())
    def prof(cc): cr_=np.stack([np.median(cc[:,B['row']==q],1) for q in rows],1);es_=el(Fi[cr_.argmin(0)]);d_=w(es_-tr);k_=np.abs(d_)<60;return np.median(np.abs(d_)),np.polyfit(tr[k_],es_[k_],1)[0],np.corrcoef(tr[k_],es_[k_])[0,1]
    R0=16.5 if b.endswith('前') else 15.9;res=[]
    for t in range(4): # 対照：写った写真はそのまま、明るさだけを別の点のものに入れ替え
        I2=B['I'].copy()
        for v in range(I2.shape[0]): g=np.nonzero(B['W'][v]>0)[0];I2[v,g]=I2[v,rng.permutation(g)]
        res.append(prof(cost_metal(I2,B['W'],V,Fi,ME,MC,T0)))
    x=prof(c);y=np.mean(res,0);m0=el(np.stack([mv[B['row']==q].mean(0) for q in rows]));d_=w(m0-tr);z=np.polyfit(tr,tr+d_,1)[0]
    print('   角度の誤差：光り方あり %.0f° ／ 明るさを入れ替え %.0f° ／ 写った向きの平均 %.0f°'%(x[0],y[0],np.median(np.abs(d_))),'｜半径：%.1f ／ %.1f ／ %.1f mm（正解 %.1f）'%(R0/x[1],R0/y[1],R0/z,R0))
    pickle.dump((tr,es,er),open('shp/rail_%s.pkl'%b,'wb'))

s=open('run.py').read();exec(s[:s.index("if __name__")]);ts=open('tube.py').read();exec(ts[ts.index("@nb_.njit(fastmath=True)\ndef tscore"):ts.index("if __name__")])
def vcol(P): # 点の色（見えている写真の中央値）
    c=np.full((len(P),N,2),np.nan,np.float32)
    for i in UV:
        u,z=proj(P,i);v=np.round(u).astype(int);g=(v>=0).all(1)&(v[:,0]<W)&(v[:,1]<H);k=np.nonzero(g)[0];k=k[np.abs(ZS[i][v[k,1],v[k,0]]-z[k])<.002];c[k,i]=ab[i][v[k,1],v[k,0]][:,1:]
    with np.errstate(all='ignore'):
        import warnings;warnings.simplefilter('ignore');return np.nanmedian(c,1)
def polish(o,on,c,it=2500): # 選んだ物だけ、念入りに合わせ直す
    X=np.repeat(o['X'][on],4,0);Rr=np.repeat(o['R0'][on],4,0);oo=np.repeat(o['o0'][on],4,0);rg=np.random.default_rng(5);X[:,:3]+=rg.normal(0,.12,(len(X),3))*(np.arange(len(X))%4>0)[:,None];X,S,nv=fitall(X,c['mu'],c['B0'],c['sv'],Rr,oo,GR,ZV,Rv,tv,k4,it);b=S.reshape(-1,4).argmax(1)+np.arange(len(on))*4;return grade_(dict(X=X[b],R0=Rr[b],o0=oo[b],S=S[b],mu=c['mu'],B=c['B0']),c)
def relearn(o,on,c):
    if len(on)<10: return o
    nb=len(c['B0']);D_=np.array([np.r_[c['mu'][0]+x[6],(c['mu']+x[7:7+nb]@c['B0'])[1:]] for x in o['X'][on]]);m2=D_.mean(0);U,Sg,Vh=np.linalg.svd((D_-m2)[:,1:],full_matrices=False);B2=np.ascontiguousarray(np.c_[np.zeros(nb),Vh[:nb]]);y=(np.array([(c['mu']+x[7:7+nb]@c['B0']) for x in o['X']])-m2)@B2.T;o['X'][:,6]+=c['mu'][0]-m2[0];o['X'][:,7:7+nb]=y;c['mu']=m2;c['B0']=B2;c['B']=B2;c['sv']=np.maximum(Sg[:nb]/np.sqrt(len(on)),.05);o['mu']=m2;o['B']=B2;return o
SEL=dict(add=.1,dup=1.2,non=.5,wy=3.)
def sheets(ci,c,cname,st0=None,rounds=3,rel=False,keep=None):
    c['B0']=np.ascontiguousarray(c['B']).copy();c['B0'][:,0]=0;st=st0 if st0 is not None else starts(ci,c,8.);o=None;cs=np.maximum(c['cs'],4.)
    for rd in range(rounds+1):
        if rd<rounds:
            if len(st[0])==0: break
            X,Rr,oo,S=fitset(st,c,400);nw=grade_(dict(X=X,R0=Rr,o0=oo,S=S,mu=c['mu'],B=c['B0']),c)
        else: nw=polish(o,on,c)
        o=join(o,nw);k=dedupe(o['X'],o['R0'],o['o0'],o['Y'],.0012,.97)
        for q in('X','R0','o0','S','F','Y'): o[q]=o[q][k]
        o['P']=[o['P'][a] for a in k];A,mat=cover(o,c['mc'],cs);on=choose(o,o['Y'],A,mat,SEL['add'],SEL['dup'],SEL['non'],SEL['wy']);J=[judge(o['P'][a]) for a in on];al={j[0] for j in map(judge,o['P']) if j[1]};rep_('%s %d 回目（候補 %d、正しい %d 枚を含む）'%(cname,rd+1,len(o['X']),len(al)),J,cname);print('    %.0f s'%(time.time()-t0),flush=True)
        if len(on)<4 or rd==rounds: break
        if rel: o=relearn(o,on,c)
        if rd<rounds-1: a_=copies(o,on,c,rd);b_=leftover(o,on,A,mat,c,rd);st=tuple(np.concatenate([u,v]) for u,v in zip(a_,b_))
    o['on']=on;return o
def flowers(P,C,mc,cs): # 色のまとまりが、似た大きさのかたまりとしてくり返す
    g=(np.abs(C-mc)/cs<3).all(1);Q=P[g];kt=KT(Q);pr=kt.query_pairs(.0045,output_type='ndarray');gr=S_.coo_matrix((np.ones(len(pr)),(pr[:,0],pr[:,1])),(len(Q),len(Q)));_,l=S_.csgraph.connected_components(gr,False);n=np.bincount(l);out=[]
    for k in np.nonzero(n>40)[0]:
        q=Q[l==k];c=q.mean(0);r=np.percentile(np.linalg.norm(q-c,axis=1),90)
        if r>.006: out.append((c,r,q))
    if not out: return []
    rm=np.median([f[1] for f in out]);return [f for f in out if .5*rm<f[1]<2.*rm]
def radial(fs,c): # 花の中心から放射状に
    X=[];Rr=[];oo=[];L=np.exp(c['mu'][0])*1e-3
    for f,r,q in fs:
        w=np.linalg.svd(q-f,full_matrices=False)[2][2]
        for sg in(-1,1): # 向きは両方ためす
            d=w*sg;h=np.array([0,1.,0]) if abs(d[1])<.8 else np.array([1.,0,0]);e=np.cross(d,h);e/=np.linalg.norm(e);g=np.cross(d,e);base=f-d*.35*r
            for op in(.35,.7,1.05,1.35):
                for az in np.arange(20)*np.pi/10:
                    u=(np.cos(az)*e+np.sin(az)*g)*np.sin(op)+d*np.cos(op);n_=d*np.sin(op)-(np.cos(az)*e+np.sin(az)*g)*np.cos(op);Rm=np.stack([u,np.cross(n_,u),n_],1)
                    for ls in(-.2,.15): x=np.zeros(13);x[6]=ls;X.append(x);Rr.append(Rm);oo.append(base+u*L*np.exp(ls)*.55)
    return np.array(X),np.array(Rr),np.array(oo)
if __name__=='__main__':
    CLS=discover();E_=np.array([[fit(k,c) for c in CLS] for k in range(len(PR))]);R_={};SH=[k for k,c in enumerate(CLS) if c['wd']>.25];k1=max(SH,key=lambda k:CLS[k]['n']);sm=[CLS[k1]['mc']]
    R_['葉']=(sheets(k1,CLS[k1],'葉'),CLS[k1]);pickle.dump((CLS,E_,R_),open('/tmp/r2_%s.pkl'%TAG,'wb'))
    Pv=VS[np.unique(np.round(VS/.0012).astype(int),axis=0,return_index=True)[1]];Pv=Pv[Pv[:,1]>fl+.004];Cv=vcol(Pv);ot=[k for k in SH if np.linalg.norm(CLS[k]['mc']-sm[0])>14]
    if ot and '花びら' in cl:
        k2=max(ot,key=lambda k:CLS[k]['n']);c=dict(CLS[k2]);sm.append(c['mc']);fs=flowers(Pv,Cv,c['mc'],np.maximum(c['cs'],4.));print('花のかたまり',[(tuple((f[0]*1e3).round().astype(int)),round(f[1]*1e3)) for f in fs]);Fl=[TV['花のしん'][np.unique(TT['花のしん'][a*0+k])] for a,k in ()]
        lf=S_.csgraph.connected_components(S_.coo_matrix((np.ones(len(TT['花のしん'])*2),(np.r_[TT['花のしん'][:,0],TT['花のしん'][:,1]],np.r_[TT['花のしん'][:,1],TT['花のしん'][:,2]])),(len(TV['花のしん']),)*2),False);ct=np.array([TV['花のしん'][lf[1]==k].mean(0) for k in range(lf[0])]);dd=np.linalg.norm(ct[:,None]-np.array([f[0] for f in fs])[None],axis=2);print('花：正解 %d 輪のうち 12 mm 以内に見つけた %d 輪、余分 %d'%(len(ct),(dd.min(1)<.012).sum(),(dd.min(0)>.02).sum()),flush=True)
        st=radial(fs,c);s2=starts(k2,c,8.);R_['花びら']=(sheets(k2,c,'花びら',tuple(np.concatenate([a,b]) for a,b in zip(st,s2)),3,True),c)
    pickle.dump((CLS,E_,R_,sm,Pv,Cv),open('/tmp/r2_%s.pkl'%TAG,'wb'));print('終わり %.0f s'%(time.time()-t0))

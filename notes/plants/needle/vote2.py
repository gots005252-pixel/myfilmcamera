from vote import *
def seeds(z,L=.0125,vx=.0012,sep=.0022,m=900,G=None):
    G=hull(z,vx)[0] if G is None else G;S,W=votes(z,G,L);a=S.mean(1);b=(S*W).sum(1)/(W.sum(1)+3);return G,a,b
def pick(G,s,sep,m):
    o=np.argsort(-s);kt=KT(G);dead=np.zeros(len(G),bool);k=[]
    for i in o:
        if dead[i]: continue
        k.append(i);dead[kt.query_ball_point(G[i],sep)]=True
        if len(k)>=m: break
    return np.array(k)
if __name__=='__main__':
    z=pickle.load(open('pad_p2.pkl','rb'));V=z['LC'];TC=V.reshape(-1,52,7,3)[:,:,:3].mean((1,2));tv=np.load('vis_p2.npy').reshape(-1,52).mean(1);t0=time.time();G,a,b=seeds(z);print('升',len(G),'%.0f s'%(time.time()-t0));np.savez('sd_p2.npz',G=G,a=a,b=b);kT=KT(TC);r=np.random.default_rng(0)
    mg=lambda x:(x-x.mean())/x.std()
    for nm,s in(('平均',a),('手前',b),('和',mg(a)+mg(b))):
        for sep,m in((.002,700),(.003,700),(.004,500)):
            k=pick(G,s,sep,m);P=G[k];d=kT.query(P)[0];dr=kT.query(P+r.normal(size=P.shape)*.0035)[0];R_=KT(P).query(TC)[0];print(nm,sep,len(k),'正しさ 2/3 mm %d %d（ずらす %d %d）'%tuple(100*x for x in((d<.002).mean(),(d<.003).mean(),(dr<.002).mean(),(dr<.003).mean())),'再現 3 mm 全部 %d よく写る房 %d'%(100*(R_<.003).mean(),100*(R_[tv>8]<.003).mean()),'上位 100 個 %d'%(100*(d[:100]<.003).mean()),flush=True)

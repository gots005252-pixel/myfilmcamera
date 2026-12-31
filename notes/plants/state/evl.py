# 場所ごとの採点：正解の房のまわり 5 mm にある松葉の 向き・長さ・本数・開き・明るさ が合うか（房どうしの対応を使わない）。evl.py <tag> <npz>…
from evs import *
def main(tag,fs):
    z=pickle.load(open('pad_%s.pkl'%tag,'rb'));P,I,K=z['ND'];V=np.load('vt_%s.npy'%tag);S,_=truth(z);Pt=P[:,[0,2,4]];Cn=np.array([Pt[I==i][:,1].mean(0) for i in range(len(K))]);lt=S[I][:,5];r=np.random.default_rng(1);far=Cn[r.permutation(len(Cn))];g=V>np.median(V);R=.005
    def fld(P3,b,X):
        kt=KT(P3[:,1]);e=P3[:,2]-P3[:,0];L=np.linalg.norm(e,axis=1);u=e/L[:,None];o=[]
        for q in kt.query_ball_point(X,R): o.append([np.nan]*7 if len(q)<8 else [np.median(L[q]),len(q),np.linalg.norm(u[q].mean(0)),np.median(b[q]),*u[q].mean(0)])
        return np.array(o)
    t=fld(Pt,lt,Cn)
    for f in fs:
        T,P3,O,C=load(f);k=O.reshape(-1)>.25;Q=P3.reshape(-1,3,3)[k];b=np.log(C.reshape(-1,3)[k].mean(1));
        off=np.zeros(3);kd=KT(Pt[:,0]);
        e=fld(Q,b,Cn);w=fld(Q,b,far);m=g&np.isfinite(e[:,0])&np.isfinite(t[:,0]);mw=m&np.isfinite(w[:,0]);an=lambda a,b_:np.degrees(np.median(np.arccos(np.clip((a*b_).sum(1)/np.linalg.norm(a,axis=1)/np.linalg.norm(b_,axis=1),-1,1))))
        print(f,'場所',m.sum(),'｜順位相関（別の場所と比べた値） ',' '.join('%s %+.2f(%+.2f)'%(n,spearmanr(e[m,q],t[m,q])[0],spearmanr(w[mw,q],t[mw,q])[0]) for q,n in enumerate(('長さ','本数','まとまり','明るさ'))),'｜平均の向きのずれ %.0f 度（別の場所 %.0f）'%(an(e[m,4:],t[m,4:]),an(w[mw,4:],t[mw,4:])),flush=True)
if __name__=='__main__': main(sys.argv[1],sys.argv[2:])

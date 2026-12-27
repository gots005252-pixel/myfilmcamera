import numpy as np
exec(open('w/cls2.py').read().split("rng=np")[0].split("def nll")[1].join(["def nll",""])) if False else None
src=open('w/cls2.py').read();i=src.index('def nll');j=src.index("print('階級数")
S=np.load('w/clsR.npy');g,r,n,a,e,E,t=S.T;s=g*np.maximum(r,.35)
D=None;exec(src[i:j])
# 実際の岩の上の点の σ の割合に合わせて引き直す
p=np.loadtxt('tR/now/pts.txt');rock=(np.hypot(p[:,0],p[:,2])<.27)&(p[:,1]>-.09)&(p[:,5]<2);real=np.log(p[rock,6]*1e3*np.maximum(p[rock,7],.35)+1e-6)
b=np.quantile(real,np.linspace(0,1,13));h=np.histogram(real,b)[0];o=np.histogram(np.log(s),b)[0];w=h/np.maximum(o,1);k=np.clip(np.searchsorted(b,np.log(s))-1,0,11);w=w[k]*(o[k]>20);pick=rng.choice(len(s),6000,p=w/w.sum());A=pick[t[pick]%2==0];B=pick[t[pick]%2==1]
print('学習',len(A),'検査',len(B))
def full(se,ee,k): return fit(se,abs(ee)+.05,k)
for k in(1,2,3,4,5,6,8):
    bb,v=full(s[A],e[A],k);sg=v[np.searchsorted(bb,s[B])];v1,v2=full(s[B],e[B],k)
    print('%d段 当てはまり %.3f ｜ 局所の高さの誤差[mm] 8点 %.2f 25点 %.2f ｜ 境目 %s ばらつき %s'%(k,nll(abs(e[B])+.05,sg).mean(),trial(e[B],sg,8),trial(e[B],sg,25),np.round(bb,1),np.round(v,1)))
c=cont(s[A],abs(e[A])+.05);sg=np.hypot(c[0],c[1]*s[B]);print('連続 当てはまり %.3f ｜ 8点 %.2f 25点 %.2f'%(nll(abs(e[B])+.05,sg).mean(),trial(e[B],sg,8),trial(e[B],sg,25)))
W=np.array([1,.25,.04])[np.searchsorted([1,3],s[B])];print('今のアプリの3段（1・3mm、重み1/.25/.04） 8点 %.2f 25点 %.2f'%(trial(e[B],W**-.5,8),trial(e[B],W**-.5,25)))
for nm,bd,v in(('0.5・1・3mm の4段',[.5,1,3],[.45,.75,1.6,5]),('0.5・1mm の3段',[.5,1],[.45,.75,2.6])):
    sg=np.array(v)[np.searchsorted(bd,s[B])];print(nm,'8点 %.2f 25点 %.2f'%(trial(e[B],sg,8),trial(e[B],sg,25)))

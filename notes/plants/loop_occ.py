exec(open('core.py').read())
core_=lb==cl.index('花のしん')
use=np.zeros(len(P));
for i in tr_: # 暗い所：写っている写真での明るさ
    p=(P-t[i])@R[i];u=np.round(K[0]*p[:,0]/p[:,2]+K[2]).astype(int);v=np.round(K[1]*p[:,1]/p[:,2]+K[3]).astype(int);g=(u>=0)&(v>=0)&(u<W)&(v<H);g[g]&=np.abs(Z[i][v[g],u[g]]-p[g,2])<.0015;y=CL[i][...,0];use[g]+=y[v[g],u[g]]
L_=use/np.maximum(vis*56/64,1);a=(vis>=1)&(vis<=8)&~core_;b=(vis>=9)&(L_<np.quantile(L_[(vis>=9)&~core_],.25))&~core_;c=(vis>=9)&~core_&~b
print('花のしんを除いた面の割合：隠れがち %.1f%% 暗い %.0f%%'%(100*a.sum()/(~core_).sum(),100*b.sum()/(~core_).sum()))
for nm,f in(('今',None),('前回の方式 2 回','/tmp/c1_2.npz'),('層分け 1 枚ずつ','/tmp/l2_i0_0.npz'),('層分け＋重ね合わせ 2 回','/tmp/l4_i0_0.npz')):
    V,F=(V0,F0) if f is None else [np.load(f)[k] for k in 'VF'];h=KT(samp(V,F.astype(np.int64),250000)).query(P)[0];print(nm,'2 mm 以内：隠れがち %.0f%%・暗い %.0f%%・ふつう %.0f%%'%tuple(100*(h[m]<.002).mean() for m in(a,b,c)))

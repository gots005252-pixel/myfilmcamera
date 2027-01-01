import sys,numpy as np
def L(d):
    R=[l.split() for l in open(d+'/backtest/views.tsv')]; return {r[0]:np.array(r[1:],float) for r in R[1:]},R[0][1:]
a,k=L(sys.argv[1]); b,_=L(sys.argv[2]); c=[f for f in a if f in b]; D=np.array([b[f]-a[f] for f in c]); A=np.array([a[f] for f in c])
for i,n in enumerate(k):
    if n in('dE_raw','dE_gain','ncc'): print(n,'n',len(c),'mean %.3f -> %.3f'%(A[:,i].mean(),(A+D)[:,i].mean()),'better in',int(((D[:,i]>0)==(n=='ncc')).sum()),'se %.3f'%(D[:,i].std()/len(c)**.5))

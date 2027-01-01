# 段ごとの枚数の配分を総当たり（代理の点数：3 枚未満の面 %、下1割の点数）。4 記録
from cov import *
import itertools
W={}
for n in 'AMSR':
    j,m,P,Nn,fy=load(n); C=np.load('C_%s.npy'%n); lo,hi=m.vertices.min(0),m.vertices.max(0); V,_=dirs(j,(lo+hi)/2); W[n]=(C,V)
def sel(V,k): return pick_dirs(V,[sph(360*(i+.5*(r%2))/max(1,x)+7*r,[8,30,50,68][r]) for r,x in enumerate(k) for i in range(x)])
R_=[]
for k in [(19,7,4,0),(19,4,7,0),(17,5,8,0),(15,7,8,0),(15,6,7,2),(13,7,8,2),(12,10,8,0),(12,8,7,3),(12,6,10,2),(10,10,8,2),(10,8,10,2),(8,12,10,0),(19,7,0,4),(17,6,4,3)]:
    r=[]
    for n,(C,V) in W.items(): s=sel(V,k); r+=[100*((C[s]>.5).sum(0)<3).mean(),np.percentile(score(C,V,s),10)]
    R_.append((k,r)); print(k,' '.join('%s %4.1f%%/%.2f'%(n,r[2*i],r[2*i+1]) for i,n in enumerate(W)),'| 平均 %.1f%% %.2f 最悪 %.1f%%'%(np.mean(r[::2]),np.mean(r[1::2]),max(r[::2])))

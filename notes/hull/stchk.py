from smt import *
s=np.loadtxt('/home/claude/st.txt');v,n,d,sc,sec,ag,tx=s[:,:3],s[:,3:6],s[:,6],s[:,7],s[:,8],s[:,9],s[:,10]
P=v-d[:,None]*n;ok=np.isfinite(d);print(len(s),'模様の強さ 中央',np.median(tx))
def e(X): q,j=tt.query(X);return ((X-TX[j])*TN[j]).sum(1)*1e3
eh=e(f(v));ep=np.full(len(v),np.nan);ep[ok]=e(f(P[ok]))
print('外形そのもの |誤差| 中央 %.2f'%np.median(abs(eh)))
for k,m in(('good',(sc>.55)&(ag>=2)&(sc-sec>.05)&(tx>1)),('score>.7',(sc>.7)&(ag>=3)&(sc-sec>.05)),('score>.8 tex>2',(sc>.8)&(ag>=4)&(sc-sec>.1)&(tx>2))):
    m=m&ok;print('%-16s 点 %d 実測の誤差 中央 %.2f 9割 %.2f  同じ点の外形の誤差 中央 %.2f 9割 %.2f'%(k,m.sum(),*np.percentile(abs(ep[m]),[50,90]),*np.percentile(abs(eh[m]),[50,90])))

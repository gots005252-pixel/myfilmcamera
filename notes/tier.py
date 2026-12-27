import sys,numpy as np;sys.path.insert(0,'/home/claude')
from bias import run
def P(d): L=[l.split() for l in open(d+'/poses.txt')][:-1]; return np.array([l[10:13] for l in L],float),np.array([l[1:10] for l in L],float).reshape(-1,3,3)
def sim(a,b,s1=False):
    m,n=a.mean(0),b.mean(0);U,S,V=np.linalg.svd((a-m).T@(b-n));D=np.diag([1,1,np.sign(np.linalg.det(V.T@U.T))]);R=V.T@D@U.T;s=1 if s1 else (S*np.diag(D)).sum()/((a-m)**2).sum();return s*(a-m)@R.T+n
print('== 写真ごとの、箱の輪郭とのずれ（箱での補正の前）')
for v in ('now','all','strict','camnet','camarc'):
    try: r=run(np.loadtxt('tS/%s/box.txt'%v),'tS/'+v,quiet=True); m=np.array([x[3] for x in r]); print('%-7s 中央 %.2f 9割 %.2f 最大 %.1f mm 3mm超 %d/%d'%(v,np.median(m),np.quantile(m,.9),m.max(),(m>3).sum(),len(m)))
    except Exception as e: print(v,'失敗',e)
for t in('tS','tF'):
    a,b=P(t+'/half0')[0],P(t+'/half1')[0]; e=1e3*np.linalg.norm(sim(a,b)-b,axis=1)/2**.5; c=1e3*np.linalg.norm(sim(P(t+'/camarc')[0],P(t+'/now')[0])-P(t+'/now')[0],axis=1); print(t,'撮影位置の再現性（点を半分ずつ使った2回の差/√2） 中央 %.2f 9割 %.2f 最大 %.2f mm｜ARCore のずれ 中央 %.1f 9割 %.1f 最大 %.1f mm'%(*np.quantile(e,[.5,.9,1]),*np.quantile(c,[.5,.9,1])))
# 点の正しさ：箱の面まで
q=np.loadtxt('tS/now/box.txt');c=q.mean(0);U,S,V=np.linalg.svd(q-c);ax=V;lo=((q-c)@ax.T).min(0);hi=((q-c)@ax.T).max(0);print('箱',np.round((hi-lo)*1e3,1))
p=np.loadtxt('tS/now/pts.txt');x=(p[:,:3]-c)@ax.T;mid=(lo+hi)/2;h=(hi-lo)/2;y=x-mid;o=np.abs(y)-h;near=(o<.012).all(1)&(p[:,1]>.012);out=np.where((o>0).any(1),np.linalg.norm(np.maximum(o,0),axis=1),-(-o).min(1))*1e3
K=[float(v) for v in open('tS/now/poses.txt').read().split('\n')[-2].split()[1:]]
print('== 物の面の近くの点',near.sum())
def rep(n,m):
    m=m&near; e=np.abs(out[m]); print('%-34s %5d 点 面からのずれ 中央 %.2f 7割 %.2f mm 3mm超 %.0f%%'%(n,m.sum(),np.median(e),np.quantile(e,.7),100*(e>3).mean())) if m.sum()>15 else print(n,m.sum())
N,A,E=p[:,3],p[:,4],p[:,5]
for a,b in((2,2),(3,3),(4,5),(6,99)): rep('写った枚数 %d〜%d'%(a,b),(N>=a)&(N<=b))
for a,b in((0,5),(5,10),(10,20),(20,180)): rep('交会角 %d〜%d°'%(a,b),(A>=a)&(A<b))
for a,b in((0,.5),(.5,1),(1,2),(2,1e9)): rep('最大の残差 %.1f〜%.1f px'%(a,b),(E>=a)&(E<b))
g1=(N>=5)&(A>=15)&(E<1.5);g2=~g1&(N>=3)&(A>=5)&(E<2);rep('1級（5枚・15°・1.5px）',g1);rep('2級（3枚・5°・2px）',g2);rep('3級（残り）',~g1&~g2)
rep('3枚以上だが交会角5°未満か残差2px超',(N>=3)&((A<5)|(E>=2)))

import re
s=open('mix.py').read();s=s[:s.index('dl=dens')]+s[s.index('# b)'):s.index('# c)')]
exec(s)
z=np.load('mix.npz');L,A=z['L'],z['A'];tr=KT(X)
# 弱い点まで含む特徴点を、面の上の点に積む
cnt=np.zeros(len(X));ar=np.zeros(len(X));sf=cv2.SIFT_create(0,3,.01)
for q in range(n):
    p=np.array([a.pt for a in sf.detect(g[q],None)]);V=t0[q]-X;cs=(V*d).sum(1)/np.linalg.norm(V,axis=1);ar+=cs>.6;v=np.c_[(p-[639.5,359.5])/fx,np.ones(len(p))]@R0[q].T;v/=np.linalg.norm(v,axis=1)[:,None];o=t0[q]-C0;b=v@o;h=b*b-(o@o-r0*r0);k=h>0;l=-b[k]-np.sqrt(h[k]);P=(o+l[:,None]*v[k]);cs=-(P*v[k]).sum(1)/r0;j=tr.query(P+C0);m=(cs>.6)&(j[0]<.0015);np.add.at(cnt,j[1][m],1)
pa=4*np.pi*(r0*100)**2/26000
c=z['c'];o=z['o1']&z['o2'];h1,h2=z['h1']*1e3,z['h2']*1e3;az=np.degrees(np.arctan2(d[:,2],d[:,0]))%360;half=(az>=180)
pt=np.nonzero(c>=0)[0][::6];F=[]
for i in pt:
    j=np.array(tr.query_ball_point(X[i],.007));j=j[c[j]==c[i]];k=j[o[j]];sh=len(k)/len(j);cv_=co=0.
    if len(k)>12:
        B=(X[k]-X[i])/.007;B=np.c_[np.ones(len(k)),B];e=[np.clip(y[k]-B@np.linalg.lstsq(B,y[k],rcond=None)[0],-2.5,2.5) for y in(h1,h2)];cv_=np.sqrt(max(0,(e[0]*e[1]).mean()));co=np.corrcoef(*e)[0,1]
    F.append((cnt[j].sum()/(ar[j].sum()*pa),A[j].mean(),L[j].mean(),sh,cv_,co))
F=np.array(F);cc=c[pt];rough=(cc//2)>0;te=half[pt];tr_=~te
def best(f): # 片側で正答率（滑・粗を同じ重み）が最大のしきい値
    S=lambda p,m:(p[m&rough].mean()+(~p[m&~rough]).mean())/2
    gr=f();r=max(gr,key=lambda q:S(q[1],tr_));return r[0],S(r[1],te),r[1]
D,Ab,Lb,sh,cv_,co=F.T
A1=best(lambda:[(x,D>x) for x in np.arange(.5,20,.5)])
A2=best(lambda:[((x,y,w),np.where(Ab<y,D>x,D>w)) for x in np.arange(.5,8,.5) for y in(1.2,1.6,2.,2.4) for w in np.arange(6,20,1.)])
H=best(lambda:[((x,w),np.where(sh>=.4,cv_>x,False)) for x in np.arange(.02,.3,.01) for w in(0,)])
A3=best(lambda:[((x,y),np.where(sh>=.4,cv_>x,D>y)) for x in np.arange(.02,.3,.01) for y in np.arange(.5,8,.5)])
for k,(p,s_,pr) in dict(密度だけ=A1,密度と色=A2,高さだけ=H,高さ_測れない所は密度=A3).items():
    print(k,p,'正答 %.0f%%'%(100*s_),' '.join('%s:%.0f'%(NAMES[q],100*(pr[te&(cc==q)]==(q//2>0)).mean()) for q in(0,2,4,6,1,3,5,7)))
print('各条件の中央  密度 色 明るさ 測れた 共通の起伏');[print(NAMES[q],np.round(np.median(F[cc==q],0)[:5],2)) for q in(0,2,4,6,1,3,5,7)]
print('提案の設定（全区画）')
for x in(.10,.12,.14):
    for y in(3.,8.): pr=np.where(sh>=.4,cv_>x,D>y);print(x,y,' '.join('%s:%.0f'%(NAMES[q],100*(pr[cc==q]).mean()) for q in(0,2,4,6,1,3,5,7)),'＝粗面とした割合')

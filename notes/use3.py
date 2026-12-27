import numpy as np
q=np.loadtxt('tS2/now/box.txt');c=q.mean(0);U,s,ax=np.linalg.svd(q-c)
# 縦軸を特定し、横の向き（ヨー）
v=np.argmax(abs(ax[:,1]));hz=[i for i in range(3) if i!=v];A=ax[hz[0]];yaw0=np.degrees(np.arctan2(A[2],A[0]))%90
p=np.loadtxt('tS2/now/pts.txt');sg=p[:,6]*1e3*np.maximum(p[:,7],.35);ok=(p[:,5]<2)&(p[:,1]>.008)&(np.linalg.norm(p[:,:3]-c,axis=1)<.22);p,sg=p[ok],sg[ok];print('点',len(p),'yaw',yaw0)
F=[(ax[i],((q-c)@ax[i]).min(),((q-c)@ax[i]).max()) for i in range(3)]
W={'1段':np.ones(len(sg)),'2段':np.array([1,.06])[np.searchsorted([1],sg)],'3段':np.array([1,.25,.04])[np.searchsorted([1,3],sg)],'4段':np.array([1,.25,.06,.02])[np.searchsorted([1,3,6],sg)],'連続':1/(1+(sg/.8)**2),'1級だけ':(sg<=1)*1.,'1・2級だけ':(sg<=3)*1.}
B=.002
def hist(x,w):
    a=np.floor(x.min()/B)-2;t=x/B-a-.5;i=t.astype(int);f=t-i;n=i.max()+3;return a,np.bincount(i,w*(1-f),n)+np.bincount(i+1,w*f,n)
rng=np.random.default_rng(0)
for frac in(1,.3,.1):
  for nm,w in W.items():
    ye=[];pe=[];hit=[]
    for _ in range(1 if frac==1 else 40):
        k=(rng.random(len(p))<=frac)&(w>0);x=p[k,:3];ww=w[k]
        P=[sum((hist(x[:,0]*np.cos(t)+x[:,2]*np.sin(t),ww)[1]**2).sum() for t in(np.radians(d),np.radians(d+90))) for d in np.arange(0,90,1.)]
        y=np.argmax(P);ye.append(abs((y-yaw0+45)%90-45))
        for a,lo,hi in F:
            z=(x-c)@a;a0,h=hist(z,ww);h=np.convolve(h,[1,1,1],'same');pos=(np.arange(len(h))+a0+.5)*B;mx=h.max()
            for f in(lo,hi):
                if a is ax[v] and p is not None and abs(f)>0 and ((f==lo)==(ax[v][1]>0)): continue
                n=abs(pos-f)<.008;j=np.argmax(np.where(n,h,-1));hit.append(h[j]>=.2*mx);pe.append(abs(pos[j]-f)*1e3)
    print('%.0f%% %-8s 向きの誤り 中央 %.1f° 5°超 %.0f%%  面の山 位置の誤差 %.2f mm 見つかる %.0f%%'%(frac*100,nm,np.median(ye),100*np.mean(np.array(ye)>5),np.median(pe),100*np.mean(hit)))

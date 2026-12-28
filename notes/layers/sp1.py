# 網の層 M,F とユニットの層 U： I_v(x) = M(x) F_v + (1-M(x)) U(y_v(x))。y_v は写真 v の視線がユニットの面に当たる所
from com import *
from scipy.interpolate import griddata
o=Rec('スピーカー');vv=np.load('w/veil.npz');C,n,ex,ey=[vv[k].astype(float) for k in('C','n','ex','ey')];pos,idx=o.G[0],o.G[1];q=(pos-C)@np.stack([ex,ey,n],1);fr=np.zeros(len(pos),bool);fr[idx[vv['hole']].ravel()]=True
S=1040;half=.052;px=2*half/S;g=(np.arange(S)+.5)*px-half;X,Y=np.meshgrid(g,-g);rad=np.hypot(X,Y)
f=fr&(np.hypot(q[:,0],q[:,1])<.046);A=np.c_[np.ones(f.sum()),q[f,0],q[f,1],(q[f,:2]**2).sum(1),(q[f,:2]**2).sum(1)**2];cf=np.linalg.lstsq(A,q[f,2],rcond=None)[0];Hf=cf[0]+cf[1]*X+cf[2]*Y+cf[3]*rad**2+cf[4]*rad**4
b=~fr&(q[:,2]>-.035)&(np.hypot(q[:,0],q[:,1])<.056);gs=8;Hb=cv2.resize(griddata(q[b,:2],q[b,2],(X[::gs,::gs],Y[::gs,::gs]),'linear',fill_value=-.008).astype(np.float32),(S,S));Hb=cv2.GaussianBlur(Hb,(0,0),12);Hb=np.minimum(Hb,Hf-.001)
print('網の高さ mm',np.round(Hf[S//2,S//2]*1e3,1),'奥 mm 中央',np.round(Hb[S//2,S//2]*1e3,1))
cand=sorted([(np.linalg.norm(o.t[i]-C),i) for i in range(len(o.P)) if (o.t[i]-C)@n/np.linalg.norm(o.t[i]-C)>.6 and np.linalg.norm(o.t[i]-C)<.8]);print('候補',len(cand),[round(d,2) for d,_ in cand])
W3=lambda H:C+X[...,None]*ex+Y[...,None]*ey+H[...,None]*n
Pf,Pb=W3(Hf),W3(Hb);im_={}
def samp(P,i,d=(0,0)):
    if i not in im_: im_[i]=((cv2.imread(o.D+o.P[i][0]).astype(np.float32).clip(0,255)/255)**2.2)
    im=im_[i];k=im.shape[1]/W;u,v,_=o.proj(P,i);return cv2.remap(im,((u+.5)*k-.5+d[0]).astype(np.float32),((v+.5)*k-.5+d[1]).astype(np.float32),cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE).clip(1e-5,1)
use=[i for _,i in cand][:26];sharp={}
for i in use: a=samp(Pf,i).mean(2)**.45;m=rad<.044;h=a-cv2.GaussianBlur(a,(0,0),.0012/px);sharp[i]=h[m].std()/a[m].mean()
use=[i for i in use if sharp[i]>.5*np.median(list(sharp.values()))];print('網がはっきり写った写真',len(use))
hp=lambda a:(lambda l:cv2.GaussianBlur(l,(0,0),.00015/px)-cv2.GaussianBlur(l,(0,0),.0013/px))(np.log(a.mean(2)+.003))
# 位置の微調整：網の細かい模様が全写真の平均と合うよう、写真ごとに画素で平行移動（網の間隔の半分未満）
win=(rad<.043).astype(np.float32);win=cv2.GaussianBlur(win,(0,0),20);sh={i:np.zeros(2) for i in use};ref=max(use,key=lambda i:sharp[i])
def norm(h): h=h*win;return h/np.sqrt((h*h).sum())
avg=norm(hp(samp(Pf,ref)))
for it in range(4):
    acc=0
    for i in use:
        if it==0 and i==ref: acc=acc+avg;continue
        best=(-1,)
        rg=np.arange(-2.4,2.41,.6) if it==0 else np.array([-.4,-.2,0,.2,.4])/(1 if it<3 else 2)
        for dx in rg:
            for dy in rg:
                d=sh[i]+[dx,dy]
                if np.abs(d).max()>2.6: continue
                h=norm(hp(samp(Pf[::2,::2],i,d)) if 0 else hp(samp(Pf,i,d)));c=(h*avg).sum()
                if c>best[0]: best=(c,d,h)
        sh[i]=best[1];acc=acc+best[2]*max(0,best[0])
    avg=norm(acc);print('くり返し',it,'一致',np.round(np.median([(norm(hp(samp(Pf,i,sh[i])))*avg).sum() for i in use]),2),flush=True)
c={i:float((norm(hp(samp(Pf,i,sh[i])))*avg).sum()) for i in use};print({i:round(v,2) for i,v in c.items()},'ずれ 画素 中央',np.median([np.abs(sh[i]).max() for i in use]))
pickle.dump(dict(use=use,sh=sh,c=c,Hf=Hf,Hb=Hb,avg=avg,S=S,half=half),open('w/sp1.pkl','wb'));v=lambda a:np.clip((a-np.percentile(a,1))/(np.percentile(a,99.5)-np.percentile(a,1))*255,0,255).astype(np.uint8)
ok=[i for i in use if c[i]>.35];mf=np.mean([samp(Pf,i,sh[i])/samp(Pf,i).mean() for i in ok],0).mean(2)**.45;mb=np.mean([samp(Pb,i,sh[i])/samp(Pb,i).mean() for i in ok],0).mean(2)**.45;cv2.imwrite('w/sp1.jpg',np.hstack([v(mf),v(mb),v(avg)])[::1,::1])

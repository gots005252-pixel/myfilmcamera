# 深度の段階：部分ごとに正しい奥行きか、すき間（背景）を物と誤らないか。窓 5x5 / 3x3、正しい位置で
import sys,numpy as np,cv2
D=sys.argv[1];lo_n=3;T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');Z=np.load(D+'/z.npy');W,H=1280,720;f=float(open(D+'/scan.json').read().split('"fx": ')[1].split(',')[0]);N=len(tp['t']);R,t=tp['R'],tp['t']
from scipy.spatial import cKDTree
cl=[k[:-2] for k in T.files if k.endswith('|V')];rng=np.random.default_rng(0);S=[];Lb=[]
for i,c in enumerate(cl):
    a=T[c+'|V'][T[c+'|T']];w=np.linalg.norm(np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]),axis=1);k=rng.choice(len(a),60000,p=w/w.sum());r=np.sqrt(rng.random(60000));q=rng.random(60000);S.append(a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None]);Lb.append(np.full(60000,i))
tr=cKDTree(np.concatenate(S));Lb=np.concatenate(Lb);C=np.array([0,float(open(D+'/scan.json').read().split('"center": [0.0, ')[1].split(',')[0]),0]);res={}
xx,yy=np.meshgrid(np.arange(W),np.arange(H))
for i in range(4,N,max(1,N//7)):
    v=lambda k:(t[k]-C)/np.linalg.norm(t[k]-C);an=np.array([np.degrees(np.arccos(np.clip(v(i)@v(k),-1,1))) for k in range(N)]);nb=[k for k in np.argsort(np.abs(an-10)) if 3<an[k]<25][:4]
    m=Z[i]>0;y,x=np.nonzero(m);x0,x1,y0,y1=max(x.min()-10,2),min(x.max()+10,W-3),max(y.min()-10,2),min(y.max()+10,H-3);gx,gy=xx[y0:y1,x0:x1],yy[y0:y1,x0:x1];z=Z[i][y0:y1,x0:x1];ry=np.stack([(gx-639.5)/f,(gy-359.5)/f,np.ones(gx.shape)],-1)@R[i].T
    lab=np.full(z.shape,-1);k=z>0;lab[k]=Lb[tr.query(t[i]+ry[k]*z[k][:,None])[1]];gap=(cv2.morphologyEx(k.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(41,41)))>0)&~k
    P=lambda k:cv2.imread(D+'/photos/%04d.jpg'%k).astype(np.float32)
    I=P(i)[y0:y1,x0:x1];J=[P(k) for k in nb];z0,z1=z[k].min()*.96,z[k].max()*1.04;n=128
    far=4.;D_=np.concatenate([1/np.linspace(1/z0,1/z1,n),1/np.linspace(1/z1,1/far,40)[1:]])
    for r in(5,3):
        b=lambda a:cv2.boxFilter(a,-1,(r,r));mi=b(I);va=(b(I*I)-mi*mi).sum(2).clip(0);best=np.full(z.shape,-2.);bz=np.zeros(z.shape)
        for d in D_:
            X=t[i]+ry*d;s=[]
            for q,a in zip(nb,J): c=(X-t[q])@R[q];u=(f*c[...,0]/c[...,2]+639.5).astype(np.float32);w=(f*c[...,1]/c[...,2]+359.5).astype(np.float32);Q=cv2.remap(a,u,w,1);mq=b(Q);s.append((b(I*Q)-mi*mq).sum(2)/np.sqrt((va+30)*((b(Q*Q)-mq*mq).sum(2).clip(0)+30)))
            e=np.sort(np.stack(s),0)[-2:].mean(0);g=e>best;best[g]=e[g];bz[g]=d
        ok=best>.5
        for j,c in enumerate(cl):
            q=lab==j
            if q.sum()<300: continue
            e=np.abs(bz-z)[q]*1000;res.setdefault((r,c),[]).append((np.mean(ok[q]&(e<3)),np.mean(ok[q]&(e>=3))))
        res.setdefault((r,'すき間'),[]).append((np.mean((ok&(bz>z1))[gap]),np.mean((ok&(bz<=z1))[gap])))
for k,v in res.items(): print('窓%d %-5s 正しい %.0f%% 誤り %.0f%%'%(*k,*[100*x for x in np.median(v,0)]))

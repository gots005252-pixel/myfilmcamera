# 面の各点を、斜め過ぎず(cos>=.5)・隠れずに写す写真の枚数と角度の広がり
import json,sys,os,numpy as np,trimesh
rng=np.random.default_rng(0)
for s in sys.argv[1:]:
    j=json.load(open(s+'/scan.json'));m=trimesh.load(s+'/model.glb',force='mesh');c=np.array(j['box']['center'])
    K=j['colorIntrinsics'];S=4;W,H=K['width']//S,K['height']//S
    f=K['fx']/S;cx=K['cx']/S;cy=K['cy']/S
    X,fi=trimesh.sample.sample_surface(m,1500000,seed=0);N=m.face_normals[fi]
    q=rng.choice(len(X),20000,False);Q=X[q];n=N[q]
    cnt=np.zeros(len(Q),int);dirs=[[] for _ in range(2)];A=[]
    V=[]
    for p in j['photos']:
        R=np.array(p['R']).reshape(3,3);t=np.array(p['t'])
        best=None
        Y=(X-t)@R; z=Y[:,2];ok=z>.05
        u=(f*Y[:,0]/np.where(ok,z,1)+cx);v=(f*Y[:,1]/np.where(ok,z,1)+cy)
        ok&=(u>=0)&(u<W)&(v>=0)&(v<H)
        D=np.full(W*H,9.);np.minimum.at(D,(v[ok].astype(int)*W+u[ok].astype(int)),z[ok])
        iq=ok[q];vis=np.zeros(len(Q),bool);k=np.where(iq)[0]
        vis[k]=z[q][k]<D[v[q][k].astype(int)*W+u[q][k].astype(int)]+.008
        d=t-Q;d/=np.linalg.norm(d,axis=1)[:,None]
        vis&=(d*n).sum(1)>=.5
        V.append(vis);A.append(d)
    V=np.array(V);A=np.array(A);cnt=V.sum(0)
    # 角度の広がり: 見える向きの平均からの最大角×2 の近似
    w=V[:,:,None]*A;mean=w.sum(0);mean/=np.maximum(np.linalg.norm(mean,axis=1),1e-9)[:,None]
    cosm=np.where(V,np.einsum('pqk,qk->pq',A,mean),1);spread=2*np.degrees(np.arccos(np.clip(cosm.min(0),-1,1)))
    print(os.path.basename(s),'box y0',round(c[1]-j['box']['size']/2,3),'ext',np.round(m.extents,2),'photos',len(V))
    for name,g in [('上',n[:,1]>.5),('横',abs(n[:,1])<=.5),('下',n[:,1]<-.5)]:
        x=cnt[g];a=spread[g]
        print('  %s 面積%4.0f%% 枚数 10/50%%点 %s  0枚%3.0f%% <3枚%3.0f%% <8枚%3.0f%%  角度<15°%3.0f%%'%(name,100*g.mean(),np.percentile(x,[10,50]),100*(x==0).mean(),100*(x<3).mean(),100*(x<8).mean(),100*(a<15).mean()))
    np.savez('/home/claude/work/vis_'+os.path.basename(s)+'.npz',Q=Q,n=n,cnt=cnt,spread=spread)

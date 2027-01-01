# 測光の範囲（箱の中央の半分・箱全体）のうち物が占める割合と、物の外接直方体を使ったとき
import sys; from cov import *
for n in sys.argv[1]:
    j,m,P,Nn,fy=load(n); V=m.vertices; f=m.faces[(V[m.faces][:,:,1]>fy+.004).any(1)]; ob=trimesh.Trimesh(V,f,process=False); rr=trimesh.ray.ray_pyembree.RayMeshIntersector(ob) if hasattr(trimesh.ray,'ray_pyembree') else ob.ray
    K=j['colorIntrinsics']; c=np.array(j['box']['center']); h=j['box']['size']/2; lo,hi=ob.vertices.min(0),ob.vertices.max(0); out=[]
    for p in j['photos'][::3]:
        t=np.array(p['t']); R_=np.array(p['R']).reshape(3,3); r=[]
        for a,b,s in((c-h,c+h,.5),(c-h,c+h,1),(lo,hi,.5),(lo,hi,1)):
            X=np.array([[x,y,z] for x in(a[0],b[0]) for y in(a[1],b[1]) for z in(a[2],b[2])]); q=(X-t)@R_; u=K['fx']*q[:,0]/q[:,2]+K['cx']; v=K['fy']*q[:,1]/q[:,2]+K['cy']; mu,mv=(u.min()+u.max())/2,(v.min()+v.max())/2; du,dv=np.ptp(u)/2*s,np.ptp(v)/2*s
            uu,vv=np.meshgrid(np.linspace(max(0,mu-du),min(K['width'],mu+du),25),np.linspace(max(0,mv-dv),min(K['height'],mv+dv),25)); d=np.stack([(uu.ravel()-K['cx'])/K['fx'],(vv.ravel()-K['cy'])/K['fy'],np.ones(625)],1)@R_.T; r.append(rr.intersects_any(np.tile(t,(625,1)),d).mean()*100)
        out.append(r)
    o=np.array(out); print(n,'物の割合 %% 中央（最小1割） 箱の中央半分 %.0f (%.0f) 箱全体 %.0f (%.0f) | 物の直方体の中央半分 %.0f (%.0f) 全体 %.0f (%.0f)'%tuple(x for i in range(4) for x in(np.median(o[:,i]),np.percentile(o[:,i],10))))

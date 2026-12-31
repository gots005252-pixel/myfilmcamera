# 図：写真・今の形の陰影・要素の色・要素の陰影
import sys;from fit import *
D,O,f,out=sys.argv[1:5];NP=int(sys.argv[5]);d=load(D,O,NP);s=Model(d,.004);z=np.load(f);s.p={k:torch.tensor(z[k]) for k in('x','q','s','o','c','v')};X=torch.tensor(z['X']);s.p['x']=X;s.obj=torch.tensor(z['obj']);s.pos=lambda:X
for k in('pose','gain','off'): setattr(s,k,torch.tensor(z[k]))
def shade(n): c=np.abs(n@np.array([.4,-.5,-.77]));return 60+190*c
row=[]
for i in [int(x) for x in sys.argv[6].split(',')]:
    i=d.te[i];x0,x1,y0,y1=d.box[i]
    with torch.no_grad(): c,im,T,_=s.image(i);io,To,_=s.render(i,obj=True)
    im=(c.numpy()*255).clip(0,255);n=io[...,4:7].numpy();a=1-To.numpy();n=n/np.maximum(np.linalg.norm(n,axis=-1),1e-6)[...,None];e=np.repeat((shade(n)*a+20*(1-a))[...,None],3,-1)
    zz,id_=rast((d.V-d.t[i])@d.R[i],d.F,*d.K[:4],W,H);nn=np.cross(d.V[d.F[:,1]]-d.V[d.F[:,0]],d.V[d.F[:,2]]-d.V[d.F[:,0]])@d.R[i];nn/=np.linalg.norm(nn,axis=1)[:,None]+1e-12;b=np.where(id_>=0,shade(nn)[np.maximum(id_,0)],20)[y0:y1,x0:x1];b=np.repeat(b[...,None],3,-1)
    m=np.isfinite(d.Z[i])[y0:y1,x0:x1];yy,xx=np.nonzero(m);c_=np.s_[max(yy.min()-10,0):yy.max()+10,max(xx.min()-10,0):xx.max()+10];mm=np.load(f.replace('.npz','_m.npz'));z2,i2=rast((mm['V']-d.t[i])@d.R[i],mm['F'],*d.K[:4],W,H);nn=np.cross(mm['V'][mm['F'][:,1]]-mm['V'][mm['F'][:,0]],mm['V'][mm['F'][:,2]]-mm['V'][mm['F'][:,0]])@d.R[i];nn/=np.linalg.norm(nn,axis=1)[:,None]+1e-12;m2=np.repeat(np.where(i2>=0,shade(nn)[np.maximum(i2,0)],20)[y0:y1,x0:x1][...,None],3,-1);row.append(np.hstack([cv2.resize(np.asarray(q)[c_].astype(np.uint8),(480,480),interpolation=cv2.INTER_AREA) for q in(d.I[i][y0:y1,x0:x1],b,im,e,m2)]))
cv2.imwrite(out,np.vstack(row),[1,90])

# 模型を正解の座標に重ねて、正解・前・後を同じ向きから描く
import sys;A_=sys.argv[1:];sys.argv=['x',A_[0],A_[1],A_[1],'1'];from sp import *
import trimesh
def algn(o):
    L=[l.split() for l in open(o+'/poses.txt')][:-1];ix=[int(p[0][-8:-4]) for p in L];A=np.array([p[10:13] for p in L],float);B=tp['t'][ix];ma,mb=A.mean(0),B.mean(0);U,S,Vt=np.linalg.svd((B-mb).T@(A-ma));E=np.diag([1,1,np.sign(np.linalg.det(U@Vt))]);Q=U@E@Vt;s=(S*np.diag(E)).sum()/((A-ma)**2).sum();return lambda X:s*(X-ma)@Q.T+mb
c=cl[0];M=[('正解',T[c+'|V'],T[c+'|T'])]
for o,n in zip(A_[1:3],('v0.130.0','v0.131.0')): g=load_glb(o+'/model.glb');M.append((n,algn(o)(g[0].astype(float)),g[1]))
def draw(V,F,az,el=.35,S_=520):
    a=az;fw=np.array([-np.cos(el)*np.cos(a),-np.sin(el),-np.cos(el)*np.sin(a)]);r=np.cross(fw,[0,1,0]);r/=np.linalg.norm(r);u=np.cross(r,fw);C=np.array([-.01,.06,-.005]);P=(V-C)@np.stack([r,u,fw],1);k=S_/.24;xy=np.stack([S_/2+P[:,0]*k,S_/2-P[:,1]*k],1);t=xy[F];z=P[F][:,:,2].mean(1);n=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]);n/=np.linalg.norm(n,axis=1)[:,None]+1e-12;s=np.abs(n@(-fw))*.55+.4*np.clip(np.abs(n@np.array([.4,.8,.4])),0,1)
    im=np.full((S_,S_,3),255,np.uint8)
    for i in np.argsort(-z): v=int(60+180*min(1,s[i]));cv2.fillConvexPoly(im,np.round(t[i]*16).astype(np.int32),(v,int(v*.93),int(v*.82)),shift=4)
    return im
from PIL import Image,ImageDraw,ImageFont
import glob;ft=(glob.glob('/usr/share/fonts/**/*CJK*',recursive=True)+glob.glob('/usr/share/fonts/**/*pgothic*',recursive=True)+glob.glob('/usr/share/fonts/**/ipa*',recursive=True)+[None])[0];print(ft)
im=Image.fromarray(np.vstack([np.hstack([draw(V,F,az)[:,:,::-1] for _,V,F in M]) for az in(1.2,3.6)]));d=ImageDraw.Draw(im);fo=ImageFont.truetype(ft,30) if ft else ImageFont.load_default(30)
for i,(n,_,_) in enumerate(M): d.text((520*i+16,10),n,fill=(0,0,0),font=fo)
im.save('/home/claude/smooth_compare.png')

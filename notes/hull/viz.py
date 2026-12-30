from smt import *
from PIL import Image,ImageDraw
import importlib
def shade(P,F,az,el=.35,val=None,S=520): # P：正解の座標
    a=az;fw=np.array([-np.cos(el)*np.cos(a),-np.sin(el),-np.cos(el)*np.sin(a)]);r=np.cross(fw,[0,1,0]);r/=np.linalg.norm(r);u=np.cross(r,fw);C=np.array([-.01,.06,-.005]);Q=(P-C)@np.stack([r,u,fw],1);k=S/.24;xy=np.stack([S/2+Q[:,0]*k,S/2-Q[:,1]*k],1);t=xy[F];z=Q[F][:,:,2].mean(1);n=np.cross(P[F[:,1]]-P[F[:,0]],P[F[:,2]]-P[F[:,0]]);n/=np.linalg.norm(n,axis=1)[:,None]+1e-12;s=np.abs(n@(-fw))*.55+.4*np.clip(np.abs(n@np.array([.4,.8,.4])),0,1);im=np.full((S,S,3),255,np.uint8)
    for i in np.argsort(-z):
        v=int(60+180*min(1,s[i]))
        if val is None: c=(int(v*.82),int(v*.93),v)[::-1]
        else: e=np.clip(val[i]/4,-1,1);c=(int(v*(1-max(-e,0))),int(v*(1-abs(e))),int(v*(1-max(e,0))))
        cv2.fillConvexPoly(im,np.round(t[i]*16).astype(np.int32),c,shift=4)
    return im
def serr(P,F): c=P[F].mean(1);d,j=tt.query(c);return ((c-TX[j])*TN[j]).sum(1)*1e3
def sheet(L,fn,azs=(1.2,3.6)):
    im=Image.fromarray(np.vstack([np.hstack([shade(P,F,a,val=e) for _,P,F,e in L]) for a in azs]))
    d=ImageDraw.Draw(im);[d.text((520*i+10,8),n,fill=(0,0,0)) for i,(n,_,_,_) in enumerate(L)];im.save(fn)
if __name__=='__main__':
    c=cl[0];X=f(fair(V,1e-3));p3=load_glb('/home/claude/dbg/5smooth.glb');P3=f(p3[0].astype(float))
    print('正解の外向き',np.sign(((TX-TX.mean(0))*TN).sum()))
    sheet([('truth',T[c+'|V'],T[c+'|T'],None),('now',P3,p3[1],None),('hull+thin',X,F,None),('err now',P3,p3[1],serr(P3,p3[1])),('err thin',X,F,serr(X,F))],'/tmp/v.png')

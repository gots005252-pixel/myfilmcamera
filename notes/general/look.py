# 陰影図：look.py <記録> <出力> <out.jpg> <下から見上げ等の視点で> 面npz...   （写真視点3つ＋真下）
import sys;from fit import *
D,O,out=sys.argv[1:4];d=load(D,O,72);M=[(d.V,d.F)]+[(lambda m:(m['V'],m['F']))(np.load(f)) for f in sys.argv[4:]]
def lk(c,eye): z=c-eye;z/=np.linalg.norm(z);u=np.array([0,1.,0]) if abs(z[1])<.95 else np.array([1.,0,0]);x=np.cross(z,u);x/=np.linalg.norm(x);return np.stack([x,np.cross(z,x),z],1)
c=(d.V.min(0)+d.V.max(0))/2;r=np.linalg.norm(d.V.max(0)-d.V.min(0));rows=[]
for az,el in((0,8),(120,8),(240,8),(0,-50),(0,55)):
    a,e=np.radians([az,el]);eye=c+r*1.6*np.array([np.cos(a)*np.cos(e),np.sin(e),np.sin(a)*np.cos(e)]);R=lk(c,eye);row=[]
    for V,F in M:
        z,i=rast((V-eye)@R,F,620,620,250,250,500,500);n=np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]])@R;n/=np.linalg.norm(n,axis=1)[:,None]+1e-15;s=60+190*np.abs(n@np.array([.4,-.5,-.77]));row.append(np.where(i>=0,s[np.maximum(i,0)],20).astype(np.uint8))
    rows.append(np.hstack(row))
cv2.imwrite(out,np.vstack(rows),[1,88])

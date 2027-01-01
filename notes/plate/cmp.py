# cmp.py out.png yaw,pitch[,dist,bright] glb... ：同じ向きで並べる
import sys,numpy as np,cv2; sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d'); from backtest import load_glb,render
V=[[float(x) for x in v.split(',')] for v in sys.argv[2].split(';')]; M=[load_glb(f) for f in sys.argv[3:]]; R=[]
c=(M[0][0].min(0)+M[0][0].max(0))/2
for az,el,ds,br in V:
    o=[]
    for pos,idx,uv,col,tex in M:
        a=np.radians(az);e=np.radians(el);cam=c+ds*np.array([np.sin(a)*np.cos(e),np.sin(e),np.cos(a)*np.cos(e)]);z=(c-cam)/np.linalg.norm(c-cam);x=np.cross(z,[0,1,0]);x/=np.linalg.norm(x);Rm=np.stack([x,np.cross(z,x),z],1)
        im,cov,_=render(pos,idx,uv,col,tex,Rm,cam,[1300,1300,350,350,0,0],700,700); im=(np.clip(im/255*br,0,1)**.7*255).astype(np.uint8); im[~cov]=255; o.append(im)
    R.append(np.hstack(o))
cv2.imwrite(sys.argv[1],np.vstack(R))

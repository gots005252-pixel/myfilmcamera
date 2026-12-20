import sys,struct,numpy as np,cv2,glob,os
d=sys.argv[1]
for f in sorted(glob.glob(d+'/*.bin')):
    b=open(f,'rb').read(); w,h,m=struct.unpack('>3i',b[:12])
    a=np.frombuffer(b[12:],'>f4').astype(np.float32)
    hm=a[:w*h].reshape(h,w); rs=[(a[w*h*(1+2*i):w*h*(2+2*i)].reshape(h,w),a[w*h*(2+2*i):w*h*(3+2*i)].reshape(h,w)) for i in range(m)]
    def col(x,lo=-20,hi=10):
        v=np.clip((x-lo)/(hi-lo),0,1); im=cv2.applyColorMap((v*255).astype(np.uint8),cv2.COLORMAP_JET); im[np.isnan(x)]=40; return im
    tiles=[col(hm)]+[col(r) for r,c in rs]+[cv2.applyColorMap((np.clip(c,0,1)*255).astype(np.uint8),cv2.COLORMAP_BONE) for r,c in rs]
    im=np.hstack([cv2.copyMakeBorder(t,2,2,2,2,cv2.BORDER_CONSTANT,value=(255,255,255)) for t in tiles])
    im=cv2.flip(im,0)  # v 上向き
    cv2.imwrite(f.replace('.bin','.png'),cv2.resize(im,None,fx=2,fy=2,interpolation=cv2.INTER_NEAREST))
    v=hm[~np.isnan(hm)]; print(os.path.basename(f),w,h,m,'valid',v.size/(w*h),'pct',np.percentile(v,[5,50,95]) if v.size else '')

import sys,struct,numpy as np,cv2
f=sys.argv[1]; B=int(sys.argv[2]); minv=int(sys.argv[3])
b=open(f,'rb').read(); w,h,m=struct.unpack('>3i',b[:12]); a=np.frombuffer(b[12:],'>f4').astype(np.float32)
R=np.stack([a[w*h*(1+2*i):w*h*(2+2*i)].reshape(h,w) for i in range(m)]); C=np.stack([a[w*h*(2+2*i):w*h*(3+2*i)].reshape(h,w) for i in range(m)])
R[(C<.6)|np.isnan(R)]=np.nan
import warnings; warnings.simplefilter('ignore')
med=np.nanmedian(R,0); cnt=np.sum(np.abs(R-med)<=3,0); hm=np.where(cnt>=2,med,np.nan)
E=10; hm[:E,:]=np.nan;hm[-E:,:]=np.nan;hm[:,:E]=np.nan;hm[:,-E:]=np.nan
H,W=h//B,w//B; g=hm[:H*B,:W*B].reshape(H,B,W,B).transpose(0,2,1,3).reshape(H,W,B*B)
cn=np.sum(~np.isnan(g),2); cm=np.nanmedian(g,2); cm[cn<minv]=np.nan
# fill laplace, border 0
x=np.where(np.isnan(cm),0,cm); free=np.isnan(cm); x[0,:]=x[-1,:]=0; x[:,0]=x[:,-1]=0; free[0,:]=free[-1,:]=free[:,0]=free[:,-1]=False
for _ in range(3000):
    nb=(np.roll(x,1,0)+np.roll(x,-1,0)+np.roll(x,1,1)+np.roll(x,-1,1))/4; x=np.where(free,nb,x)
x[np.abs(x)<2]=0
up=cv2.resize(x,(w,h),interpolation=cv2.INTER_LINEAR)
v=np.clip((up+20)/30,0,1); im=cv2.applyColorMap((v*255).astype(np.uint8),cv2.COLORMAP_JET)
print('min max',up.min(),up.max())
cv2.imwrite(sys.argv[4],cv2.resize(cv2.flip(im,0),None,fx=2,fy=2))

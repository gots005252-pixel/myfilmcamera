import sys,struct,numpy as np,cv2
f=sys.argv[1]; need=int(sys.argv[2]); tol=float(sys.argv[3]); cmin=float(sys.argv[4]); blob=int(sys.argv[5])
b=open(f,'rb').read(); w,h,m=struct.unpack('>3i',b[:12]); a=np.frombuffer(b[12:],'>f4').astype(np.float32)
R=np.stack([a[w*h*(1+2*i):w*h*(2+2*i)].reshape(h,w) for i in range(m)]); C=np.stack([a[w*h*(2+2*i):w*h*(3+2*i)].reshape(h,w) for i in range(m)])
R[(C<cmin)|np.isnan(R)]=np.nan
med=np.nanmedian(R,0); cnt=np.sum(np.abs(R-med)<=tol,0)
hm=np.where(cnt>=need,med,np.nan)
foot=~np.isnan(C[0])|True
# edge skip 10
hm[:10,:]=np.nan;hm[-10:,:]=np.nan;hm[:,:10]=np.nan;hm[:,-10:]=np.nan
bump=(~np.isnan(hm))&(np.abs(hm)>=2)
n,lab,st,_=cv2.connectedComponentsWithStats(bump.astype(np.uint8),8)
for i in range(1,n):
    if st[i,4]<blob: hm[lab==i]=np.nan
v=np.clip((hm+20)/30,0,1); im=cv2.applyColorMap(np.nan_to_num(v*255).astype(np.uint8),cv2.COLORMAP_JET); im[np.isnan(hm)]=40
print('valid',np.mean(~np.isnan(hm)))
cv2.imwrite(sys.argv[6],cv2.resize(cv2.flip(im,0),None,fx=2,fy=2,interpolation=cv2.INTER_NEAREST))

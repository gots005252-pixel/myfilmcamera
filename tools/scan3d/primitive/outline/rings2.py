# 網の周期を FFT で消し（格子の整数結合に切れ込み）、深さごとの方位平均の勾配で同心円を拾う
import numpy as np,cv2,glob
MM=0.125;cx,cy=68.1/MM,59.9/MM;R=int(52/MM)
p1,a1,p2,a2=2.46,-45.0,2.514,46.3
k1=np.array([np.cos(np.radians(a1)),np.sin(np.radians(a1))])/p1;k2=np.array([np.cos(np.radians(a2)),np.sin(np.radians(a2))])/p2
def notch(c):
    N=c.shape[0];f=np.fft.fftfreq(N,MM);FX,FY=np.meshgrid(f,f);m=np.ones_like(c)
    for i in range(-3,4):
        for j in range(-3,4):
            if i==0 and j==0:continue
            k=i*k1+j*k2;m*=1-np.exp(-((FX-k[0])**2+(FY-k[1])**2)/(2*0.04**2))
    return np.real(np.fft.ifft2(np.fft.fft2(c)*m))
hs=[];S=[]
yy,xx=np.mgrid[-R:R,-R:R];r=np.hypot(xx,yy)*MM;th=np.arctan2(yy,xx);sec=((th+np.pi)/(2*np.pi)*12).astype(int)%12
bins=np.arange(2,52,0.25);rc=bins[:-1]+0.125;ib=np.digitize(r,bins)-1
for fn in sorted(glob.glob('orthoF_h*.npy'),key=lambda s:int(s.split('_h')[1][:-4])):
    h=int(fn.split('_h')[1][:-4]);a=np.load(fn);c=a[int(cy-R):int(cy+R),int(cx-R):int(cx+R)].astype(np.float64);c=notch(c-c.mean())
    if h in(-16,-4,6):cv2.imwrite(f'notch_h{h}.png',cv2.resize(cv2.normalize(c,None,0,255,cv2.NORM_MINMAX).astype(np.uint8),None,fx=0.4,fy=0.4))
    prof=np.array([[c[(ib==b)&(sec==s)].mean() for b in range(len(rc))] for s in range(12)])
    d=np.gradient(prof,axis=1)/0.25
    # 12 方位でそろう勾配：平均の絶対値（そろうほど大）。そろい度＝|平均|/平均|・|
    mean=d.mean(0);cons=np.abs(mean)/(np.abs(d).mean(0)+1e-9)
    hs.append(h);S.append(np.abs(mean)*cons)
S=np.array(S);hs=np.array(hs);np.save('ringS.npy',S)
best=S.max(0);bh=hs[S.argmax(0)];thr=np.percentile(best,75)
pk=[(round(rc[i],2),int(bh[i]),round(best[i],4)) for i in range(2,len(rc)-2) if best[i]==best[max(0,i-4):i+5].max() and best[i]>thr]
print('rings (r mm, h of sharpest, strength); thr',round(thr,4));[print(p) for p in pk]
import matplotlib;matplotlib.use('Agg');import matplotlib.pyplot as plt
plt.figure(figsize=(8,4));plt.imshow(S,aspect='auto',extent=[rc[0],rc[-1],hs[-1]+1,hs[0]-1],cmap='magma');plt.xlabel('r mm');plt.ylabel('h mm');plt.colorbar();plt.tight_layout();plt.savefig('ringS.png',dpi=90)

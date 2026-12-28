# 机を真上から見た形に写真をそろえる → 写真ごとの明るさの差とつやを分ける
from com import *
o=Rec('リンゴ');floor=float(open(o.O+'/floor.txt').read().split()[0]);px=.0004;half=.17;S=int(2*half/px);g=(np.arange(S)-S/2)*px;X,Z=np.meshgrid(o.c[0]+g,o.c[2]+g);P=np.stack([X,np.full_like(X,floor),Z],-1);A=[];used=[]
for i in range(len(o.P)):
    im=cv2.imread(o.D+o.P[i][0]).astype(np.float32);k=im.shape[1]/W;u,v,q=o.proj(P,i);d=np.linalg.norm(o.t[i]-np.array([o.c[0],floor,o.c[2]]));el=(o.t[i][1]-floor)/d
    if el<.45: continue
    ob=cv2.dilate((o.depth(i)>0).astype(np.uint8),np.ones((9,9)));bad=cv2.remap(ob,u.astype(np.float32),v.astype(np.float32),0,borderValue=1)>0
    a=cv2.remap(im,((u+.5)*k-.5).astype(np.float32),((v+.5)*k-.5).astype(np.float32),cv2.INTER_CUBIC,borderValue=(0,0,0));bad|=(u<2)|(v<2)|(u>W-3)|(v>H-3)|(a.max(2)>250);a=np.log(np.clip((a.clip(1,255)/255)**2.2,1e-4,1));a[bad]=np.nan;A.append(a.astype(np.float32));used.append(i)
A=np.stack(A);print('写真',len(A),A.shape);g_=np.zeros((len(A),1,1,3),np.float32)
med=lambda a:np.stack([np.nanmedian(a[:,y:y+50],0) for y in range(0,S,50)]) if 0 else np.concatenate([np.nanmedian(a[:,y:y+50],0) for y in range(0,S,50)])
T=med(A)
for _ in range(3): g_=np.nanmedian(A-T,axis=(1,2),keepdims=True);T=med(A-g_)
n=np.isfinite(A[...,0]).sum(0);np.savez('w/tb.npz',T=T,n=n,g=g_,used=used,px=px,c=[o.c[0],floor,o.c[2]]);R=A-g_-T
print('写真ごとの明るさの差',np.round(np.exp(np.nanpercentile(g_,[0,50,100])),2),'残り(つや・雑音)の中央',np.round(np.exp(np.nanmedian(np.abs(R)))-1,3))
sp=np.nanpercentile(R.mean(3)[:, ::4, ::4],95,axis=0);v=lambda a:(np.clip(np.exp(a),0,1)**(1/2.2)*255).astype(np.uint8)
k=int(np.nanargmax(np.nanmean(np.abs(np.where(R.mean(3)>.15,1.,0.)),axis=(1,2))));np.save('w/tb_k.npy',A[k]-g_[k]);print('つやの強い写真',used[k]);T0=np.where(n[...,None]>2,T,-9)
cv2.imwrite('w/tb1.jpg',np.hstack([v(T0),v(np.where(np.isfinite(A[k]),A[k]-g_[k],-9)),v(np.where(np.isfinite(R[k]),R[k],0)-1.2)]))

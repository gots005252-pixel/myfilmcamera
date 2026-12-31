# 房の中心から全方向へ線を伸ばし、写真ごとの筋の向き・葉の色との一致を集める → 房の状態（軸・開き・長さ・片側・濃さ）
from fit1 import *;from orient import field
def sph(n): i=np.arange(n)+.5;p=np.arccos(1-2*i/n);t=np.pi*(1+5**.5)*i;return np.c_[np.cos(t)*np.sin(p),np.cos(p),np.sin(t)*np.sin(p)]
ND,RR=192,np.arange(1,12)*.002   # 向きの数、中心からの距離 2〜22 mm
def rays(z,T,dz=.004):
    E=sph(ND);X=(T[:,None,None]+E[None,:,None]*RR[None,None,:,None]).reshape(-1,3);n=len(X);Kd=z['Kd'];KM=np.array([[Kd[0],0,Kd[2]],[0,Kd[1],Kd[3]],[0,0,1.]]);dist=np.array([Kd[4],Kd[5],0,0.]);A=np.zeros(n);W=np.zeros(n);Bg=np.zeros(n);Bn=np.zeros(n)
    for i in range(len(z['R'])):
        im=cv2.undistort(cv2.imread(z['D']+'/'+z['nm'][i]),KM,dist);H,Wd=im.shape[:2];p=(X-z['t'][i])@z['R'][i];u=(Kd[0]*p[:,0]/p[:,2]+Kd[2]).astype(np.float32);v=(Kd[1]*p[:,1]/p[:,2]+Kd[3]).astype(np.float32)
        x0,y0=int(max(u.min()-20,0)),int(max(v.min()-20,0));x1,y1=int(min(u.max()+20,Wd)),int(min(v.max()+20,H))
        if x1-x0<40 or y1-y0<40: continue
        Q,lf,_=field(im[y0:y1,x0:x1],.6,1.);cl=cv2.resize(z['CLS'][i],(Wd,H),interpolation=0)[y0:y1,x0:x1];sm=lambda a:np.concatenate([cv2.remap(a,(u[k:k+30000]-x0)[None],(v[k:k+30000]-y0)[None],cv2.INTER_LINEAR,borderValue=0)[0] for k in range(0,n,30000)])
        q=sm(Q.real.astype(np.float32))+1j*sm(Q.imag.astype(np.float32));L=sm(lf);g=(u>x0)&(v>y0)&(u<x1-1)&(v<y1-1)
        e=np.repeat(np.tile(E@z['R'][i],(len(T),1)),len(RR),0);du=(e[:,0]*p[:,2]-p[:,0]*e[:,2]);dv=(e[:,1]*p[:,2]-p[:,1]*e[:,2]);l=np.hypot(du,dv)/p[:,2]+1e-6;w=(du+1j*dv)/(l*p[:,2])
        zz=np.zeros(n);Zs=z['Z'][i];uu=np.clip(np.nan_to_num(u)//2,0,Zs.shape[1]-1).astype(int);vv=np.clip(np.nan_to_num(v)//2,0,Zs.shape[0]-1).astype(int);zz=Zs[vv,uu];d=p[:,2]-zz;vis=np.where(zz>0,np.where(d<dz,1.,np.exp(-((d-dz)/.004)**2)),1.)*g
        s=vis*np.clip(l,0,1);A+=s*(q*np.conj(w*w)).real;W+=s;Bg+=vis*(L<.3)*(sm((cl==1).astype(np.float32))<.3);Bn+=vis
    sh=(len(T),ND,len(RR));return E,(A/(W+2)).reshape(sh),(Bg/(Bn+2)).reshape(sh),W.reshape(sh)
if __name__=='__main__':
    from evs import truth,NMS,spearmanr
    tag=sys.argv[1];z=pickle.load(open('pad_%s.pkl'%tag,'rb'));S,Cn=truth(z);V=np.load('vt_%s.npy'%tag);t0=time.time();off=np.array([float(x) for x in sys.argv[2].split(',')])*1e-3 if len(sys.argv)>2 else 0
    E,A,B,W=rays(z,Cn+off);print('%.0f s'%(time.time()-t0));np.savez('ry_%s.npz'%tag,A=A,B=B,W=W)
    P,I,K=z['ND'];ax=np.array([(lambda e:(e/np.linalg.norm(e,axis=1)[:,None]))(P[I==i][:,4]-P[I==i][:,0]) .mean(0) for i in range(len(K))]);ax/=np.linalg.norm(ax,axis=1)[:,None]
    for nm,g in(('全部',V>0),('よく写る',V>np.median(V))):
        for c in(2,4,6):
            for p in(1,2,4):
                w=(np.clip(A[:,:,1:c].mean(2)*(1-B[:,:,1:c].mean(2))**2,0,None))**p;m=(w[...,None]*E).sum(1);m/=np.linalg.norm(m,axis=1)[:,None]+1e-9;print(nm,c,p,'軸のずれ（中央） %.0f 度'%np.degrees(np.median(np.arccos((m*ax).sum(1).clip(-1,1))[g])))
    # 本当に松葉のある向きと無い向きの見分け
    from sklearn.metrics import roc_auc_score as auc
    d=P[:,2]-P[:,0];d/=np.linalg.norm(d,axis=1)[:,None];H=np.zeros((len(K),ND));np.add.at(H,(I,np.argmax(d@E.T,1)),1);H=np.array([[h] for h in H])[:,0];near=(E@E.T>np.cos(.2)).astype(float);H=H@near;g=V>np.median(V)
    for nm,s in(('筋',A[:,:,1:4].mean(2)),('背景',-B[:,:,1:4].mean(2)),('両方',A[:,:,1:4].mean(2)-B[:,:,1:4].mean(2))): print(nm,'AUC %.3f'%auc((H[g]>2).ravel(),s[g].ravel()))

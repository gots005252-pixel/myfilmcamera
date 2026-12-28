# 切り抜きの違いが、輪郭から作る立体にどう効くか（2mm の升。正しい写真上の正解と比べる）
from com import *
for name,D,O in(('生け花','syn/I1/','syn/oI1'),('盆栽','syn/B1/','syn/oB1')):
    REC[name]=(D,O,3.);o=Rec(name);T=np.load(D+'truth.npz');V=np.concatenate([T[k] for k in T.files if k.endswith('|V')]);TZ=np.load(D+'z.npy');ms,h,S,mm,_=pickle.load(open('w/lay4_'+O.replace('/','_')+'.pkl','rb'));I=sorted(mm)
    tr={i:cv2.resize((TZ[int(o.P[i][0][-8:-4])]>0).astype(np.float32),(W,H),interpolation=cv2.INTER_AREA)>.4 for i in I};lo,hi=V.min(0)-.006,V.max(0)+.006;lo[1]=.003;vx=.002;ax=[np.arange(lo[k],hi[k],vx) for k in range(3)];X=np.stack(np.meshgrid(*ax,indexing='ij'),-1).reshape(-1,3)
    val=I[3::8];use=[i for i in I if i not in val]
    for nm,m_ in(('色の領域',ms),('2層＋色',mm),('正しい切り抜き',tr)):
        best=None
        for th in(.6,.7,.8,.9,.97):
            if best is None:
                A=np.zeros(len(X));B=np.zeros(len(X))
                for i in use: u,v,q=o.proj(X,i);k=(u>1)&(v>1)&(u<W-2)&(v<H-2);d=cv2.dilate(m_[i].astype(np.uint8),np.ones((3,3)));B[k]+=1;A[k]+=d[v[k].round().astype(int),u[k].round().astype(int)]
            K=X[(A>=th*B)&(B>=6)];r=[]
            for i in val:
                M=tr[i];u,v,q=o.proj(K,i);z=np.zeros((H,W),np.uint8);k=(u>2)&(v>2)&(u<W-3)&(v<H-3);z[v[k].round().astype(int),u[k].round().astype(int)]=1;z=cv2.dilate(z,np.ones((3,3)))>0;gap=(cv2.morphologyEx(M.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(31,31)))>0)&~M;r.append((100*(z&M).sum()/(z|M).sum(),100*(gap&z).sum()/gap.sum(),100*(M&~z).sum()/M.sum()))
            r=np.median(r,0);best=(r,th) if best is None or r[0]>best[0][0] else best
        print(name,nm,'→ 立体の影の一致 %.0f%% すき間の埋まり %.0f%% 物の抜け %.0f%%（写真の%.0f%%で物なら残す）'%(*best[0],best[1]*100),flush=True)

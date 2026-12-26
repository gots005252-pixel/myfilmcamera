import numpy as np,json,cv2
rv=lambda M:cv2.Rodrigues(M)[0].ravel()
def load(sc,ho):
    L=[l.split() for l in open(ho+'/poses.txt')][:-1]; js=json.load(open(sc+'/scan.json')); at={p['file']:p for p in js['photos']}; nm=[l[0] for l in L]
    R=np.array([l[1:10] for l in L],float).reshape(-1,3,3); C=np.array([l[10:13] for l in L],float); Ra=np.array([at[n]['R'] for n in nm],float).reshape(-1,3,3); Ca=np.array([at[n]['t'] for n in nm],float); T=np.array([at[n]['timeNs'] for n in nm])*1e-9
    A=[(p['timeNs']*1e-9,np.array(p['R'],float).reshape(3,3),np.array(p['t'],float)) for p in js['photos']]; ta=np.array([a[0] for a in A]); V=np.zeros((len(nm),3)); W=np.zeros((len(nm),3))
    for k,t in enumerate(T):   # 前後の写真から速度（世界）と角速度（カメラ）
        i=int(np.abs(ta-t).argmin()); a,b=max(0,i-1),min(len(A)-1,i+1); dt=A[b][0]-A[a][0]
        if 0<dt<4: V[k]=(A[b][2]-A[a][2])/dt; W[k]=rv(A[a][1].T@A[b][1])/dt
    return nm,R,C,Ra,Ca,T-T[0],V,W,np.array(js['box']['center'])
D={'スピーカー':load('S','a2'),'水飲み場':load('S2/Scan_20261223_123932','c1')}
def align(Ca,C,scale):   # 全体の回転・移動（・縮尺）
    a=Ca-np.median(Ca,0); b=C-np.median(C,0); w=np.ones(len(a))
    for _ in range(20): ma,mb=(w[:,None]*a).sum(0)/w.sum(),(w[:,None]*b).sum(0)/w.sum(); U,S,Vt=np.linalg.svd(((b-mb)*w[:,None]).T@(a-ma)); Q=U@np.diag([1,1,np.sign(np.linalg.det(U@Vt))])@Vt; s=S.sum()/(w[:,None]*(a-ma)**2).sum() if scale else 1.; e=np.linalg.norm(b-mb-s*(a-ma)@Q.T,axis=1); w=1/(1+(e/.004)**2)
    return Q,s,np.median(C,0)+mb-s*Q@(np.median(Ca,0)+ma)
rms=lambda e:np.sqrt((e**2).sum(1).mean())*1000
fit={}
for k,(nm,R,C,Ra,Ca,T,V,W,c) in D.items():
    Q,s,t=align(Ca,C,False); e=C-(Ca@Q.T+t); er=np.degrees(np.array([rv(r@(Q@a).T) for r,a in zip(R,Ra)])); er-=np.median(er,0); q1,s1,t1=align(Ca,C,True); e1=C-(s1*Ca@q1.T+t1)
    print('==',k,'写真 %d 時間 %.0f 秒 位置の残り RMS %.1f mm 向き %.2f° | 縮尺 %.4f で %.1f mm'%(len(nm),T[-1],rms(e),np.sqrt((er**2).sum(1).mean()),s1,rms(e1)))
    # 線形の要因：速度×遅れ（1）、カメラ座標での一定のずれ（3）、縮尺（1）、鉛直まわりの直線的な流れ（1）、時間に比例した移動（3）
    r=R; f={'時刻の遅れ':(V@Q.T)[...,None],'カメラ内の一定のずれ':r,'縮尺':((Ca-c)@Q.T)[...,None],'時間に比例した流れ':np.einsum('n,ij->nij',T/T[-1]-.5,np.eye(3)),'時間に比例した回転':np.stack([np.cross(ax,(Ca-c)@Q.T)*(T/T[-1]-.5)[:,None] for ax in np.eye(3)],2)}
    base=np.repeat(np.eye(3)[None],len(e),0); 
    def cv(F):   # 時間で 5 つの塊に分け、4 つで求めて残り 1 つを予想
        A=np.concatenate([base]+F,2); p=np.zeros_like(e); b=np.minimum((np.arange(len(e))*5)//len(e),4)
        for h in range(5): m=b!=h; x=np.linalg.lstsq(A[m].reshape(-1,A.shape[2]),e[m].ravel(),rcond=None)[0]; p[~m]=(A[~m]@x)
        x=np.linalg.lstsq(A.reshape(-1,A.shape[2]),e.ravel(),rcond=None)[0]; return rms(e-p),rms(e-A@x),x[3:]
    b0=cv([]); print('   何もなし：予想 %.1f 当てはめ %.1f'%b0[:2])
    for n,F in f.items(): a=cv([F]); print('   %-12s 予想 %.1f 当てはめ %.1f mm  係数 %s'%(n,a[0],a[1],np.round(a[2]*(1000 if n!='縮尺' else 1000),1))); fit[(k,n)]=a[2]
    a=cv(list(f.values())); print('   全部          予想 %.1f 当てはめ %.1f'%a[:2])
    # なめらかさ：隣の確かな写真から内挿（1 つ飛ばし・間隔を広げる）
    for g in (1,2,4,8):
        p=[]; 
        for i in range(g,len(e)-g): u=(T[i]-T[i-g])/(T[i+g]-T[i-g]); p.append(e[i]-(e[i-g]*(1-u)+e[i+g]*u))
        print('   前後 %2d 枚先（約 %.0f 秒）から内挿：残り 中央 %.1f 9割 %.1f mm'%(g,np.median(T[g:]-T[:-g]),np.median(np.linalg.norm(p,axis=1))*1000,np.quantile(np.linalg.norm(p,axis=1),.9)*1000))
    st=np.linalg.norm(np.diff(e,axis=0),axis=1)*1000; j=np.argsort(-st)[:6]; print('   1 枚ごとの変化 中央 %.1f mm、大きい所 '%np.median(st)+' '.join('%.0f秒:%.0f(向き%.1f°/s)'%(T[i+1],st[i],np.degrees(np.linalg.norm(W[i+1]))) for i in j))
    np.save('w/e_%s.npy'%('S' if k[0]=='ス' else 'F'),np.c_[T,e,er])

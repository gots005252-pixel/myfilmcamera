# 陰影による円柱と角の見分けの試験（円柱の試作 cyl.py・cyl_check.py の結果 cyl.pkl を使う。パスは /home/claude 直書き）
import sys,os,re,json,numpy as np,cv2,pickle
sys.argv=['x','S2/Scan_20261223_123932','c1','c1/cyl']; os.environ['ALL']='1'
s=open('cyl2.py').read(); exec(s[:s.index("def gather")] if "def gather" in s else s[:s.index("def same(z,y)")])
Z=[z for z in pickle.load(open('c1/cyl/cyl.pkl','rb')) if z['x'][1]>.5]
up=np.array([0,1.,0]); ss=np.linspace(-1.35,1.35,109); res=[]
for zi,z in enumerate(Z):
    x0,d,r,ext=z['x0'],z['d'],z['r'],z['ext']; e2=np.cross(d,up); e2/=np.linalg.norm(e2); e1=np.cross(e2,d); e1*=np.sign(e1@up)
    ts=np.linspace(ext[0]+.12*(ext[1]-ext[0]),ext[1]-.12*(ext[1]-ext[0]),60); rows=[]
    for i,e in zip(z['views'],z['each']):
        if e<.35: continue
        w=x0-C[i]; w=w-(w@d)*d; D=np.linalg.norm(w); w/=D; t=np.cross(d,w); hh=ss*r; sa=hh/D; ca=np.sqrt(1-sa*sa); Tn=ca[:,None]*w+sa[:,None]*t; X=x0-w*D+(D*ca)[:,None]*Tn
        u,q=proj(i,(X[:,None]+ts[None,:,None]*d).reshape(-1,3)); u=u.reshape(len(ss),-1,2).astype(np.float32); g=cv2.imread(os.path.join(scan,names[i])); f_=g.shape[1]/W; g=cv2.cvtColor(g,cv2.COLOR_BGR2GRAY).astype(np.float32)
        v=cv2.remap(g,(u[...,0]+.5)*f_-.5,(u[...,1]+.5)*f_-.5,1); P=np.log(np.median(v,1)+4); rough=np.median(np.abs(np.diff(v,axis=1)),1)   # 軸に沿ったざらつき
        wd=np.hypot(*(u[-1]-u[0]).mean(0))/2.7*2*f_
        inn=np.abs(ss)<=.86; sm=cv2.GaussianBlur(P[None],(0,0),1.2)[0]; G=np.gradient(sm,ss); G[~inn]=0; k=int(np.argmax(np.abs(G)))
        nn=ca[k]*t-sa[k]*w; no=ss[k]*nn-np.sqrt(max(0,1-ss[k]**2))*Tn[k]
        phi=np.degrees(np.arctan2(no@e1,no@e2)); c=-w; psi=np.degrees(np.arctan2(c@e1,c@e2))
        # 境目の幅（最大の傾きで割った、明暗の全幅）と、いちばん急な所（幅の 8 %）に集まる変化の割合
        tv=np.abs(np.diff(sm))[inn[:-1]&inn[1:]]; K_=max(1,int(.08*2/(ss[1]-ss[0]))); conc=np.convolve(tv,np.ones(K_),'valid').max()/tv.sum()
        rows.append((i,psi,phi,np.sign(G[k]),abs(G[k]),conc,wd,np.median(rough[inn]),P))
    res.append(rows); a=np.array([q[1:8] for q in rows]); print('手すり%d 写真 %d 太さ %.0f px 急な所に集まる割合 中央 %.2f'%(zi,len(a),np.median(a[:,5]),np.median(a[:,4])))
    # φ = a + b ψ を、符号ごとに頑健に
    for sg in (1,-1):
        m=a[:,2]==sg
        if m.sum()<8: continue
        x=a[m,0]; y=a[m,1]; x=(x+360)%360 if (np.abs(x)>150).any() else x; y=(y-x+180)%360-180+x; best=None
        rng=np.random.default_rng(1)
        for _ in range(3000):
            p,q=rng.choice(len(x),2,False)
            if abs(x[p]-x[q])<12: continue
            b=(y[p]-y[q])/(x[p]-x[q]); c0=y[p]-b*x[p]; n=(np.abs(y-c0-b*x)<8).sum()
            if best is None or n>best[0]: best=(n,b,c0)
        n,b,c0=best; k=np.abs(y-c0-b*x)<8; b,c0=np.polyfit(x[k],y[k],1); print('   符号%+d 写真%d 見る向き %.0f〜%.0f° 動きの比 %.2f（当てはまり %d/%d）'%(sg,m.sum(),x.min(),x.max(),b,k.sum(),len(x)))
pickle.dump((res,ss),open('w/shade.pkl','wb'))

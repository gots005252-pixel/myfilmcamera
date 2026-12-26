# 輪郭を使わず、面の内側の明暗だけから軸の向きを求める：明るさは軸に沿って変わらない → 画像の「変わらない向き」とカメラを通る平面は軸を含む向き d を含む → d は法線の散らばりの最小固有ベクトル
import sys,os,re,json,numpy as np,cv2,pickle
def job(sc,ho,od,pick,title,truth=None):
    global scan,hout,outd
    sys.argv=['x',sc,ho,od]; os.environ['ALL']='1'; s=open('/home/claude/cyl2.py').read(); g={}; exec(s[:s.index("def same(z,y)")],g); C,R,K,names,proj=g['C'],g['R'],g['K'],g['names'],g['proj']; und=g['und']
    print('==',title); rng=np.random.default_rng(0)
    for z in pick(pickle.load(open(od+'/cyl.pkl','rb'))):
        x0,d,r,ext=z['x0'],z['d'],z['r'],z['ext']; mid=x0+(ext[0]+ext[1])/2*d; N_=[];W=[]; one=[]
        for i in z['views']:
            L0=ext[1]-ext[0]; P=mid+np.outer(np.linspace(-.35,.35,2)*L0,d); u,zz=proj(i,P); 
            if zz.min()<.1: continue
            w=mid-C[i]; w=w-(w@d)*d; D=np.linalg.norm(w); half=.62*r/D*K[0]; ln=np.hypot(*(u[1]-u[0])); c=u.mean(0)
            if half<4 or ln<40: continue
            # 位置だけ使い、向きは使わない：中心のまわりの円（半径＝太さの内側）を軸に沿って並べる代わりに、画像の小窓を長さ方向に集める
            im=g['np'].asarray(cv2.cvtColor(cv2.resize(cv2.imread(sc+'/'+names[i]),(1280,720),interpolation=cv2.INTER_AREA),6),np.float32); im=cv2.GaussianBlur(np.log(im+6),(0,0),1.0); gx=cv2.Sobel(im,5,1,0,ksize=3)/8; gy=cv2.Sobel(im,5,0,1,ksize=3)/8
            m=np.zeros(im.shape,np.uint8)
            if MODE=='丸': cv2.circle(m,tuple(int(v) for v in np.round(c)),max(3,int(half)),1,-1)
            else:
                th=np.radians(MODE); e_=(u[1]-u[0])*.5*min(1,.9*half/max(1e-6,.5*ln*abs(np.sin(th)))) if MODE else (u[1]-u[0])/2; e_=np.array([e_[0]*np.cos(th)-e_[1]*np.sin(th),e_[0]*np.sin(th)+e_[1]*np.cos(th)]); cv2.line(m,tuple(int(v) for v in np.round(c-e_)),tuple(int(v) for v in np.round(c+e_)),1,max(3,int(half)))
            q=m>0
            if q.sum()<40: continue
            a=np.array([[ (gx[q]**2).sum(),(gx[q]*gy[q]).sum()],[0,(gy[q]**2).sum()]]); a[1,0]=a[0,1]; ev,V=np.linalg.eigh(a); coh=(ev[1]-ev[0])/(ev[1]+ev[0]+1e-9)
            if coh<.8 or np.sqrt(ev[1]/q.sum())<.004: continue
            t=V[:,0]; p0=und(c[None])[0]; p1=und((c+20*t)[None])[0]; n=np.cross(np.r_[p0,1],np.r_[p1,1]); n=R[i]@(n/np.linalg.norm(n)); N_.append(n); W.append(coh); one.append(np.degrees(np.arcsin(min(1,abs(n@d)))))
        if len(N_)<6: print('   r%.1f 使える写真 %d 枚（不足）'%(r*1e3,len(N_))); continue
        N_=np.array(N_); w=np.ones(len(N_)); 
        for _ in range(30): ev,V=np.linalg.eigh((N_*w[:,None]).T@N_); e=np.degrees(np.arcsin(np.clip(np.abs(N_@V[:,0]),0,1))); w=1/(1+(e/2)**2)**2
        err=np.degrees(np.arccos(min(1,abs(V[:,0]@d)))); sub=[]
        for k in range(200):
            j=rng.choice(len(N_),min(8,len(N_)),False); M=N_[j]; ww=np.ones(len(j))
            for _ in range(15): E,U=np.linalg.eigh((M*ww[:,None]).T@M); q=np.degrees(np.arcsin(np.clip(np.abs(M@U[:,0]),0,1))); ww=1/(1+(q/2)**2)**2
            sub.append(np.degrees(np.arccos(min(1,abs(U[:,0]@d)))))
        print('   r%.1f 写真 %d/%d 枚  軸の向きの差 %.2f°（合う写真 %d%%）  8 枚だけなら 中央 %.1f° 9割 %.1f°'%(r*1e3,len(N_),len(z['views']),err,100*(e<2).mean(),np.median(sub),np.quantile(sub,.9)))

rail=lambda k:[z for z in k if z['x'][1]>.5]
for MODE in ('丸',8,-8): job('S2/Scan_20261223_123932','c1','c1/cyl',rail,'手すり 窓：%s'%MODE)
MODE='丸'
job('S2/Scan_20261223_123932','c1','c1/cyl',lambda k:[z for z in k if z['x'][1]<.3 and z['lift']>1.4][:4],'排水溝の格子（対照）')
job('S','a2','a2/cyl',lambda k:sorted([z for z in k if z['L']>.05],key=lambda z:-z['lift'])[:6],'スピーカーの候補（対照：角・木目）')

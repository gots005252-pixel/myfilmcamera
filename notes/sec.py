import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2
from backtest import load_glb
D='/home/claude/S2/Scan_20261223_123932/'
L=[l.split() for l in open('h1/poses.txt')];K=[float(x) for x in L[-1][1:]];P=[(p[0],np.array(p[1:10],float).reshape(3,3),np.array(p[10:13],float)) for p in L[:-1]]
pos,idx,*_=load_glb('h1/model.glb'); T=pos[idx]; X=np.fromfile('h1/ba.bin','<f4').reshape(-1,3)
C={'前の手すり':(-23,669,279,.97,-.01,.25,16.6),'横の手すり1':(-186,677,-34,-.24,-.01,.97,16.0),'横の手すり2':(239,669,135,-.24,-.02,.97,15.9)}
cen=pos[pos[:,1]>.5].mean(0); print('流しの中心',cen*1000)
def pr(R,t,Y):
    q=(Y-t)@R;x=q[:,0]/q[:,2];y=q[:,1]/q[:,2];r=x*x+y*y;g=1+K[4]*r+K[5]*r*r;return np.stack([K[0]*x*g+K[2],K[1]*y*g+K[3]],1),q[:,2]
ims=[]
for i,(n,c) in enumerate(C.items()):
    o=np.array(c[:3])/1e3;d=np.array(c[3:6]);d/=np.linalg.norm(d);up=np.array([0,1.,0]);u=np.cross(up,d);u/=np.linalg.norm(u);u*=np.sign(u@(cen-o));v=np.cross(d,u);v*=np.sign(v[1])
    a=(T-o)@d; m=(a.min(1)<0)&(a.max(1)>0); im=np.full((640,900,3),255,np.uint8); S=2.6; f=lambda p:(int(250+p[0]*1000*S),int(320-p[1]*1000*S))
    for t,s in zip(T[m],a[m]):
        pt=[]
        for j in range(3):
            k=(j+1)%3
            if s[j]*s[k]<0: w=t[j]+(t[k]-t[j])*s[j]/(s[j]-s[k])-o; pt.append((w@u,w@v))
        if len(pt)==2: cv2.line(im,f(pt[0]),f(pt[1]),(60,60,60),2,16)
    cv2.circle(im,f((0,0)),int(c[6]*S),(0,0,230),2,16)
    w=X-o; nr=np.abs(w@d)<.04
    for q in w[nr]: cv2.circle(im,f((q@u,q@v)),2,(230,120,0),-1)
    cv2.line(im,(20,620),(20+int(100*S),620),(0,0,0),3); cv2.putText(im,'100 mm',(25,610),0,.6,(0,0,0),1)
    ims.append(im)
    # すき間：手すりの内側 r+8〜r+40 mm。写真で、その点が枠内か・見下ろし角
    g=o+u*(c[6]/1e3+.02); up_,dn=[],[]
    ins=[];thr=[]
    for nme,R,t in P:
        uv,z=pr(R,t,g[None]); 
        if z[0]<.1 or not(0<uv[0,0]<1280 and 0<uv[0,1]<720): continue
        # 断面内での視線の向き（軸に垂直な面へ落とす）
        r=g-t; rr=np.array([r@u,r@v]); el=np.degrees(np.arctan2(-rr[1],abs(rr[0]))); ins.append(nme); thr.append((el,rr[0]>0,nme[7:11],z[0]))
    e=np.array([x[0] for x in thr]); print(n,'すき間が枠内の写真',len(ins),'断面内の見下ろし角 60°超',(e>60).sum(),'45-60',((e>45)&(e<=60)).sum(),'30-45',((e>30)&(e<=45)).sum(),'30未満',(e<=30).sum(),'距離中央 %.2f'%np.median([x[3] for x in thr]),'近くの特徴点',int((nr&(np.hypot(w@u,w@v)<c[6]/1e3+.006)).sum()))
    print('   急な写真',[(x[2],round(x[0])) for x in sorted(thr,reverse=True)[:8]])
cv2.imwrite('w/sec.png',np.hstack(ims))
z=[np.linalg.norm(t-cen) for _,_,t in P]; print('カメラ〜流し 中央 %.2f m  範囲 %.2f〜%.2f；552幅の1画素 %.1f mm／1280幅 %.1f mm／1920幅 %.1f mm'%(np.median(z),min(z),max(z),np.median(z)/K[0]*1280/552*1e3,np.median(z)/K[0]*1e3,np.median(z)/K[0]*1280/1920*1e3))

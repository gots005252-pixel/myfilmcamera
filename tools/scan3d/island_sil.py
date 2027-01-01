# 島の合わせ直し（ScanIsland）の検査：特徴点を使わず、模型の輪郭と写真の明暗の境目のずれで位置を測る。/tmp/h_A_0・h_A_1 は -Ds3d.island=0/1 の Harness の出力
import sys,json,numpy as np,cv2; sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d'); import backtest as B
scan='/home/claude/scan-data/Scan_20261227_173243/'; _ix={p['file']:i for i,p in enumerate(json.load(open(scan+'scan.json'))['photos'])}; no=lambda f:_ix[f]
def poses(h):
    d={};K=None
    for l in open(h+'/poses.txt'):
        a=l.split()
        if a[0]=='K': K=list(map(float,a[1:]))
        else: d[no(a[0])]=(a[0],np.array(a[1:10],float).reshape(3,3),np.array(a[10:13],float))
    return d,K
P0,K=poses('/tmp/h_A_0');P1,K1=poses('/tmp/h_A_1'); print(K[:4],K1[:4])
def mesh(h):
    pos,idx,*_=B.load_glb(h+'/textured.glb'); fl=float(open(h+'/floor.txt').read().split()[0]); pos=np.asarray(pos,float); idx=np.asarray(idx).reshape(-1,3); print(h,len(pos),'床',fl,'範囲',pos.min(0),pos.max(0)); return pos,idx[(pos[idx][:,:,1]>fl+.003).all(1)]
M={v:mesh('/tmp/h_A_%d'%v) for v in (0,1)}
def mask(m,R,t):
    pos,idx=m; c=(pos-t)@R; x=c[:,0]/c[:,2];y=c[:,1]/c[:,2];r=x*x+y*y;d=1+K[4]*r+K[5]*r*r; p=np.stack([K[0]*x*d+K[2],K[1]*y*d+K[3]],1); im=np.zeros((720+400,1280+400),np.uint8)
    for f in idx: cv2.fillConvexPoly(im,np.round((p[f]+200)*16).astype(np.int32),255,shift=4)
    return im,np.median(c[:,2])
def best(im,g):   # 輪郭を ±40 px ずらし、輪郭に直交する明暗の勾配の強さが最大の所
    cs,_=cv2.findContours(im,cv2.RETR_EXTERNAL,cv2.CHAIN_APPROX_NONE); c=max(cs,key=cv2.contourArea)[:,0].astype(float)-200; s=cv2.GaussianBlur(im.astype(np.float32),(0,0),3); nx=cv2.Sobel(s,5,1,0);ny=cv2.Sobel(s,5,0,1); ii=(c+200).astype(int); n=np.stack([nx[ii[:,1],ii[:,0]],ny[ii[:,1],ii[:,0]]],1); n/=np.linalg.norm(n,axis=1)[:,None]+1e-9
    low=c[:,1]>np.percentile(c[:,1],88); c,n=c[~low],n[~low]  # 接地の影の所は使わない
    L=cv2.cvtColor(g,cv2.COLOR_BGR2LAB).astype(np.float32); L=cv2.GaussianBlur(L,(0,0),1.5); G=[(cv2.Sobel(L[:,:,k],5,1,0),cv2.Sobel(L[:,:,k],5,0,1)) for k in range(3)]; S=np.zeros((81,81))
    for dy in range(-40,41):
        for dx in range(-40,41):
            q=np.round(c+[dx,dy]).astype(int); ok=(q[:,0]>2)&(q[:,1]>2)&(q[:,0]<1277)&(q[:,1]<717)
            if ok.sum()<.4*len(q): continue
            v=sum(np.abs(gx[q[ok,1],q[ok,0]]*n[ok,0]+gy[q[ok,1],q[ok,0]]*n[ok,1]) for gx,gy in G); S[dy+40,dx+40]=np.minimum(v,60).mean()
    y,x=np.unravel_index(S.argmax(),S.shape); return x-40,y-40,S.max()/np.median(S[S>0])
isl=[135,136,139,149,151,154,155,143,152,145,146,148]; ctl=[i for i in sorted(P0) if i not in isl][5::8]; out=[]
for nm,L in (('島',isl),('対照',ctl)):
    print('==',nm); E={(m,p):[] for m in (0,1) for p in (0,1)}
    for i in L:
        g=cv2.imread(scan+P0[i][0]); g=cv2.resize(g,(1280,720),interpolation=cv2.INTER_AREA); s=''
        for m in (0,1):
            for p,P in ((0,P0),(1,P1)):
                im,z=mask(M[m],P[i][1],P[i][2]); x,y,c=best(im,g); e=np.hypot(x,y)*z/K[0]*1000; E[m,p].append(e); s+=' 模型%d位置%d %+d,%+d=%.1fmm(%.1f)'%(m,p,x,y,e,c)
        print(i,s,flush=True)
    for k,v in E.items(): print(nm,'模型%d 位置%d 中央 %.2f 平均 %.2f mm'%(*k,np.median(v),np.mean(v)))

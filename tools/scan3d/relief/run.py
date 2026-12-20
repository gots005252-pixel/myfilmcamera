import sys; sys.path.insert(0,'/home/claude/an3')
from common import *
import itertools, pickle
P,kk=load()
side=sys.argv[1]; n,d=(FN,FD) if side=='front' else (BN,BD)
W=960; H=540; Kc,dist=Kmat(kk,W)
ks,c=pick_pairs(P,n,d,cmin=.65)
cosd=dict(ks); ks=[a for a,_ in ks if cover(a,P,kk,n,d)>=.97]
print('cands',[k[-8:-4] for k in ks])
def rotang(a,b): return np.degrees(np.arccos(np.clip((np.trace(P[a][0].T@P[b][0])-1)/2,-1,1)))
pairs=[]
for a,b in itertools.combinations(ks,2):
    B=np.linalg.norm(P[a][1]-P[b][1]); r=rotang(a,b)
    Tr=P[b][0].T@(P[a][1]-P[b][1])
    if .04<=B<=.15 and r<22 and abs(Tr[2])<.8*max(abs(Tr[0]),abs(Tr[1])): pairs.append((min(cosd[a],cosd[b])-r/100,a,b,B,r))
pairs.sort(reverse=True)
sel=[];used={}
for s,a,b,B,r in pairs:
    pass
    sel.append((a,b,B,r)); used[a]=used[b]=1
    if len(sel)==3: break
print('pairs',[(a[-8:-4],b[-8:-4],round(B*100,1),round(r,1)) for a,b,B,r in sel])
# ---- SGBM ----
res=.001
x0,x1,y0,y1=-.09,.05,.02,.22
gw=int((x1-x0)/res); gh=int((y1-y0)/res)
maps=[]; sel2=[]
FIX={'front':[('0081','0082'),('0084','0086'),('0057','0084')],'back':[('0099','0101'),('0101','0102'),('0069','0099')]}[side]
pairs=[(0,'photos/%s.jpg'%x,'photos/%s.jpg'%y,np.linalg.norm(P['photos/%s.jpg'%x][1]-P['photos/%s.jpg'%y][1]),rotang('photos/%s.jpg'%x,'photos/%s.jpg'%y)) for x,y in FIX]
done=0
for a,b,B,r in [(a,b,B,r) for _,a,b,B,r in pairs]:
    if done==3: break
    Ra,ta=P[a]; Rb,tb=P[b]
    ia=cv2.undistort(img(a,W),Kc,dist); ib=cv2.undistort(img(b,W),Kc,dist)
    K2=Kc.copy(); sz=(W,H)
    Tr=Rb.T@(ta-tb); rot=abs(Tr[1])>abs(Tr[0])
    if rot:
        M=np.array([[0,-1,0],[1,0,0],[0,0,1.]])
        Ra=Ra@M.T; Rb=Rb@M.T; ia=cv2.rotate(ia,cv2.ROTATE_90_CLOCKWISE); ib=cv2.rotate(ib,cv2.ROTATE_90_CLOCKWISE)
        K2=np.array([[Kc[1,1],0,H-1-Kc[1,2]],[0,Kc[0,0],Kc[0,2]],[0,0,1.]]); sz=(H,W)
    if (Rb.T@(ta-tb))[0]>0: a,b=b,a; Ra,Rb=Rb,Ra; ta,tb=tb,ta; ia,ib=ib,ia
    R12=Rb.T@Ra; T=Rb.T@(ta-tb)
    R1,R2,P1,P2,Q,_,_=cv2.stereoRectify(K2,np.zeros(5),K2,np.zeros(5),sz,R12,T.reshape(3,1),flags=cv2.CALIB_ZERO_DISPARITY,alpha=1)
    m1=cv2.initUndistortRectifyMap(K2,np.zeros(5),R1,P1,sz,cv2.CV_32FC1); m2=cv2.initUndistortRectifyMap(K2,np.zeros(5),R2,P2,sz,cv2.CV_32FC1)
    ra=cv2.remap(ia,*m1,cv2.INTER_LINEAR); rb=cv2.remap(ib,*m2,cv2.INTER_LINEAR)
    ga=cv2.cvtColor(ra,cv2.COLOR_BGR2GRAY); gb=cv2.cvtColor(rb,cv2.COLOR_BGR2GRAY)
    pc=(c-ta)@Ra; pr=R1@pc; Zc=pr[2]; Bx=-P2[0,3]/P2[0,0]
    q=np.append(pr,1.); dp=(P1@q)[0]/(P1@q)[2]-(P2@q)[0]/(P2@q)[2]
    print(a[-8:-4],b[-8:-4],'rot' if rot else '','plane disp',round(dp,1),'Z',round(Zc,3),'Bx',round(Bx,3))
    if not 20<dp<520: print('  skip: disp',dp); continue
    done+=1; sel2.append((a,b,B,r,dp))
    # ガンマ持ち上げ（黒い面のため）
    cl=cv2.createCLAHE(3.0,(8,8)); ga2=cl.apply(ga); gb2=cl.apply(gb)
    mind=int(np.floor(dp-48)); nd=96
    sg=cv2.StereoSGBM_create(minDisparity=mind,numDisparities=nd,blockSize=5,P1=8*25,P2=32*25,disp12MaxDiff=2,uniquenessRatio=8,speckleWindowSize=60,speckleRange=2,mode=cv2.STEREO_SGBM_MODE_SGBM_3WAY)
    disp=sg.compute(ga2,gb2).astype(np.float32)/16
    valid=disp>mind+.5
    xyz=cv2.reprojectImageTo3D(disp,Q)
    pts=xyz[valid]; 
    Xc1=pts@R1  # R1^T x as row vec
    Xw=Xc1@Ra.T+ta
    hh=Xw@n+d
    cv2.imwrite(f'disp_{side}_{a[-8:-4]}_{b[-8:-4]}.png',cv2.applyColorMap(np.clip((disp-mind)/nd*255,0,255).astype(np.uint8),cv2.COLORMAP_JET))
    ok=(np.abs(hh)<.1)&(Xw[:,0]>x0)&(Xw[:,0]<x1)&(Xw[:,1]>y0)&(Xw[:,1]<y1)
    Xw=Xw[ok]; hh=hh[ok]
    # 面の内側(視差で有効 / 面の範囲)の割合
    ci=((Xw[:,0]-x0)/res).astype(int); ri=((y1-Xw[:,1])/res).astype(int)
    idc=ri*gw+ci; o=np.argsort(idc); idc=idc[o]; hs=hh[o]
    u,st=np.unique(idc,return_index=True)
    med=np.array([np.median(s) for s in np.split(hs,st[1:])])
    M=np.full(gw*gh,np.nan,np.float32); M[u]=med*1000
    maps.append(M.reshape(gh,gw)); print(' valid pts',ok.sum())
pickle.dump(dict(maps=maps,sel=sel2,x0=x0,y1=y1,res=res),open(f'sgbm_{side}.pkl','wb'))

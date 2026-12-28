from com import *
from PIL import Image,ImageDraw,ImageFont
Z,cur,img=pickle.load(open('w/v2.pkl','rb'));o=Rec('スピーカー');v=np.load('w/veil.npz');C,n,ex,ey,hole=v['C'],v['n'],v['ex'],v['ey'],v['hole'];pos,idx,uv,_,tex=o.G
nm=lambda a:np.clip((a-np.percentile(a,1))/(np.percentile(a,99)-np.percentile(a,1))*255,0,255).astype(np.uint8)
A=[cv2.cvtColor(cv2.resize(nm(img[k]),(480,480)),cv2.COLOR_GRAY2BGR) for k in(2,-23)]
# 断面
q=(pos-C)@np.stack([ex,ey,n],1)*1000;cv=np.full((480,960,3),255,np.uint8);T=lambda x,z:(int(480+x*8),int(110-z*8))
for z in(0,-10,-20): cv2.line(cv,T(-56,z),T(56,z),(225,225,225),1)
for f,hf in zip(idx,hole):
    P=q[f]
    if P[:,1].min()>0 or P[:,1].max()<0 or np.abs(P[:,0]).max()>56 or P[:,2].min()<-34: continue
    pts=[]
    for a in range(3):
        p,r=P[a],P[(a+1)%3]
        if (p[1]<0)!=(r[1]<0): t=p[1]/(p[1]-r[1]);pts.append(p+t*(r-p))
    if len(pts)==2: cv2.line(cv,T(pts[0][0],pts[0][2]),T(pts[1][0],pts[1][2]),(30,110,230) if hf else (150,80,20),3,cv2.LINE_AA)
B=dict(zip(Z.round(3),range(len(Z))))
for r,(x0,x1) in zip(cur['網'],((0,12),(15,30),(30,45))):
    for k,c in(('網',(30,110,230)),('奥',(150,80,20))): z=Z[int(np.argmax(cur[k][r]))]*1000;cv2.circle(cv,T((x0+x1)/2,z),8,c,-1,cv2.LINE_AA);cv2.circle(cv,T((x0+x1)/2,z),8,(0,0,0),1,cv2.LINE_AA)
# 斜めから：写真と模型
row=[]
b=[(abs((o.t[i]-C)@n/np.linalg.norm(o.t[i]-C)-c0)+np.linalg.norm(o.t[i]-C)*.6+(0 if s0*((o.t[i]-C)@ex)>0 else 9),i) for c0,s0 in((.8,1),) for i in range(len(o.P))];used=[]
for c0,s0 in((.85,1),(.8,-1)):
    i=min(range(len(o.P)),key=lambda i:abs((o.t[i]-C)@n/np.linalg.norm(o.t[i]-C)-c0)+np.linalg.norm(o.t[i]-C)*.8+(0 if s0*((o.t[i]-C)@ex)>0 else 9));im=cv2.imread(o.D+o.P[i][0]);k=im.shape[1]/W;K=[o.K[0]*k,o.K[1]*k,(o.K[2]+.5)*k-.5,(o.K[3]+.5)*k-.5,o.K[4],o.K[5]]
    r,cov,_=render(pos,idx,uv,None,tex,o.R[i],o.t[i],K,im.shape[1],im.shape[0]);u,w_,z=o.proj(C,i);h=int(.062*K[0]/z);u,w_=int(u*k),int(w_*k);r=r.clip(0,255).astype(np.uint8);r[~cov]=(255,200,255)
    for a in(im,r): a=cv2.copyMakeBorder(a,h,h,h,h,cv2.BORDER_REPLICATE)[w_:w_+2*h,u:u+2*h];row.append(cv2.resize(cv2.convertScaleAbs(a,alpha=1.6,beta=10),(480,480),interpolation=3))
im=Image.fromarray(np.vstack([np.hstack(A+[cv]),np.hstack(row)])[...,::-1]);d=ImageDraw.Draw(im);F=ImageFont.truetype('/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc',24)
for x,y,s in((8,6,'写真を網の深さ(+2mm)で重ねる'),(488,6,'奥の深さ(-23mm)で重ねる'),(968,6,'モデルの断面(線)と写真だけの測定(丸)'),(970,60,'橙=網'),(970,420,'青=ユニット（約25mm奥）'),(8,486,'写真'),(488,486,'モデル'),(968,486,'写真'),(1448,486,'モデル')): b=d.textbbox((x,y),s,font=F);d.rectangle((b[0]-5,b[1]-3,b[2]+5,b[3]+3),fill='white');d.text((x,y),s,font=F,fill='black')
im.save('網とユニットの分離.jpg',quality=90)

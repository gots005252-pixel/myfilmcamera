from lib import *
from PIL import Image,ImageDraw,ImageFont
import glob
O='/home/claude/q6S';nm,R,t,K=load(O);ax,pos=box(O);rows=[]
fp=[f for f in glob.glob('/usr/share/fonts/**/*',recursive=True) if 'CJK' in f and f.endswith(('ttc','otf'))];ft=ImageFont.truetype(sorted(fp)[0],26)
for (i,j,s,fl) in ((1,1,'天板',0),(2,0,'裏面',1)):
    F=face(ax,pos,i,j);D,W=stack(F,nm,R,t,K);Da,Wa,sh=align(D,W,list(D));a,w=fuse(Da,Wa,list(D));k=max(D,key=lambda q:W[q].sum());im=image(nm[k]);u,v,_=proj(F[0],R[k],t[k],K);z=im.shape[1]/1280;I=cv2.remap(im,((u+.5)*z-.5).astype(np.float32),((v+.5)*z-.5).astype(np.float32),cv2.INTER_CUBIC).clip(0,1)**.45;lo,hi=np.percentile(I,[1,99]);p=[np.clip((I-lo)/(hi-lo),0,1),np.clip(.5+a/5,0,1)];p=[(q*255).astype(np.uint8)[::-1] for q in p]
    if fl: p=[q[:,::-1] for q in p]
    p=[cv2.resize(q,(700,int(q.shape[0]*700/q.shape[1])),interpolation=cv2.INTER_AREA) for q in p];r=Image.fromarray(np.hstack([p[0],np.full((p[0].shape[0],10),255,np.uint8),p[1]]));d=ImageDraw.Draw(r)
    for x,l in((8,s+'：1 枚の写真'),(718,s+'：映り込みを除き %d 枚を重ねた'%len(D))): b=d.textbbox((x,8),l,font=ft);d.rectangle((b[0]-5,b[1]-3,b[2]+5,b[3]+3),fill=255);d.text((x,8),l,font=ft,fill=0)
    rows.append(np.array(r))
cv2.imwrite('/home/claude/傷の地図.png',np.vstack([rows[0],np.full((10,1410),255,np.uint8),rows[1]]))

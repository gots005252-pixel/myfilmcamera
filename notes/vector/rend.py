# 部品の三角形を写真と同じ位置から描く（奥から順に塗る）
import numpy as np,cv2
from PIL import Image,ImageDraw,ImageFont
nz=lambda a:a/(np.linalg.norm(a,axis=-1,keepdims=True)+1e-12)
def draw(vw,k,parts,ss=2,bg=(245,244,242),R=None,t=None,color=True,edge=True):
    T,C,ID=[],[],[];tk=vw.t[k]
    for i,(n,V,F,N,c) in enumerate(parts):
        P=V[F];nn=nz(np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]));m=P.mean(1)
        if N is not None: nn=nz(N[F].mean(1))
        d=nz(tk-m);nn=nn*np.sign((nn*d).sum(1))[:,None];L=nz(np.array([.35,.9,.25]));s=.45+.45*np.clip(nn@L,0,1)+.22*(nn*d).sum(1);C.append(np.clip((np.array(c)**.75*1.15)*s[:,None]*255,0,255)[:,::-1]);T.append(P);ID+=[i]*len(F)
    T,C,ID=np.concatenate(T),np.concatenate(C),np.array(ID);u,v,z=vw.proj(T.reshape(-1,3),k);z=z.reshape(-1,3);uv=np.stack([u,v],1).reshape(-1,3,2);ok=(z>.02).all(1)&(np.abs(uv-600)<3000).all((1,2));T,C,ID,uv,z=T[ok],C[ok],ID[ok],uv[ok],z[ok];q=np.round(uv*ss*16).astype(np.int32);im=np.full((vw.H*ss,vw.W*ss,3),bg,np.uint8);idm=np.full(im.shape[:2],0,np.int32)
    IDX=[next(i for i,p in enumerate(parts) if p[0]==('松葉の棚1' if '葉先' in n else n))+1 if '葉先' in n else k_+1 for k_,(n,*_) in enumerate(parts)]
    leaf=[p[0].startswith('松葉') or '葉先' in p[0] for p in parts];IDX=[999 if l else (998 if p[0].startswith("鉢") else i) for i,l,p in zip(IDX,leaf,parts)]
    for j in np.argsort(-z.mean(1)): cv2.fillConvexPoly(im,q[j],C[j].tolist(),cv2.LINE_8,4);cv2.fillConvexPoly(idm,q[j],IDX[ID[j]],cv2.LINE_8,4)
    if edge:
        e=np.zeros(idm.shape,np.uint8);e[:,1:]|=(idm[:,1:]!=idm[:,:-1]);e[1:]|=(idm[1:]!=idm[:-1]);im[cv2.dilate(e,np.ones((2,2)))>0]=(40,40,40)
    return cv2.resize(im,(vw.W,vw.H),interpolation=cv2.INTER_AREA)
def sheet(rows,cols_t,rows_t,fn,w=620,font=26): # 日本語の見出しつきの表
    import glob;f=[p for p in glob.glob('/usr/share/fonts/**/*',recursive=True) if 'CJK' in p and ('Regular' in p or 'Medium' in p)];F=ImageFont.truetype(sorted(f)[0],font);h=[int(r[0].shape[0]*w/r[0].shape[1]) for r in rows];g=8;lm=44;Wd=lm+len(cols_t)*(w+g);H=56+sum(h)+g*len(h);I=Image.new('RGB',(Wd,H),(255,255,255));d=ImageDraw.Draw(I)
    for i,t in enumerate(cols_t): d.text((lm+i*(w+g)+6,10),t,font=F,fill=(20,20,20))
    y=56
    for r,hh,rt in zip(rows,h,rows_t):
        for i,a in enumerate(r): I.paste(Image.fromarray(cv2.cvtColor(cv2.resize(a,(w,hh),interpolation=cv2.INTER_AREA),cv2.COLOR_BGR2RGB)),(lm+i*(w+g),y))
        t=Image.new('RGB',(hh,lm),(255,255,255));ImageDraw.Draw(t).text((hh//2-len(rt)*font//2,2),rt,font=F,fill=(20,20,20));I.paste(t.rotate(90,expand=True),(0,y));y+=hh+g
    I.save(fn,quality=90)

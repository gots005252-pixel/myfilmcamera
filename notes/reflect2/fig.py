exec(open('/home/claude/refl/syn.py').read().split("names={1:")[0])
from PIL import Image,ImageDraw,ImageFont
F_=lambda s:ImageFont.truetype('/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc',s)
def lab(a,T,p,s=22):
    im=Image.fromarray(a);d=ImageDraw.Draw(im)
    for x,y,t in T: b=d.textbbox((x,y),t,font=F_(s));d.rectangle((b[0]-5,b[1]-3,b[2]+5,b[3]+3),fill='white');d.text((x,y),t,font=F_(s),fill='black')
    im.save(p,quality=88);print(im.size)
i=max(V,key=lambda i:min((A[i]['id']==1).mean(),.06)+3*min((A[i]['id']==3).mean(),.02)+2*min((A[i]['id']==2).mean(),.02)+.25*min(.4,float(A[i]['S'][(A[i]['id']==1)&(A[i]['N'][...,1]>.9)].mean() if ((A[i]['id']==1)&(A[i]['N'][...,1]>.9)).sum()>800 else 0)));print('写真',i)
De=np.zeros((540,960,3),np.float32);Se=De.copy();Dt_=De.copy();St_=De.copy();mk=np.zeros((540,960),bool)
for o in(1,2,3):
    m=A[i]['id']==o;X,N=A[i]['X'][m],A[i]['N'][m];I,W,cs,r,Dt,St=collect(X,N,o,1.);s=rng.choice(len(X),min(3000,len(X)),False);bn,bw=basis(r[:,s])
    if o==2: T_,E,_=fit_metal(I[:,s],W[:,s],bn,bw);D=np.zeros((len(X),3))
    else:
        _,E,_,_=fit_gloss(I[:,s],W[:,s],cs[:,s],bn,bw);n2,w2=basis(r);R_=I-(fres(cs)/.04)[...,None]*look(E,n2,w2);D=np.stack([wmed(R_[...,c],W) for c in range(3)],-1).clip(0)
    De[m]=D;Se[m]=np.clip((ph[i][m]/255.)**2.2/EX-D,0,None);Dt_[m]=A[i]['D'][m];St_[m]=A[i]['S'][m];mk|=m
v=lambda a,m=True:np.where((mk|(not m))[...,None],(sr(a*2.2)*255),(235,235,235)).astype(np.uint8);y,x=np.nonzero(mk);b=slice(max(y.min()-15,0),y.max()+15),slice(max(x.min()-15,0),x.max()+15);im=[v((ph[i]/255.)**2.2/EX,False),v(De),v(Dt_),v(Se),v(St_)];im=np.hstack([q[b] for q in im]);h=int(im.shape[0]*2000/im.shape[1]);im=cv2.resize(im,(2000,h),interpolation=cv2.INTER_AREA);lab(im,[(400*k+6,6,t) for k,t in enumerate(['写真（合成）','分離：面の色','正解：面の色','分離：反射した光','正解：反射した光'])],'反射の分離_合成.jpg')
def real(n,wd,rot=False,crop=None):
    d=pickle.load(open('refl/%s.pkl'%n,'rb'));sh=d['sh'];cnt=(d['W']>0).mean(1);vv=np.nonzero(cnt>.6*cnt.max())[0];br=np.array([np.median(d['I'][q][d['W'][q]>0]) for q in vv]);vv=vv[np.argsort(br)][[int(.1*len(vv)),int(.9*len(vv))]];g=.85/np.quantile(sr(d['med'][d['good']]),.98)
    def f(a,m):
        q=(np.where(m.reshape(sh)[...,None],sr(a.reshape(*sh,3).astype(np.float32))*g,.75).clip(0,1)*255).astype(np.uint8);q=q if crop is None else q[:,crop];return cv2.resize(q,(wd,int(wd*q.shape[0]/q.shape[1])),interpolation=cv2.INTER_AREA)
    D=d['D']*np.median(d['med'][d['good']])/np.median(d['D'][d['good']]) if d['metal'] else d['D'];S=[(d['Lk'][q]*(d['D'] if d['metal'] else d['F'][q][:,None])).astype(np.float32) for q in vv];return np.hstack([f(d['I'][vv[0]],d['W'][vv[0]]>0),f(d['I'][vv[1]],d['W'][vv[1]]>0),f(S[1],d['W'][vv[1]]>0),f(d['med'],d['good']),f(D,d['good'])])
rows=[real('スピーカー上面',400)[:330],real('手すり前',400),real('手すり横',400),real('マグ',400,crop=slice(250,420))];H=[q.shape[0] for q in rows];ys=np.cumsum([0]+H[:-1]);T=[(400*k+6,6,t) for k,t in enumerate(['写真（暗く写る向き）','写真（明るく写る向き）','計算した反射した光','従来：写真の中央値','分離：面の色'])]+[(6,int(ys[j]+H[j]-34),t) for j,t in enumerate(['スピーカー上面','水道の手すり（手前）','水道の手すり（横）','マグ'])];lab(np.vstack(rows),T,'反射の分離_実物.jpg')

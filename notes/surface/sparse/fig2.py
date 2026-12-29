import sys
s=open('/home/claude/syn/run7.py').read();sys.argv=['x','0','0','7,1'];exec(s[:s.index("for i in map(int")])
from PIL import Image,ImageDraw,ImageFont;import glob
fp=sorted(f for f in glob.glob('/usr/share/fonts/**/*',recursive=True) if 'CJK' in f and f.endswith(('ttc','otf')))[0];ft=lambda s:ImageFont.truetype(fp,s);cam=24;rows=[]
def draw(X,N,col,cr,sz=430):
    u,v,z=vw.proj(X,cam);V=vw.t[cam]-X;k=(V*N).sum(1)/np.linalg.norm(V,axis=1)>.05;u,v,z,c=u[k],v[k],z[k],col[k];s=sz/(cr[1]-cr[0]);im=np.full((sz,sz,3),255,np.uint8)
    for i in np.argsort(-z): cv2.circle(im,(int((u[i]-cr[0])*s),int((v[i]-cr[2])*s)),max(2,int(.0014*vw.f/z[i]*s)),tuple(int(a) for a in c[i]),-1,cv2.LINE_AA)
    return im
heat=lambda e:cv2.applyColorMap((np.clip(e/3,0,1)*255).astype(np.uint8).reshape(-1,1),cv2.COLORMAP_TURBO)[:,0]
for i in(1,7):
    q=pickle.load(open('/home/claude/syn2/res8_%d_0.pkl'%i,'rb'));f=np.load('/home/claude/syn2/fin9_%d.npz'%i);X0,N0,H=S[i];tr=truth(i);u,v,_=vw.proj(X0,cam);cu,cv_=(u.min()+u.max())/2,(v.min()+v.max())/2;r=max(u.max()-u.min(),v.max()-v.min())/2+12;cr=(cu-r,cu+r,cv_-r,cv_+r);im=cv2.imread(sorted(glob.glob('/home/claude/syn2/in/*.png'))[cam]);im=cv2.copyMakeBorder(im,300,300,300,300,cv2.BORDER_CONSTANT,value=(255,255,255))[int(cr[2])+300:int(cr[3])+300,int(cr[0])+300:int(cr[1])+300]
    N=f['N'];sh=(.45+.55*np.clip(N@np.array([.3,.8,.5]),0,1))[:,None];c=np.tile(np.array([215,205,190.]),(len(N),1));h,st,el=q['h'],q['st'],q['el'];c[(h>.0004)]=(60,120,240);c[(h<-.0004)]=(230,140,50);c[(el>=0)&(np.abs(h)<=.0004)]=(150,200,150)
    rows.append(np.hstack([cv2.resize(im,(430,430)),draw(q['pw'][0],N0,heat(err(q['pw'][0],tr)),cr),draw(f['X'],N,heat(err(f['X'],tr)),cr),draw(f['X'],N,c*sh,cr)]))
im=np.vstack(rows);im=cv2.copyMakeBorder(im,56,70,0,0,cv2.BORDER_CONSTANT,value=(255,255,255));im=Image.fromarray(im[...,::-1]);d=ImageDraw.Draw(im)
for k,s in enumerate(('写真（合成）','今の方式：正解との差','今回：正解との差','土台と見つけた要素')): d.text((k*430+12,12),s,font=ft(28),fill=0)
y=im.size[1]-52
for x in range(500): c=heat(np.array([x/500*3]))[0];d.line((440+x,y,440+x,y+18),fill=tuple(int(a) for a in c[::-1]))
for v in range(4): d.text((432+v*165,y+18),'%d'%v+('mm 以上' if v==3 else ' mm'),font=ft(20),fill=0)
for k,(c,s) in enumerate((((240,120,60),'出っ張り'),((50,140,230),'へこみ'),((150,200,150),'高さを決めなかった候補'))): x=1140+(0,150,280)[k];d.rectangle((x,y,x+18,y+18),fill=c);d.text((x+24,y-6),s,font=ft(20),fill=0)
im.save('/home/claude/土台と要素の比較.png')

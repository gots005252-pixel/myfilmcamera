from ev import *
from PIL import Image,ImageDraw,ImageFont;import glob
q=np.load('realf_スピーカー.npz');XA,NA=q['XA'],q['NA'];from scipy.spatial import cKDTree as KT;t=KT(XA)
def fl(Y): d,j=t.query(Y);return np.abs(((Y-XA[j])*NA[j]).sum(1))*1e3,j
print('スピーカーの平らな面：箱（輪郭で決めた面、寸法は実物と 2 mm 以内）との差')
for n,k in(('点ごと','XP'),('連続面','XS'),('連続面＋起伏','X')):
    e,j=fl(q[k]);top=NA[j][:,1]>.97;h=np.abs(NA[j][:,1])<.1;yaw=np.arctan2(NA[j][:,2],NA[j][:,0]);v=q['g'];a=[('天板',top&v)]
    b=np.round(np.degrees(np.angle(np.exp(1j*(yaw-np.median(yaw[h]))))/90)).astype(int)
    print('  ',n,'天板 中央 %.2f 9割 %.2f mm'%(np.median(e[top&v]),np.percentile(e[top&v],90)),[ '横%d 中央 %.2f'%(s,np.median(e[h&v&(b==s)])) for s in(-1,0,1,2) if (h&v&(b==s)).sum()>200])
fp=sorted(f for f in glob.glob('/usr/share/fonts/**/*',recursive=True) if 'CJK' in f and f.endswith(('ttc','otf')))[0];ft=lambda s:ImageFont.truetype(fp,s)
vw=views();cam=25;W=1.0
def draw(X,N,col,sz=430,crop=None):
    u,v,z=vw.proj(X,cam);V=vw.t[cam]-X;f=(V*N).sum(1)/np.linalg.norm(V,axis=1);k=f>.05;u,v,z,c=u[k],v[k],z[k],col[k]
    x0,x1,y0,y1=crop;s=sz/max(x1-x0,y1-y0);im=np.full((sz,sz,3),255,np.uint8)
    for i in np.argsort(-z): cv2.circle(im,(int((u[i]-x0)*s),int((v[i]-y0)*s)),max(2,int(.00175*690/z[i]*s)),tuple(int(a) for a in c[i]),-1,cv2.LINE_AA)
    return im
def heat(e): return cv2.applyColorMap((np.clip(e/3,0,1)*255).astype(np.uint8).reshape(-1,1),cv2.COLORMAP_TURBO)[:,0]
from model2 import *;S={}
for i in(1,2,3,7): X,N=sample(T['V%d'%i],T['T%d'%i],.0025,np.random.default_rng(0));S[i]=(X+N*wobble(X,.0025,i)[:,None],N)
scene=np.concatenate([S[i][0] for i in S]);rows=[]
rng=np.random.default_rng(5);pal=cv2.cvtColor(np.stack([rng.permutation(180)[:180],np.full(180,120),np.full(180,235)],1).astype(np.uint8)[None],cv2.COLOR_HSV2BGR)[0]
for i in(1,3,7):
    cam=3 if i==3 else 25
    X,N=S[i];tr=truth(i);h=points(vw,X,normals(X,N,24),scene,.0025,range(44))[1];f=np.load('fin_%d_0.npz'%i);u,v,_=vw.proj(X,cam);m=12;cu,cv_=(u.min()+u.max())/2,(v.min()+v.max())/2;r=max(u.max()-u.min(),v.max()-v.min())/2+m;cr=(cu-r,cu+r,cv_-r,cv_+r);im=cv2.imread('in/%02d.png'%cam);im=cv2.copyMakeBorder(im,200,200,200,200,cv2.BORDER_CONSTANT,value=(255,255,255))[int(cr[2])+200:int(cr[3])+200,int(cr[0])+200:int(cr[1])+200]
    # 面ごとの色に、向きの陰影をつける
    sh=(.55+.45*np.clip(f['N']@np.array([.3,.8,.5])/.99,0,1))[:,None];rows.append(np.hstack([cv2.resize(im,(430,430)),draw(h[0],N,heat(err(h[0],tr)),crop=cr),draw(f['X'],f['N'],heat(err(f['X'],tr)),crop=cr),draw(f['X'],f['N'],pal[f['lab']%180]*sh,crop=cr)]))
im=np.vstack(rows);im=cv2.copyMakeBorder(im,56,70,0,0,cv2.BORDER_CONSTANT,value=(255,255,255));im=Image.fromarray(im[...,::-1]);d=ImageDraw.Draw(im)
for k,s in enumerate(('写真（合成）','点ごと：正解との差','連続面：正解との差','連続面の組み合わせ')): d.text((k*430+12,12),s,font=ft(28),fill=0)
y=im.size[1]-52
for x in range(600): c=heat(np.array([x/600*3]))[0];d.line((440+x,y,440+x,y+18),fill=tuple(int(a) for a in c[::-1]))
for v in range(4): d.text((432+v*200,y+18),'%d'%v+('mm 以上' if v==3 else ' mm'),font=ft(20),fill=0)
im.save('/home/claude/連続面の比較.png')

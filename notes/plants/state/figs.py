# 図：写真（合わせに未使用）｜前の方式（まっすぐ・長さ一様）｜今回（つながり固定・房ごとの状態）。figs.py <tag> <harness> <写真番号,…> <old.npz> <new.npz>。先に twig.py を両方の房で動かす（twig_<tag>_old/new.pkl）
src=open('figp.py').read();import sys;a_=sys.argv;tag=a_[1]
from fit1 import *;import fit3,fitr;from infer import resamp
z=pickle.load(open('pad_%s.pkl'%tag,'rb'));sys.path.insert(0,'/home/claude/r6/tools/scan3d');import backtest as bt
pos,idx,uv,col,tex=bt.load_glb(a_[2]+'/textured.glb');low=(pos[idx][:,:,1]<z['YR2']+.004).all(1);Kd=z['Kd'];R,t=z['R'],z['t'];BGc=np.array([.80,.82,.82],np.float32);bc=np.median(np.concatenate([z['im'][i][z['CLS'][i]==1][::50] for i in range(0,len(R),6)]),0)/255
KM=np.array([[Kd[0],0,Kd[2]],[0,Kd[1],Kd[3]],[0,0,1.]]);dist=np.array([Kd[4],Kd[5],0,0.])
def seg(f): # 線分・色・太さ
    g=np.load(f);th=.25
    if 'S' in g: # 根元から先まで 5 区間の先細りの曲線
        n,m=g['D'].shape[:2];r=(g['T'][:,None]+g['A'][:,None]*((np.arange(m)+.5)/m-.5)[None,:,None]);u=np.linspace(0,1,6);X=np.stack([np.stack([r+(g['D']+q*g['S'])*v+g['H']*v*(v-1) for v in u],2) for q in(1,-1)],2)
        A,B=X[...,:-1,:].reshape(-1,3),X[...,1:,:].reshape(-1,3);w=(u[:-1]+u[1:])/2;C=(g['C'][:,:,None,None]*np.exp(g['E'][:,None,None,None]*w[:,None])*np.ones((1,1,2,1,1))).reshape(-1,3).clip(.005,1.2);O=np.repeat(g['O'].reshape(-1),10);rn=np.tile([.00032,.00032,.0003,.00025,.00012],n*m*2)
    else: T,D=g['T'],g['D'];r=np.repeat(T,D.shape[1],0);D=D.reshape(-1,3);A,B,C,O=r+D*.04,r+D,g['C'].reshape(-1,3),g['O'].reshape(-1);rn=np.full(len(A),.00028)
    k=O>th;return A[k],B[k],C[k],np.maximum(O[k],.9),rn[k]
def shot(i,x0,y0,W,H,f,tw):
    K=[Kd[0],Kd[1],Kd[2]-x0,Kd[3]-y0];m,cv_,zb=bt.render(pos,idx[low],uv,col,tex,R[i],t[i],K+[0,0],W,H);im=np.where(cv_[...,None],m/255.,BGc).astype(np.float32);zb=np.where(cv_,zb,9.).astype(np.float32);S=[]
    for b in pickle.load(open(tw,'rb'))['TR']: q=resamp(b['P'],max(.0004,.3*np.median(b['r'])));r=np.interp(np.linspace(0,1,len(q)),np.linspace(0,1,len(b['r'])),b['r']);p=(q-t[i])@R[i];S+=[(p_[2],K[0]*p_[0]/p_[2]+K[2],K[1]*p_[1]/p_[2]+K[3],K[0]*r_/p_[2]) for p_,r_ in zip(p,r)]
    for d,u,v,r in sorted(S,key=lambda a:-a[0]):
        x=slice(max(int(u-r-1),0),min(int(u+r+2),W));y=slice(max(int(v-r-1),0),min(int(v+r+2),H))
        if x.start>=x.stop or y.start>=y.stop: continue
        yy,xx=np.mgrid[y,x];e=((xx-u)**2+(yy-v)**2)/(r*r+.2);g_=(e<=1)&(d<zb[y,x]);sh=(.75+.5*np.sqrt(np.clip(1-e,0,1))*np.clip(.6-.5*(yy-v)/(r+.5)-.2*(xx-u)/(r+.5),0,1.2));im[y,x][g_]=(sh[...,None]*bc)[g_];zb[y,x][g_]=d
    A,B,C,O,rn=seg(f);out=np.zeros((H,W,3),np.float32);q=np.zeros((1,3));fitr.one(A,B,C,O,R[i],t[i],np.array(K,float),0,0,out,im,zb,zb,q,q,q,q[0],out,False,rn);return out
from PIL import Image,ImageDraw,ImageFont;import glob
rows=[]
for s in a_[3].split(';'): # 写真番号[,拡大する範囲 x0,y0,x1,y1（割合）]
    q=s.split(',');i=int(q[0]);T=np.load(a_[5])['T'];u=(T-t[i])@R[i];u=np.c_[Kd[0]*u[:,0]/u[:,2]+Kd[2],Kd[1]*u[:,1]/u[:,2]+Kd[3]];x0,y0=np.maximum(u.min(0)-40,0).astype(int);x1,y1=np.minimum(u.max(0)+40,[1920,1080]).astype(int)
    if len(q)>1: f=[float(v) for v in q[1:]];W,H=x1-x0,y1-y0;x0,y0,x1,y1=int(x0+f[0]*W),int(y0+f[1]*H),int(x0+f[2]*W),int(y0+f[3]*H)
    W,H=x1-x0,y1-y0;ph=cv2.undistort(cv2.imread(z['D']+'/'+z['nm'][i]),KM,dist)[y0:y1,x0:x1]/255.;r=[ph,shot(i,x0,y0,W,H,a_[4],'twig_%s_old.pkl'%tag),shot(i,x0,y0,W,H,a_[5],'twig_%s_new.pkl'%tag)];f=640/W
    rows.append(np.hstack([cv2.copyMakeBorder(cv2.resize(np.clip(a*1.4,0,1).astype(np.float32),(640,int(H*f)),interpolation=cv2.INTER_CUBIC),0,8,4,4,cv2.BORDER_CONSTANT,value=(1,1,1)) for a in r]))
im=Image.fromarray((np.vstack(rows)*255).clip(0,255).astype(np.uint8)[:,:,::-1]);o=Image.new('RGB',(im.width,im.height+54),'white');o.paste(im,(0,54));ft=ImageFont.truetype(glob.glob('/usr/share/fonts/**/*CJK*',recursive=True)[0],30);d=ImageDraw.Draw(o)
for k,n in enumerate(('写真（合わせに未使用）','前の方式','今回')): d.text((12+648*k,6),n,font=ft,fill='black')
o.save('figs_%s.jpg'%tag,quality=90)

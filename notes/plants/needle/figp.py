# 図：写真（合わせに使っていない 1 枚）｜今のアプリの模型｜今回（松葉 1 本ずつ＋枝）｜枝ごとの色分け。figp.py <tag> <harness>
from fit1 import *;import struct,json;from infer import resamp
tag,O_=sys.argv[1:3];z=pickle.load(open('pad_%s.pkl'%tag,'rb'));g=np.load('g_%s.npz'%tag);w=pickle.load(open('twig_%s.pkl'%tag,'rb'));TR=w['TR'];lab=w['lab'];ok=g['O'].mean(1)>.3;T,D,C,O=[g[k][ok] for k in 'TDCO'];NK=D.shape[1]
def root(i):
    while TR[i]['pa']>0: i=TR[i]['pa']
    return i
sys.path.insert(0,'/home/claude/r6/tools/scan3d');import backtest as bt
pos,idx,uv,col,tex=bt.load_glb(O_+'/textured.glb');low=(pos[idx][:,:,1]<z['YR2']+.004).all(1);Kd=z['Kd']
R,t=z['R'],z['t'];N=len(R);BGc=np.array([.80,.82,.82],np.float32)
# 幹の色：枝の色の画素の中央
bc=np.median(np.concatenate([z['im'][i][z['CLS'][i]==1][::50] for i in range(0,N,6)]),0)/255
HS=np.array([(k*.381966)%1 for k in range(lab.max()+1)]);PC=np.array([cv2.cvtColor(np.uint8([[[int(h*179),190,235]]]),cv2.COLOR_HSV2BGR)[0,0]/255. for h in HS])
def shot(i,x0,y0,W,H,mode):
    K=[Kd[0],Kd[1],Kd[2]-x0,Kd[3]-y0]
    m,cv_,zb=bt.render(pos,idx if mode=='app' else idx[low],uv,col,tex,R[i],t[i],K+[0,0],W,H);im=np.where(cv_[...,None],m/255.,BGc).astype(np.float32)
    if mode=='app': return im
    zb=np.where(cv_,zb,9.).astype(np.float32);S=[]
    for k,b in enumerate(TR):
        q=resamp(b['P'],max(.0004,.3*np.median(b['r'])));r=np.interp(np.linspace(0,1,len(q)),np.linspace(0,1,len(b['r'])),b['r']);c=bc if b['pa']<0 or mode=='real' else PC[lab[TR_first(k)]]*.75;p=(q-t[i])@R[i];S+=[(p_[2],K[0]*p_[0]/p_[2]+K[2],K[1]*p_[1]/p_[2]+K[3],K[0]*r_/p_[2],c) for p_,r_ in zip(p,r)]
    for d,u,v,r,c in sorted(S,key=lambda a:-a[0]):
        x=slice(max(int(u-r-1),0),min(int(u+r+2),W));y=slice(max(int(v-r-1),0),min(int(v+r+2),H))
        if x.start>=x.stop or y.start>=y.stop: continue
        yy,xx=np.mgrid[y,x];e=((xx-u)**2+(yy-v)**2)/(r*r+.2);g_=(e<=1)&(d<zb[y,x]);sh=(.75+.5*np.sqrt(np.clip(1-e,0,1))*np.clip(.6-.5*(yy-v)/(r+.5)-.2*(xx-u)/(r+.5),0,1.2));im[y,x][g_]=(sh[...,None]*c)[g_];zb[y,x][g_]=d
    A=np.repeat(T,NK,0)+D.reshape(-1,3)*.04;B=np.repeat(T,NK,0)+D.reshape(-1,3);o=O.reshape(-1);kp=o>.2;Cc=C.reshape(-1,3) if mode=='real' else np.repeat(PC[lab],NK,0)*(.35+2.2*C.reshape(-1,3).mean(1)[:,None]).clip(.4,1.15)
    out=np.zeros((H,W,3),np.float32);q=np.zeros((1,3));one(A[kp],B[kp],Cc[kp],np.maximum(o[kp],.9),R[i],t[i],np.array(K,float),0,0,out,im,zb,zb,q,q,q,q[0],out,False,RN);return out
def TR_first(k):
    while TR[k]['pa']>0: k=TR[k]['pa']
    return TRL[k]
TRL={}
OWN={j:k for k,b in enumerate(TR) for j in b['tuft']}
for j,k in OWN.items(): TRL.setdefault(root(k),j)
rows=[]
for i in [int(a) for a in sys.argv[3].split(',')]:
    u=(T-t[i])@R[i];u=np.c_[Kd[0]*u[:,0]/u[:,2]+Kd[2],Kd[1]*u[:,1]/u[:,2]+Kd[3]];p=(np.array([z['BC'][0],z['fl'],z['BC'][2]])-t[i])@R[i];v=np.array([Kd[0]*p[0]/p[2]+Kd[2],Kd[1]*p[1]/p[2]+Kd[3]]);u=np.r_[u,v[None]];a=u.min(0)-45;b=u.max(0)+45;x0,y0=np.maximum(a,0).astype(int);x1,y1=np.minimum(b,[1920,1080]).astype(int);W,H=x1-x0,y1-y0
    ph=cv2.imread(z['D']+'/'+z['nm'][i])[y0:y1,x0:x1]/255.;r=[ph]+[shot(i,x0,y0,W,H,m) for m in('app','real','pad')];s=620;h=560
    def fit_(a): f=min(s/W,h/H);a=cv2.resize(a.astype(np.float32),None,fx=f,fy=f,interpolation=cv2.INTER_AREA if f<1 else cv2.INTER_CUBIC);c=np.full((h,s,3),.95,np.float32);y=(h-a.shape[0])//2;x=(s-a.shape[1])//2;c[y:y+a.shape[0],x:x+a.shape[1]]=a;return c
    r=[np.clip(fit_(a)*1.35 if k<3 else fit_(a),0,1) for k,a in enumerate(r)];rows.append(np.vstack([np.hstack(r[:2]),np.hstack(r[2:])]) if len(sys.argv)>4 else np.hstack(r))
cv2.imwrite('fig_%s.jpg'%tag,(np.vstack(rows)*255).astype(np.uint8),[1,90])

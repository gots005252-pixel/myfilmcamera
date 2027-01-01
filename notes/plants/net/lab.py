# 学習の正解：写真の各画素が「どの房の葉か」を描き、房の根元・軸・長さを写真の座標で保存。写真は 1 画素 = PXM になるよう縮尺をそろえて切り出す。lab.py <場面>…
import numpy as np,cv2,json,sys,numba as nb
PXM=.00028;ST=4
if __name__=="__main__": src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."))
def crop(im,K,R,t,C,S): # 物の箱を、物の中心で 1 画素 = PXM の縮尺に
    c=(C-t)@R;s=c[2]/K[0]/PXM;cr=C+S/2*np.array([[a,b,e] for a in(-1,1) for b in(-1,1) for e in(-1,1)]);p=(cr-t)@R;u=np.c_[K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]];H,W=im.shape[:2]
    x0,y0=np.clip(u.min(0),0,[W-9,H-9]).astype(int);x1,y1=np.clip(u.max(0),9,[W,H]).astype(int);w,h=[int(round(a*s/32))*32 for a in(x1-x0,y1-y0)];sx,sy=w/(x1-x0),h/(y1-y0)
    k=np.array([K[0]*sx,K[1]*sy,(K[2]+.5-x0)*sx-.5,(K[3]+.5-y0)*sy-.5]);return cv2.resize(im[y0:y1,x0:x1],(w,h),interpolation=cv2.INTER_CUBIC if s>1 else cv2.INTER_AREA),k
def truth3(D): # 房：根元の中心・軸（葉の向きの平均）・長さ
    n=np.load(D+'/needles.npz');P,I=n['P'],n['I'];m=I.max()+1;c=np.bincount(I,minlength=m)[:,None];a=lambda v:np.stack([np.bincount(I,v[:,q],m) for q in range(3)],1)/c
    T=a(P[:,0]);e=P[:,4]-P[:,0];L=np.linalg.norm(e,axis=1);A=a(e/L[:,None]);A/=np.linalg.norm(A,axis=1)[:,None];return T,A,np.bincount(I,L,m)/c[:,0],I
if __name__=='__main__':
    for D in sys.argv[1:]:
        js=json.load(open(D+'/scan.json'));c=js['colorIntrinsics'];K=[c['fx'],c['fx'],c['cx'],c['cy']];C,S=np.array(js['box']['center']),js['box']['size'];tp=np.load(D+'/true_pose.npz');T,A,L,I=truth3(D);tr=np.load(D+'/truth.npz');V=[];F=[];G=[];o=0
        for k in tr.files:
            if k.endswith('|V'):
                v=tr[k];f=tr[k[:-1]+'T'].astype(np.int64);g=np.full(len(f),-1,np.int32)
                if k[0]=='葉': g=I[f[:,0]//13].astype(np.int32)
                V.append(v);F.append(f+o);G.append(g);o+=len(v)
        V,F,G=map(np.concatenate,(V,F,G));X=[];Y=[];KK=[];Vf=[]
        F2=F[G>=0];G2=G[G>=0]
        for i in range(len(tp['t'])):
            R,t=tp['R'][i],tp['t'][i];im,k=crop(cv2.imread(D+'/photos/%04d.jpg'%i),K,R,t,C,S);h,w=im.shape[:2];p=(V-t)@R;Z,ID=rast(p,F,*k,w,h);id_=np.where(ID>=0,G[ID],-1).astype(np.int32)
            n=np.bincount(id_[id_>=0],minlength=len(T));zz=(T-t)@R[:,2];q=(.0002*2*L*np.bincount(I,minlength=len(T)))*(k[0]/zz)**2;X.append(im);Y.append(id_[ST//2::ST,ST//2::ST].astype(np.int16));KK.append(k);Vf.append(n/q)
        o=np.empty(len(X),object);o[:]=X;y=np.empty(len(X),object);y[:]=Y;np.savez(D+'/lab.npz',X=o,Y=y,K=KK,Vf=Vf,T=T,A=A,L=L,R=tp['R'],t=tp['t']);print(D,im.shape,'見える割合',np.percentile(Vf,[10,25,50,75,90]).round(2),flush=True)

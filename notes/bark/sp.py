# アプリの細部の測り直し直前の形から、点ごと／土台＋要素／場所ごと を、撮影位置はアプリが求めた物で。正解（撮影位置で重ねる）で部分ごとに採点： sp.py <scan> <n0 出力> <app 出力> <拡大率>
import sys;sys.path[:0]=['/home/claude/syn','/home/claude/myfilmcamera/tools/scan3d']
from pick import *;from backtest import load_glb
D,O0,OA,sc=sys.argv[1],sys.argv[2],sys.argv[3],float(sys.argv[4]);T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')]
L=[l.split() for l in open(O0+'/poses.txt')];K=[float(x) for x in L[-1][1:]];L=L[:-1];ix=[int(p[0][-8:-4]) for p in L];R_=np.array([np.array(p[1:10],float).reshape(3,3) for p in L]);A=np.array([p[10:13] for p in L],float);B=tp['t'][ix];ma,mb=A.mean(0),B.mean(0);U,S,Vt=np.linalg.svd((B-mb).T@(A-ma));E=np.diag([1,1,np.sign(np.linalg.det(U@Vt))]);Q=U@E@Vt;s=(S*np.diag(E)).sum()/((A-ma)**2).sum();f=lambda X:s*(X-ma)@Q.T+mb
KM=np.array([[K[0],0,K[2]],[0,K[1],K[3]],[0,0,1]]);im=[cv2.undistort(cv2.imread(D+'/'+p[0]),KM,np.array([K[4],K[5],0,0.])) for p in L];vw=Views([cv2.GaussianBlur(cv2.cvtColor(a,cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for a in im],R_,A,K[0],K[2],K[3]);vw.fy=K[1];vw.lab=[cv2.cvtColor(a,cv2.COLOR_BGR2LAB).astype(np.float32) for a in im]
rng=np.random.default_rng(0);step=.0025*sc
def mesh(fn,st=step):
    g=load_glb(fn);V,F=g[0].astype(float),g[1];X,N=sample(V,F,st,np.random.default_rng(0));P=V[F];n=np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]);c=V.mean(0)
    if ((P.mean(1)-c)*n).sum()<0: N=-N
    return X,normals(X,N,16)
def dense(V,F,n): a=V[F];c=np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]);w=np.linalg.norm(c,axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None],c[k]/np.maximum(w[k],1e-15)[:,None]
TX,TN,TC=[],[],[]
for i,c in enumerate(cl): V,F=T[c+'|V'],T[c+'|T'];n=int(min(500000,60000+4e6*np.linalg.norm(np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]),axis=1).sum()/2));x,m=dense(V,F,n);TX.append(x);TN.append(m);TC+=[i]*n
TX,TN,TC=np.concatenate(TX),np.concatenate(TN),np.array(TC);tt=KT(TX)
# 正解の点が写真に見えるか（2 枚以上）
fx=float(open(D+'/scan.json').read().split('"fx": ')[1].split(',')[0]);tv=Views([np.zeros((720,1280),np.float32)]*len(ix),tp['R'][ix],tp['t'][ix],fx,639.5,359.5);seen=np.zeros(len(TX))
for k in range(0,len(ix),2): z=tv.zbuf(TX,k,.0011);u,v,d=tv.proj(TX,k);m=(d>.05)&(u>1)&(v>1)&(u<1278)&(v<718);seen+=m&(d<z[np.where(m,v,0).astype(int),np.where(m,u,0).astype(int)]+.0025)
vis=seen>=2
def rep(k,X,ex=''): # 点は細かく打ち直さず、点→正解（正確さ）と 正解→点（取りこぼし）
    Y=f(X);Y=Y[Y[:,1]>.004];d,j=tt.query(Y);d*=1e3;o='';print('  %-16s 正解との差 中央 %.2f 9割 %.2f mm 2mm以内 %.0f%%'%(k,np.median(d),np.percentile(d,90),100*(d<2).mean())+ex);print('       '+' '.join('%s %.2f/%.1f'%(c,np.median(d[TC[j]==i]),np.percentile(d[TC[j]==i],90)) for i,c in enumerate(cl) if (TC[j]==i).sum()>30));h=KT(Y).query(TX[vis])[0]*1e3;c_=TC[vis];print('       取りこぼし(見える正解から5mm超) '+' '.join('%s %.0f%%'%(c,100*(h[c_==i]>5).mean()) for i,c in enumerate(cl) if (c_==i).sum()>200),flush=True)
if __name__=='__main__':
    use=range(len(ix));X0,N0=mesh(O0+'/model.glb');R=((.006*sc,.0012*sc,.0015*sc,.05*sc),(.003*sc,.0009*sc,.0010*sc,.08*sc),(.0015*sc,.0009*sc,.0006*sc,.15*sc));import model2;model2.FINE=(.018*sc,.0008*sc)
    print('写真 %d 撮影位置の誤差 中央 %.2f mm 点 %d'%(len(ix),1e3*np.median(np.linalg.norm(f(A)-B,axis=1)),len(X0)));rep('直す前',X0);rep('今のアプリ',mesh(OA+'/model.glb')[0]);P=points(vw,X0,N0,X0,step,use,rounds=[r[:2] for r in R])[1];rep('点ごと（試作）',P[0],'　測れた %.0f%%'%(100*P[2].mean()))
    b=base(vw,X0,N0,X0,step,use,R);rep('土台だけ',b['X'],'　面 %d'%(b['lab'].max()+1))
    for it in(1,2):
        F,cn=looks(vw,b['X'],b['N'],X0,step,use,sc);el,Kn,z=anomalies(F,cn,b['X'],b['N'],step,sc);e,st=lift(vw,b['X'],b['N'],X0,step,use,el,Kn,sc);Y=b['X']+e[:,None]*b['N']
        if it==1: b=base(vw,b['X'],b['N'],X0,step,use,R[1:],skip=el>=0)
    rep('土台＋要素',Y,'　候補 %d 高さあり %d'%(Kn,(st==1).sum()));Z,M,a=local(vw,Y,b['N'],X0,step,use,sc);rep('　＋起伏',Z,'　起伏 %.0f%%'%(100*a.mean()));Xb,Nb,a=blend(vw,P[0],P[1],Z,M,X0,step,use,sc,z=-1.);rep('場所ごとに選ぶ',Xb,'　土台＋要素 %.0f%%'%(100*a.mean()));np.savez(D+'/sp.npz',X0=f(X0),XP=f(P[0]),XS=f(Z),XB=f(Xb),N=M@Q.T)

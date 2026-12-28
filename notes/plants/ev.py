# 正解の立体と、逆算したモデルを比べる： ev.py <scan> <out> <図>
import sys;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
import numpy as np,cv2
from scipy.spatial import cKDTree
from backtest import load_glb,render
D,O,fig=sys.argv[1:4];T=np.load(D+'/truth.npz');tp=np.load(D+'/true_pose.npz');cl=[k[:-2] for k in T.files if k.endswith('|V')]
L=[l.split() for l in open(O+'/poses.txt') if not l.startswith('K')];K=[float(x) for x in open(O+'/intr.txt').read().split()[:6]];ix=[int(p[0][-8:-4]) for p in L];A=np.array([p[10:13] for p in L],float);B=tp['t'][ix]
ma,mb=A.mean(0),B.mean(0);U,S,Vt=np.linalg.svd((B-mb).T@(A-ma));E=np.diag([1,1,np.sign(np.linalg.det(U@Vt))]);R=U@E@Vt;s=(S*np.diag(E)).sum()/((A-ma)**2).sum();f=lambda X:s*(X-ma)@R.T+mb
print('写真 %d/%d 撮影位置の誤差 中央 %.1f mm 倍率 %.4f 焦点 %.1f'%(len(L),len(tp['t']),1000*np.median(np.linalg.norm(f(A)-B,axis=1)),s,K[0]))
pos,idx,uv,col,tex=load_glb(O+'/textured.glb');P=f(pos);rng=np.random.default_rng(0)
def samp(V,F,n):
    a=V[F];w=np.linalg.norm(np.cross(a[:,1]-a[:,0],a[:,2]-a[:,0]),axis=1);k=rng.choice(len(F),n,p=w/w.sum());r=np.sqrt(rng.random(n));q=rng.random(n);N=np.cross(a[k,1]-a[k,0],a[k,2]-a[k,0]);return a[k,0]*(1-r)[:,None]+a[k,1]*(r*(1-q))[:,None]+a[k,2]*(r*q)[:,None],N/np.maximum(np.linalg.norm(N,axis=1),1e-12)[:,None],w.sum()/2
M,_,ar=samp(P,idx,300000);k=M[:,1]>.004;M=M[k];tm=cKDTree(M);allp=[];vis={}
fx=K[0];cams=np.linspace(0,len(ix)-1,8).astype(int);W,H=960,540;q_=W/1280
off=0;Vs=[];Fs=[];lab=[]
for c in cl: Vs.append(T[c+'|V']);Fs.append(T[c+'|T']+off);lab+= [cl.index(c)]*len(Fs[-1]);off+=len(Vs[-1])
TV=np.concatenate(Vs);TF=np.concatenate(Fs);f0=float(open(D+'/scan.json').read().split('"fx": ')[1].split(',')[0])*q_;KT=[f0,f0,W/2-.5,H/2-.5,0,0]
TT=samp(TV,TF,300000)[0];tt=cKDTree(TT)
def zb(V,F,i): return render(V,F,None,None,None,tp['R'][ix[i]],tp['t'][ix[i]],KT,W,H)[2]
Z=[(zb(TV,TF,i),zb(P,idx[(P[idx][:,:,1].max(1)>.002)],i)) for i in cams]
def seen(X):
    n=np.zeros(len(X))
    for i,(z,_) in zip(cams,Z): c=(X-tp['t'][ix[i]])@tp['R'][ix[i]];u=np.round(f0*c[:,0]/c[:,2]+W/2-.5).astype(int);v=np.round(f0*c[:,1]/c[:,2]+H/2-.5).astype(int);g=(u>=0)&(v>=0)&(u<W)&(v<H);n[g]+=np.abs(z[v[g],u[g]]-c[g,2])<.002
    return n>=2
print('部分ごと：正解の面のうちモデルが近くにある割合（見えている所だけ）')
for c in cl:
    X,N,a=samp(T[c+'|V'],T[c+'|T'],30000);allp.append(X);g=seen(X);d=tm.query(X[g])[0]*1000;print('  %-5s 1mm以内 %3.0f%% 2mm %3.0f%% 5mm %3.0f%% ずれの中央 %.1f mm（点 %d）'%(c,*[100*(d<t).mean() for t in(1,2,5)],np.median(d),g.sum()))
    if c in('花びら','葉'):
        X,N=X[g][:3000],N[g][:3000]
        for tag,tm_,M_ in(('正解',tt,TT),('モデル',tm,M)):
         th=[]
         for x,n in zip(X,N):
            j=tm_.query_ball_point(x,.012);e=M_[j]-x;h=e@n;l=np.linalg.norm(e-h[:,None]*n,axis=1)<.0015;h=np.sort(h[l])
            if len(h)>3 and np.abs(h).min()<.003: th.append((h[-1]-h[0])*1000)
         print('     %s：同じ場所の厚み 中央 %.1f mm、1.5mm より薄い所 %.0f%%'%(tag,np.median(th),100*np.mean(np.array(th)<1.5)))
X=np.concatenate(allp);d=cKDTree(X).query(M)[0]*1000;print('モデルの面のうち正解の 2mm 以内 %.0f%% 5mm %.0f%% ずれの中央 %.1f mm'%(100*(d<2).mean(),100*(d<5).mean(),np.median(d)))
g=[];mi=[];sp=[]
for z,m in Z:
    a=np.isfinite(z);b=np.isfinite(m);cz=cv2.morphologyEx(a.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(31,31)))>0;gap=cz&~a;g.append((gap&b).sum()/gap.sum());mi.append((a&~b).sum()/a.sum());sp.append((b&~cz).sum()/a.sum())
print('葉や枝のすき間（背景が見える画素）のうち モデルが埋めた %.0f%%／物の画素のうち抜けた %.0f%%／物から離れた余分 %.0f%%'%tuple(100*np.median(x) for x in(g,mi,sp)))
row=[];c0=np.median(TV,0)
for a0 in(-60,20,110):
    i=min(range(len(L)),key=lambda i:abs((np.degrees(np.arctan2(*(tp['t'][ix[i]]-c0)[[0,2]]))-a0+180)%360-180)+np.linalg.norm(tp['t'][ix[i]]-c0)*30+abs(np.degrees(np.arcsin((tp['t'][ix[i]]-c0)[1]/np.linalg.norm(tp['t'][ix[i]]-c0)))-22));im=cv2.imread(D+'/'+L[i][0])
    Rm=np.array(L[i][1:10],float).reshape(3,3);r,cov,_=render(pos,idx,uv,col,tex,Rm,A[i],[K[0],K[1],K[2],K[3],K[4],K[5]],1280,720);r=r.clip(0,255).astype(np.uint8);r[~cov]=(255,200,255)
    zz=np.isfinite(render(TV,TF,None,None,None,tp['R'][ix[i]],tp['t'][ix[i]],[f0/q_,f0/q_,639.5,359.5,0,0],1280,720)[2]);y,x=np.nonzero(zz);h=int(max(np.ptp(x),np.ptp(y))/2+12);u,v=(x.min()+x.max())//2,(y.min()+y.max())//2
    cut=lambda a:cv2.resize(cv2.copyMakeBorder(a,h,h,h,h,cv2.BORDER_CONSTANT,value=(255,200,255))[v:v+2*h,u:u+2*h],(560,560),interpolation=cv2.INTER_AREA);t=im.copy();t[~zz]=(255,200,255);row.append(np.vstack([cv2.convertScaleAbs(cut(im),alpha=1.3),cut(t),cut(r)]))
cv2.imwrite(fig,np.hstack(row),[1,90])

from common import *;from raster import *;from prim import *;from relief import *;from ov import show;from surf import volume;import time
sp=setup('pine');vw=sp.vw;D=pickle.load(open('/home/claude/vec/pine_P.pkl','rb'));X,N,F,c,km,fl=(D[k] for k in('X','N','F','c','km','fl'));ok=c>=3;up=X[:,1]>fl+.004
# 0 背景 1 松葉 2 苔 3 樹皮 4 鉢（見た目の 7 種を 4 種にまとめる）
mg=np.array([0,1,2,3,1,3,1,4],np.uint8);cls=np.where(up&ok,mg[1+km],0)
def test(k,P): d,j=sp.tt.query(sp.f(P.reshape(-1,3)));d*=1e3;t=sp.TC[j];print(k,'正解との差 中央 %.2f 9割 %.2f mm'%(np.median(d),np.percentile(d,90)),{sp.cl[i]:round(float((t==i).mean()),2) for i in np.unique(t)},flush=True)
# ---- 鉢：上の縁の輪郭から断面の曲線
q=cls==4;P=X[q];n=N[q];ytop=np.percentile(P[:,1],97);r=P[:,1]>ytop-.010;A=P[r][:,[0,2]];ctr=(A.max(0)+A.min(0))/2
def polar(A,ctr): d=A-ctr;return np.arctan2(d[:,1],d[:,0]),np.linalg.norm(d,axis=1)
M=8
for _ in range(4):
    th,ra=polar(A,ctr);nb=72;b=((th+np.pi)/(2*np.pi)*nb).astype(int)%nb;o=np.array([np.percentile(ra[b==i],90) if (b==i).sum()>2 else np.nan for i in range(nb)]);t=(np.arange(nb)+.5)/nb*2*np.pi-np.pi;g=np.isfinite(o);m=np.arange(1,M+1)[:,None];E=np.r_[np.ones((1,nb)),np.cos(m*t),np.sin(m*t)].T;w=np.r_[0,np.arange(1,M+1),np.arange(1,M+1)]**1.*.02;x=np.linalg.lstsq(np.r_[E[g],np.diag(w)*np.sqrt(g.sum())*.3],np.r_[o[g],np.zeros(2*M+1)],rcond=None)[0];ctr=ctr+np.array([x[1],x[M+1]])*.9
R0=x[0];co=x[1:]/R0;th,ra=polar(P[:,[0,2]],ctr);gg=1+co@np.r_[np.cos(m*th),np.sin(m*th)];rho=ra/gg
print('鉢：上端 %.1f mm 平均の半径 %.1f mm 縁の見えた割合 %.0f%%'%(1e3*(ytop-fl),1e3*R0,100*g.mean()))
# 側面の曲線：外側（法線が外）を高さごとに
e=np.stack([np.cos(th),np.sin(th)],1);out=(n[:,[0,2]]*e).sum(1)>.3;ys=np.linspace(fl,ytop,7);side=[]
for a,b_ in zip(ys[:-1],ys[1:]): k=out&(P[:,1]>=a)&(P[:,1]<b_);side.append((np.median(rho[k]) if k.sum()>8 else np.nan,k.sum()))
print('側面 高さごとの半径',[(round(a*1e3,1) if a==a else None,int(b)) for a,b in side])
inn=(~out)&(P[:,1]>ytop-.012);ri=np.percentile(rho[(n[:,1]>.8)&(P[:,1]>ytop-.004)],4);print('縁の内側',ri*1e3)
g_=[a if a==a else None for a,_ in side];hi=[(a,(u+v)/2) for (a,_),u,v in zip(side,ys[:-1],ys[1:]) if a==a];k=np.polyfit([y for _,y in hi],[a for a,_ in hi],1) if len(hi)>1 else [0,R0]
prof=[(R0*.80,fl),(R0*.87,fl+(ytop-fl)*.35),(R0*.93,fl+(ytop-fl)*.7),(R0*.975,ytop-.009),(R0,ytop-.0045),(R0,ytop),(ri,ytop),(ri*.985,ytop-.011)]
pot=Loft(ctr,co,prof);PP=pot.eval(pot.p0);NN=pot.normals(PP);test('鉢 初め',PP)
# 深度の取れない側面は、仮の側面を見本に足して塗り分けを学び直す
side=(pot.u<.42);XE=np.concatenate([X[ok&(up|(np.abs(X[:,1]-fl)<.002))],PP[side].reshape(-1,3)[::2]]);NE=np.concatenate([N[ok&(up|(np.abs(X[:,1]-fl)<.002))],NN[side].reshape(-1,3)[::2]]);LE=np.r_[cls[ok&(up|(np.abs(X[:,1]-fl)<.002))],np.full(side.sum()*pot.nv,4)[::2]]
Pb,_=paint(vw,XE,NE,LE,.0018);S=snap_edges(vw,Pb,5);pickle.dump(S,open('/home/claude/vec/pine_S.pkl','wb'))
pal=np.array([[60,60,60],[60,140,40],[70,220,120],[40,90,170],[200,120,220]],np.uint8);cv2.imwrite('/home/claude/vec/paint.png',np.hstack([np.vstack([cv2.resize(cv2.cvtColor(vw.lab[k].astype(np.uint8),cv2.COLOR_LAB2BGR),(640,360)),pal[S[k]]])[:,120:520] for k in(4,20,32,50)]))
material_s(vw,S,[4]);occ=X[(cls>0)&(cls<4)]
M_=pot.M;pr=np.zeros(len(pot.p0));pr[2:2+2*M_]=1
def prior(p): # 断面の曲線は深度から決めた形を尊重、縁の上の高さはそのまま、床の高さも固定
    w=np.zeros(len(p));w[:2]=.3;w[2:2+2*M_]=.3*R0**2;w[2+2*M_:]=.01;w[2+2*M_+1::2]=5.;return np.diag(w),-w*(p-pot.p0)
p,h=fit(vw,pot,pot.p0,range(60),scene=occ,it=8,step=.002,tex=False,extra=prior,log=1,rng=(40,30,20,14));test('鉢 写真で調整',pot.eval(p));print('側面の曲線 (半径,高さ) mm',(p[2+2*M_:].reshape(-1,2)*1e3-[0,fl*1e3]).round(1).tolist())
show(vw,pot,p,(4,20,32,50),occ,'/home/claude/vec/ov.png',rng=14);pickle.dump(dict(pot=pot,p=p,cls=cls,S=S,ytop=ytop,ctr=ctr,co=co,R0=R0,ri=ri),open('/home/claude/vec/pine2.pkl','wb'))

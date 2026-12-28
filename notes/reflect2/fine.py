# 面の細かい模様を取り出す： I'(p)=I-ならし = a(p) + b(p)*ならし。a=常に加わる（ほこり・傷の白さ・汚れ）、b=映り込みに比例（つやのむら）
import sys;sys.path[:0]=['/home/claude/w','/home/claude/refl'];import os;os.chdir('/home/claude')
from com import *
from real import Rec,REC,surf,geo
def grid(n,px): # 展開図の面（細かい刻み）
    o,X,N=surf(n);h,w=X.shape[:2]
    if n.startswith('手すり'): # 行=円周、列=長さ
        R=.0165 if n.endswith('前') else .0159;H=int(2*np.pi*R/px);L=np.linalg.norm(X[0,-1]-X[0,0]);Wd=int(L/px);c=(X-(R*N))[0];ax=(X[0,-1]-X[0,0])/L;c0=c[0];e=N[0,0];f=np.cross(ax,e);f=f*np.sign((f@N[h//4,0]));a=np.arange(H)*2*np.pi/H;Nn=np.cos(a)[:,None]*e+np.sin(a)[:,None]*f;N2=np.repeat(Nn[:,None],Wd,1);X2=c0+(np.arange(Wd)*px)[None,:,None]*ax+R*N2;return o,X2,N2
    s=int(round(.001/px));q=lambda a:cv2.resize(a.astype(np.float64),(w*s,h*s),interpolation=cv2.INTER_LINEAR);return o,q(X),q(N)
def stack(n,px,cmin=.35):
    o,X,N=grid(n,px);C=np.array(o.t);sh=X.shape[:2];Xf,Nf=X.reshape(-1,3),N.reshape(-1,3);out=[]
    for i in range(len(o.P)):
        V=C[i]-Xf;d=np.linalg.norm(V,axis=1);c=(V*Nf).sum(1)/d;u,v,q=o.proj(Xf,i);k=(q>.05)&(u>3)&(v>3)&(u<W-4)&(v<H-4)&(c>cmin)
        if k.mean()<.06: continue
        z=o.depth(i);zz=cv2.erode(np.where(z>0,z,9),np.ones((3,3)));ui,vi=np.where(k,u,0),np.where(k,v,0);k&=q<zz[vi.astype(int),ui.astype(int)]+.007+.006*q
        if k.mean()<.05: continue
        im=cv2.imread(o.D+o.P[i][0]).astype(np.float32);sc=im.shape[1]/W;m=lambda a:a.reshape(sh).astype(np.float32);I=cv2.remap(im,m((ui+.5)*sc-.5),m((vi+.5)*sc-.5),cv2.INTER_CUBIC).clip(0,255)
        M=cv2.erode(m(k).astype(np.uint8),np.ones((7,7)));res=np.median(d[k])/(o.K[0]*sc)*1000/np.sqrt(np.median(c[k]));out.append(dict(i=i,I=((I.mean(2)/255)**2.2).astype(np.float32),M=M,res=res,c=float(np.median(c[k])),C=C[i]))
    return o,X,N,out
def split(I,M,px,s=.0025,fine=.00025): # ならした明るさ L と、細かい成分 H
    m=M.astype(np.float32);g=lambda a,q:cv2.GaussianBlur(a,(0,0),q/px);w=g(m,s)+1e-6;L=g(I*m,s)/w;return L,g(I-L,fine) if fine>.3*px else I-L
def maps(S,px,use=None): # a,b の地図（写真ごとの細かさで重みづけ、外れに強く）
    use=range(len(S)) if use is None else use;Hs=np.stack([S[k]['H'] for k in use]);Ls=np.stack([S[k]['L'] for k in use]);W_=np.stack([(cv2.erode(S[k]['M'],np.ones((9,9)))/(S[k]['res']**2)).astype(np.float32) for k in use]);W0=W_/(.004+Ls)**2
    w=W0.copy()
    for _ in range(4):
        sw=w.sum(0)+1e-9;mx=(w*Ls).sum(0)/sw;my=(w*Hs).sum(0)/sw;vx=(w*(Ls-mx)**2).sum(0)+1e-3*sw*mx**2;b=(w*(Ls-mx)*Hs).sum(0)/vx;a=my-b*mx;r=np.abs(Hs-a-b*Ls)/(.004+Ls);t=1.48*np.median(r[W_>0])+1e-6;w=W0/(1+(r/(2*t))**2)
    return a,b,(W_>0).sum(0)
if __name__=='__main__':
    rows=[]
    for n,px in(('スピーカー上面',.00025),('手すり前',.0004),('手すり横',.0004)):
        o,X,N,S=stack(n,px)
        for s in S: s['L'],s['H']=split(s['I'],s['M'],px)
        a,b,c=maps(S,px);pickle.dump((X.astype(np.float32),N.astype(np.float32),S,a,b,c,px),open('refl/f_%s.pkl'%n,'wb'));print(n,X.shape[:2],'写真',len(S),'1画素の大きさ mm',np.round(np.percentile([s['res'] for s in S],[0,25,50,75]),2),'明るさの幅',np.round(np.percentile([np.median(s['L'][s['M']>0]) for s in S],[5,50,95]),3))
        f=lambda q,m:(np.clip(.5+q/(5*1.48*np.median(np.abs(q[m]))),0,1)*255*m+128*(~m)).astype(np.uint8);m=c>=5;kk=np.argsort([np.median(s['L'][s['M']>0]) for s in S]);z=[S[kk[int(q*len(S))]] for q in(.1,.85)];R=[f(q['H']/(q['L']+.003),q['M']>0) for q in z]+[f(a,m),f(b,m)];R=[cv2.resize(cv2.rotate(q,cv2.ROTATE_90_CLOCKWISE) if q.shape[0]>q.shape[1]*3 else q,(600,int(600*q.shape[0]/q.shape[1])),interpolation=cv2.INTER_AREA) for q in R];rows.append(np.hstack(R))
    cv2.imwrite('refl/fine.jpg',np.vstack(rows),[1,92])

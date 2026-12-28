# 断面の判定：画素から視線を伸ばし、仮説の断面（円・だ円・角柱）に当て、まわりの光 E だけで明るさを説明できるかを、使っていない写真で採点
import numpy as np,scipy.sparse as sp,scipy.linalg as sl
from scipy.spatial import cKDTree
K=400;_i=np.arange(K)+.5;_y=1-2*_i/K;_a=np.pi*(1+5**.5)*_i;DR=np.c_[np.sqrt(1-_y**2)*np.cos(_a),_y,np.sqrt(1-_y**2)*np.sin(_a)];TK=cKDTree(DR)
_n=TK.query(DR,7)[1][:,1:];_L=sp.csr_matrix((np.r_[np.ones(K),-np.ones(6*K)/6],(np.r_[np.arange(K),np.repeat(np.arange(K),6)],np.r_[np.arange(K),_n.ravel()])),(K,K));LL=(_L.T@_L).toarray()
FOLD=4
def frame(d): d=d/np.linalg.norm(d);e=np.cross(d,[0,1.,0]) if abs(d[1])<.9 else np.cross(d,[1.,0,0]);e/=np.linalg.norm(e);return d,e,np.cross(d,e)
class Bar: # O 視点, V 向き, I 明るさ(線形), ph 写真番号
    def __init__(s,O,V,I,ph,c0,d0,R0,rho=None):
        s.O,s.V,s.I,s.ph=O,V,I,ph;s.c0,s.R0,s.rho=np.array(c0),R0,rho;s.d,s.e,s.g=frame(np.array(d0,float));u=np.unique(ph);s.f=np.searchsorted(u,ph)%FOLD;s.w0=1/(I.mean(1)+.08);s.sI=np.clip(I,0,1)**(1/2.2);s.n=0
    def hit(s,m,q): # q=(ずれu,v mm、傾きa,b 度/、太さの倍率log、角の向き)
        c=s.c0+q[0]*1e-3*s.e+q[1]*1e-3*s.g;d,e,g=frame(s.d+np.radians(q[2])*s.e+np.radians(q[3])*s.g);e=s.e-d*(s.e@d);e/=np.linalg.norm(e);g=np.cross(d,e);R=s.R0*np.exp(q[4]);a=q[5];E,G=np.cos(a)*e+np.sin(a)*g,-np.sin(a)*e+np.cos(a)*g
        o=s.O-c;ox,oy,dx,dy=o@E,o@G,s.V@E,s.V@G
        if m<=1:
            k=1. if m==0 else .7;r=R/np.sqrt(k);y,vy=oy/k,dy/k;A=dx*dx+vy*vy;B=ox*dx+y*vy;D=B*B-A*(ox*ox+y*y-r*r);t=(-B-np.sqrt(np.maximum(D,0)))/A;px,py=ox+t*dx,oy+t*dy;nx,ny=px,py/(k*k);l=np.hypot(nx,ny);nx,ny=nx/l,ny/l
        else:
            ap=R/np.sqrt(m*np.sin(2*np.pi/m)/(2*np.pi))*np.cos(np.pi/m);th=2*np.pi*np.arange(m)/m;C,S=np.cos(th),np.sin(th);dn=dx[:,None]*C+dy[:,None]*S;on=ox[:,None]*C+oy[:,None]*S;tt=(ap-on)/np.where(np.abs(dn)<1e-9,1e-9,dn);en=np.where(dn<0,tt,-9e9);k=en.argmax(1);t=en.max(1);ex=np.where(dn>0,tt,9e9).min(1);mi=t>ex
            if mi.any(): tc=-(ox*dx+oy*dy)/(dx*dx+dy*dy);t=np.where(mi,tc,t);pp=on+tc[:,None]*dn;k=np.where(mi,np.where(dn<0,pp,-9).argmax(1),k)
            nx,ny=C[k],S[k]
        N=nx[:,None]*E+ny[:,None]*G;return s.O+t[:,None]*s.V-s.c0,N
    def err(s,m,q,full=False):
        s.n+=1;X,N=s.hit(m,q);r=s.V-2*(s.V*N).sum(1)[:,None]*N
        if s.rho: r=X+s.rho*r;r/=np.linalg.norm(r,axis=1,keepdims=True)
        dd,ix=TK.query(r,4);w=np.exp(-(dd/.09)**2)+1e-9;w/=w.sum(1,keepdims=True);n=len(r);A=sp.csr_matrix((w.ravel(),ix.ravel(),np.arange(0,4*n+1,4)),(n,K));wt=s.w0**2;P=np.zeros_like(s.I)
        for it in range(2):
            Hs=[];gs=[]
            for f in range(FOLD): k=s.f==f;B=A[k];Bw=B.multiply(wt[k,None]).tocsr();Hs.append((B.T@Bw).toarray());gs.append(Bw.T@s.I[k])
            H=sum(Hs);g=sum(gs)
            for f in range(FOLD): M=H-Hs[f];tr=np.trace(M)/K;Ec=sl.solve(M+.02*tr*LL+1e-4*tr*np.eye(K),g-gs[f],assume_a='pos',check_finite=False);k=s.f==f;P[k]=A[k]@Ec
            z=np.abs(np.clip(P,0,1)**(1/2.2)-s.sI).mean(1)*255
            if it==0: wt=s.w0**2/(1+(z/(3*np.median(z)+1))**2)
        z=np.minimum(z,60);return (z.mean(),z) if full else z.mean()
    def fit(s,m,q0=None,rounds=3): # 軸・太さ・角の向きを座標ごとに詰める
        per=0 if m==0 else (np.pi if m==1 else 2*np.pi/m);best=(9e9,None);st=np.array([2.,2.,1.5,1.5,.08,per/12 if per else 0])
        q=np.zeros(6) if q0 is None else q0.copy();q[5]=0;b=s.err(m,q)
        if per:
            c=[]
            for a in np.arange(6)*per/6: p=q.copy();p[5]=a;c.append((s.err(m,p),a))
            starts=[a for _,a in sorted(c)[:2]]
        else: starts=[0.]
        for a in starts:
            q=np.zeros(6) if q0 is None else q0.copy();q[5]=a;b=s.err(m,q);h=st.copy()
            for r in range(rounds):
                for j in range(6):
                    if h[j]==0: continue
                    for sg in(1,-1):
                        mv=0
                        while mv<4:
                            p=q.copy();p[j]+=sg*h[j]
                            if abs(p[0])>9 or abs(p[1])>9 or abs(p[4])>.45: break
                            e=s.err(m,p)
                            if e<b-1e-3: b,q=e,p;mv+=1
                            else: break
                        if mv: break
                h/=2.
            if b<best[0]: best=(b,q)
        return best
def judge(B,boot=1000,seed=0):
    F={m:B.fit(m) for m in(0,1,4,6,8)};Z={m:B.err(m,F[m][1],True)[1] for m in F};u=np.unique(B.ph);G={m:np.array([Z[m][B.ph==v].mean() for v in u]) for m in Z};return F,G
NAME={0:'円柱',1:'だ円0.7',4:'4角',6:'6角',8:'8角'}

exec(open('vol.py').read())
def tbs(i): return cv2.GaussianBlur((TB[i]>.35).astype(np.float32),(0,0),.8)   # 雑音をならした「机が見えている」
EL=cv2.getStructuringElement(cv2.MORPH_ELLIPSE,(5,5))
def pim(i): # 枝らしさ。葉と背景の両方に接する細い画素は、色が混ざっただけなので消す
    lw=((FA[i][...,0]>th)&(FA[i][...,1]>2.5)).astype(np.float32);q=cv2.GaussianBlur(TB[i].astype(np.float32)*lw,(0,0),1.2)/(cv2.GaussianBlur(lw,(0,0),1.2)+.02);p=barkp(i)*np.clip(1.25-1.6*q,0,1);lf=cv2.dilate((FA[i][...,0]<th).astype(np.uint8),EL);bg=cv2.dilate(((tbs(i)>.5)|((FA[i][...,1]<2.5)&(FA[i][...,0]>th))).astype(np.uint8),EL);return np.where((lf&bg)>0,.1*p,p).astype(np.float32)
cv2.setNumThreads(1)
def prep(i):
    x0,x1,y0,y1=BX[i];p=pim(i);return bands(p,tbs(i).astype(np.float32),(FA[i][...,0]<th-1).astype(np.float32)),(p*255).astype(np.uint8),(tbs(i)*255).astype(np.uint8),(cv2.GaussianBlur((FA[i][...,0]<th).astype(np.float32),(0,0),.7)*255).astype(np.uint8)
def allbands():
    global BUF,OFF
    c='/tmp/bd_%s_%d.npz'%(TAG,NU)
    if os.path.exists(c): z=np.load(c);BUF=z['B'];OFF=z['O'];return
    with ThreadPoolExecutor(2) as ex: r=list(ex.map(prep,range(N)))
    OFF=np.zeros((N,15,3),np.int64);o=0;L=[]   # 0〜11 帯（応答と向き）、12 枝らしさ、13 机、14 葉
    for i,(b,p,q,e) in enumerate(r):
        for k in range(12): OFF[i,k]=(o,*b[2*k].shape);L+=[b[2*k].ravel(),b[2*k+1].ravel()];o+=2*b[2*k].size
        for k,a in((12,p),(13,q),(14,e)): OFF[i,k]=(o,*a.shape);L.append(a.ravel());o+=a.size
    BUF=np.concatenate(L);np.savez(c,B=BUF,O=OFF)
allbands();log('帯の応答 %.1f GB'%(BUF.nbytes/1e9))
B0=np.array([[b[0],b[2]] for b in BX],float)
RM=np.array([.5,.7,1.,1.4,2.,2.8,4.,5.6,8.,11.2])*1e-3
@nb.njit(fastmath=True)
def view1(X,i,R,t,K,B0,BUF,OFF): # 画素の座標と奥行き
    a=X[0]-t[i,0];b=X[1]-t[i,1];c=X[2]-t[i,2];z=R[i,0,2]*a+R[i,1,2]*b+R[i,2,2]*c
    if z<.05: return -1.,-1.,z
    return K[0]*(R[i,0,0]*a+R[i,1,0]*b+R[i,2,0]*c)/z+K[2]-B0[i,0],K[1]*(R[i,0,1]*a+R[i,1,1]*b+R[i,2,1]*c)/z+K[3]-B0[i,1],z
@nb.njit(parallel=True,fastmath=True)
def vote(P0,n,vx,R,t,K,B0,BUF,OFF,RM,lu):
    nx,ny,nz=n;E=np.zeros((nx,ny,nz),np.float32);A=np.zeros((nx,ny,nz),np.uint8);S=len(RM)
    for ix in nb.prange(nx):
        X=np.zeros(3);ps=np.zeros(S);ng=np.zeros(S);X[0]=P0[0]+ix*vx
        for iy in range(ny):
            X[1]=P0[1]+iy*vx
            for iz in range(nz):
                X[2]=P0[2]+iz*vx;ps[:]=0;ng[:]=0;fr=0.;un=0.;m=0
                for i in range(len(t)):
                    u,v,z=view1(X,i,R,t,K,B0,BUF,OFF);h=OFF[i,12,1];w=OFF[i,12,2]
                    if not(u>1 and v>1 and u<w-2 and v<h-2): continue
                    j=int(v+.5)*w+int(u+.5)
                    if BUF[OFF[i,13,0]+j]>150:
                        fr+=1
                        if fr>3+.12*len(t): break
                        continue
                    if BUF[OFF[i,12,0]+j]<90: un+=1;continue
                    m+=1
                    for s in range(S):
                        q=K[0]*RM[s]/z;k=int(np.log2(q/1.4)*2+.5)
                        if k<0 or k>11: continue
                        o=k//2;f=1<<o;o2=OFF[i,k];uu=int(u/f+.5);vv=int(v/f+.5)
                        if uu>=o2[2] or vv>=o2[1]: continue
                        b=BUF[o2[0]+vv*o2[2]+uu]/255.;ps[s]+=min(b/.55,1.);ng[s]+=max(0.,1-b/.35)
                if m<3 or fr>3+.12*len(t): continue
                b=0.;a=0
                for s in range(S):
                    e=ps[s]/(ps[s]+.7*ng[s]+1.5*fr+lu*un+1.5)
                    if ps[s]>2 and e>b: b=e;a=s
                E[ix,iy,iz]=b;A[ix,iy,iz]=a
    return E,A
# 向き：写真ごとの帯の向きは「カメラと帯を含む面」を決める。本物の棒なら全部の面が 1 本の軸を共有する
@nb.njit(fastmath=True)
def bandat(i,k,u,v,BUF,OFF): # 応答と向き
    f=1<<(k//2);o=OFF[i,k];a=int(u/f+.5);b=int(v/f+.5)
    if a<0 or b<0 or a>=o[2] or b>=o[1]: return 0.,0.
    q=o[0]+b*o[2]+a;return BUF[q]/255.,BUF[q+o[1]*o[2]]*np.pi/12
@nb.njit(parallel=True,fastmath=True)
def axis(P,rr,R,t,K,B0,BUF,OFF):
    m=len(P);D=np.zeros((m,3));Q=np.zeros(m)
    for p in nb.prange(m):
        M=np.zeros((3,3));w=0.
        for i in range(len(t)):
            u,v,z=view1(P[p],i,R,t,K,B0,BUF,OFF);h=OFF[i,12,1];W_=OFF[i,12,2]
            if not(u>1 and v>1 and u<W_-2 and v<h-2): continue
            k=min(max(int(np.log2(K[0]*rr[p]/z/1.4)*2+.5),0),11);b,a=bandat(i,k,u,v,BUF,OFF)
            if b<.25: continue
            X=(u+B0[i,0]-K[2])/K[0];Y=(v+B0[i,1]-K[3])/K[1];c=np.cos(a);s=np.sin(a) # 面の法線＝視線×帯の向き
            nx=-s;ny=c;nz=s*X-c*Y;l=np.sqrt(nx*nx+ny*ny+nz*nz);n=np.zeros(3)
            for q in range(3): n[q]=(R[i,q,0]*nx+R[i,q,1]*ny+R[i,q,2]*nz)/l
            M+=b*np.outer(n,n);w+=b
        if w<.8: continue
        e,V=np.linalg.eigh(M/w);D[p]=V[:,0];Q[p]=(e[1]-e[0])/(e[1]+e[0]+.02)
    return D,Q
@nb.njit(fastmath=True)
def S3(X,d,r,R,t,K,B0,BUF,OFF,ZS,full): # 棒 1 本の点数：左右のふちを別々に見る。葉に隠れた側は数えず、内側が枝の色で外側がそうでなければ得
    ps=0.;sw=0.;fr=0.;un=0.;L=max(1.3*r,.0016);Y=np.zeros(3);mv=0
    for i in range(len(t)):
        h=OFF[i,12,1];w=OFF[i,12,2];o1=OFF[i,12,0];o2=OFF[i,13,0];o3=OFF[i,14,0];num=0.;den=0.;sf=0;su=0;ct=0;skip=False
        for q in range(3): Y[q]=X[q]-d[q]*L
        u0,v0,z0=view1(Y,i,R,t,K,B0,BUF,OFF)
        for q in range(3): Y[q]=X[q]+d[q]*L
        u1,v1,z1=view1(Y,i,R,t,K,B0,BUF,OFF)
        if z0<.05 or z1<.05: continue
        tx=u1-u0;ty=v1-v0;l=np.sqrt(tx*tx+ty*ty);z=.5*(z0+z1);rp=K[0]*r/z
        if l<.35*2*L*K[0]/z: continue
        nx=-ty/l;ny=tx/l;mr=1.4*rp+2.5
        if min(u0,u1)<mr or min(v0,v1)<mr or max(u0,u1)>w-mr-1 or max(v0,v1)>h-mr-1: continue
        for q in range(3):
            f=.5*q;u=u0+tx*f;v=v0+ty*f;j=int(v+.5)*w+int(u+.5)
            if BUF[o3+j]>128:
                su+=1
                if full:
                    zs=ZS[i,int(v+B0[i,1]+.5)//2,int(u+B0[i,0]+.5)//2]
                    if zs>z+.010+r: su-=1;sf+=1
            elif BUF[o2+j]>150 or BUF[o1+j]<70: sf+=1
            else: ct+=1
            for g in(-1,1):
                a=.6*rp if rp>1.5 else 0.;j1=int(v+g*ny*a+.5)*w+int(u+g*nx*a+.5)
                if BUF[o3+j1]>128: continue
                if BUF[o1+j1]<70: den+=1;continue
                b=1.35*rp+1.2;j2=int(v+g*ny*b+.5)*w+int(u+g*nx*b+.5);c=.35 if BUF[o3+j2]>128 else 1.;den+=c;num+=c*max(0.,1-BUF[o1+j2]/150.)
        if sf>=2: fr+=1;continue
        if su>=2 and den<1.: un+=1;continue
        if den<.7 or ct==0: continue
        a=max(0.,(num/den-.25)/.75);c=min(den/3.,1.);ps+=c*a;sw+=c;mv+=1
    return ps/(sw+1.5*fr+.05*un+1.5),mv,ps
@nb.njit(parallel=True,fastmath=True)
def refine(P,D,r,R,t,K,B0,BUF,OFF,ZS,full,it):
    m=len(P);P=P.copy();D=D.copy();r=r.copy();S=np.zeros(m);MV=np.zeros(m)
    for p in nb.prange(m):
        np.random.seed(p);b,mv,ps=S3(P[p],D[p],r[p],R,t,K,B0,BUF,OFF,ZS,full)
        for q in range(it):
            f=.15**(q/it);x=P[p]+np.random.normal(0,1,3)*f*(.0007+.25*r[p]);d=D[p]+np.random.normal(0,1,3)*.22*f;d/=np.sqrt((d*d).sum());rr=r[p]*np.exp(np.random.normal()*.22*f)
            if rr<.0004 or rr>.016: continue
            s,mv2,ps2=S3(x,d,rr,R,t,K,B0,BUF,OFF,ZS,full)
            if s>b: b=s;mv=mv2;P[p]=x;D[p]=d;r[p]=rr
        S[p]=b;MV[p]=mv
    return P,D,r,S,MV
FULL=os.path.exists(O+'/ZS_%d.npy'%NU);ZS=np.load(O+'/ZS_%d.npy'%NU) if FULL else np.zeros((1,1,1),np.float32)
#----
VX=.001;P0=np.array([BC[0]-BS/2,fl+.006,BC[2]-BS/2]);n=np.array([int(BS/VX)+1,int(min(BS,.26)/VX),int(BS/VX)+1])
E,A=vote(P0,n,VX,R,t,k4,B0,BUF,OFF,RM,.12);log('立体に集めた',(E>.3).sum(),(E>.5).sum())

def seeds():
    M=maximum_filter(E,3);I=np.argwhere((E>=M)&(E>.15));X=I*VX+P0;rr=RM[A[tuple(I.T)]];D_,Q=axis(X,rr,R,t,k4,B0,BUF,OFF);g=Q>.25;log('種 %d → 向きのそろう物 %d'%(len(I),g.sum()));return X[g],D_[g],rr[g]
from scipy.ndimage import maximum_filter
def rim(): # 鉢の縁：同じ高さに輪になって並ぶ、いちばん強い帯の高さ
    h=np.zeros(200)
    for k in range(200):
        a=E[:,k] if k<E.shape[1] else np.zeros((1,1));I=np.argwhere(a>.35)
        if len(I)<20: continue
        c=(I-I.mean(0)-0)*VX;r_=np.hypot(*c.T);g=r_>.030;an=np.unique((np.arctan2(c[g,1],c[g,0])*18/np.pi).astype(int));h[k]=len(an)*min(1,a[tuple(I[g].T)].mean()*2) if g.any() else 0
    h=np.convolve(h,np.ones(5)/5,'same');k=int(np.argmax(h));k1=k
    while h[k1]>.5*h[k]: k1+=1
    log('縁の高さ %.0f mm（輪の強さ %.0f/36）、上限 %.0f mm'%(1e3*(P0[1]-fl+k*VX),h[k],1e3*(P0[1]-fl+k1*VX)));return P0[1]+k*VX,P0[1]+k1*VX
YR,YR2=rim();np.save('/tmp/rim_%s.npy'%TAG,[YR,YR2]);E[:,:max(int((YR2-P0[1])/VX)+1,0)]=0
X,Dd,rr=seeds();X,Dd,rr,S,MV=refine(X,Dd,rr,R,t,k4,B0,BUF,OFF,ZS,FULL,120);log('合わせ直し')
if SKT:
    al=np.concatenate([b['P'] for b in SKT]);tg=np.concatenate([np.gradient(b['P'],axis=0) for b in SKT]);tg/=np.linalg.norm(tg,axis=1)[:,None];ar=np.concatenate([b['r'] for b in SKT]);kt=KT(al);d,j=kt.query(X);good=(d<np.maximum(.0015,.5*ar[j]))&(np.abs((Dd*tg[j]).sum(1))>.85)
    for th in(.2,.3,.4,.5,.6,.7):
        g=S>th;kk=KT(X[g&good]) if (g&good).any() else None;rc=[round(100*np.mean(np.concatenate([kk.query(b['P'])[0]<.003 for b in SKT if b['od']==o]))) for o in range(max(b["od"] for b in SKT)+1)] if kk else 0;log('点数 %.1f 以上：%d 個、正しい %.0f%%、正解の長さのうち近くにある割合（段 0〜3）%s'%(th,g.sum(),100*good[g].mean(),rc))
    g=good&(S>.4);log('太さの比（中央）%.2f'%np.median(rr[g]/ar[j[g]]))
np.savez('/tmp/pts_%s.npz'%TAG,X=X,D=Dd,r=rr,S=S,MV=MV)
if '--fig' in sys.argv:
    r=[]
    for i in(0,N//2,N-1):
        x0,x1,y0,y1=BX[i];g=S>.4;u,z=proj(X[g],i);im=np.zeros((H,W),np.float32);np.maximum.at(im,(np.clip(u[:,1],0,H-1).astype(int),np.clip(u[:,0],0,W-1).astype(int)),S[g]);im=cv2.dilate(im,np.ones((4,4)))
        r.append(np.hstack([cv2.resize(I0[i][y0:y1,x0:x1],(600,500)),cv2.cvtColor(cv2.resize((pim(i)*255).astype(np.uint8),(600,500)),8),cv2.applyColorMap(cv2.resize((im*255).astype(np.uint8)[y0:y1,x0:x1],(600,500)),2)]))
    cv2.imwrite('o.jpg',np.vstack(r))

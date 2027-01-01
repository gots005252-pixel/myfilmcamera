# 面ごとに、1 枚の写真と重ねた絵のどちらが「使っていない写真」に合うか
import sys; from lib import *
import lib; lib.PX=PX=.0003; T0,T1=float(sys.argv[2]),float(sys.argv[3])
O=sys.argv[1]; nm,R,t,K=load(O); ax,pos=box(O); print('box mm',np.round((pos[:,1]-pos[:,0])*1e3,1),'photos',len(nm))
_c={}
def img3(f):
    if f not in _c:
        a=cv2.imread(SC+f); w=1920; _c[f]=cv2.resize(a,(w,a.shape[0]*w//a.shape[1]),interpolation=cv2.INTER_AREA).astype(np.float32)
    return _c[f]
G=lambda a,s: cv2.GaussianBlur(a,(0,0),s/PX)
def warp(X,N,i):
    V=t[i]-X; d=np.linalg.norm(V,axis=2); c=(V@N)/d; u,v,z=proj(X,R[i],t[i],K); im=img3(nm[i]); s=im.shape[1]/1280; u=(u+.5)*s-.5; v=(v+.5)*s-.5
    M=(c>.3)&(z>.05)&(u>3)&(v>3)&(u<im.shape[1]-4)&(v<im.shape[0]-4)
    return cv2.remap(im,u.astype(np.float32),v.astype(np.float32),cv2.INTER_LINEAR),M,float(np.median(c)),float(np.median(d)/(K[0]*s)*1e3)
def g1(a): return a@np.float32([.114,.587,.299]) if a.shape[-1]==3 else a
def ncc(a,b,M,s=.0025):   # 局所の相関（窓 σ2.5 mm）
    a=g1(a);b=g1(b);m=M.astype(np.float32);w=G(m,s)+1e-6;f=lambda x:G(x*m,s)/w
    ma,mb=f(a),f(b);va=f(a*a)-ma**2;vb=f(b*b)-mb**2;c=f(a*b)-ma*mb
    return float((c/np.sqrt((va+1)*(vb+1)))[M].mean())
def lowd(a,b,M): # ぼかした色の差
    m=M.astype(np.float32)[...,None];return float(np.abs(G(a*m[...,0:1],.004)-G(b*m[...,0:1],.004))[M].mean())
def sh(a,dx,dy): return cv2.warpAffine(a,np.float32([[1,0,dx],[0,1,dy]]),(a.shape[1],a.shape[0]),borderMode=cv2.BORDER_REPLICATE)
if __name__=='__main__':
  rng=np.random.default_rng(0)
  for i,j,s in ((1,1,'top'),(0,0,'side-'),(0,1,'side+'),(2,0,'z-'),(2,1,'z+')):
    X,N,_,_=face(ax,pos,i,j); D={}
    for k in range(len(nm)):
        I,M,c,r=warp(X,N,k)
        if c>.35 and M.mean()>.5: D[k]=(I,M,c,r)
    ks=sorted(D)
    if len(ks)<8: print(s,'few',len(ks)); continue
    tr=[k for n,k in enumerate(ks) if n%4!=1]; te=[k for n,k in enumerate(ks) if n%4==1]
    L={k:G(D[k][0]*D[k][1][...,None],.004)/(G(D[k][1].astype(np.float32),.004)[...,None]+1e-4) for k in tr}
    # 1 枚：全体が写り、明るさが中央値に近く、正面（アプリの選び方に近い）
    lum={k:g1(L[k]) for k in tr}; med=np.median(np.stack([lum[k] for k in tr]),0)
    full=[k for k in tr if D[k][1].mean()>.95] or tr
    one=min(full,key=lambda k:np.abs(lum[k]-med).mean()/8+4*np.sqrt(1/D[k][2]**2-1)-2*np.log(1/D[k][3]))
    H={k:np.where(D[k][1][...,None],D[k][0]-L[k],0) for k in tr}; W={k:(cv2.erode(D[k][1].astype(np.uint8),np.ones((9,9)))*(D[k][2]/D[k][3])**2).astype(np.float32) for k in tr}
    # ずれ合わせ：明るさの細部で。基準は全体の重み付き平均、3 回
    h={k:G(g1(H[k]),.0004) for k in tr}; sd={k:np.sqrt((h[k][W[k]>0]**2).mean())+.3 for k in tr}; mx={k:cv2.createCLAHE if 0 else np.clip(h[k]/sd[k],-4,4) for k in tr}
    off={k:(0,0,0) for k in tr}
    for _ in range(3):
        A={k:sh(mx[k],*off[k][:2]) for k in tr}; B={k:sh(W[k],*off[k][:2]) for k in tr}; S=sum(A[k]*B[k] for k in tr); w=sum(B.values())
        for k in tr:
            r=(S-A[k]*B[k])/np.maximum(w-B[k],1e-6); q=shift(mx[k],W[k],r.astype(np.float32),w-B[k])
            if q[2]: off[k]=q
    ok=[k for k in tr if off[k][2]]
    base=np.percentile(np.stack([np.where(D[k][1][...,None],L[k],np.nan) for k in tr]),50,axis=0) if 0 else np.nanmedian(np.stack([np.where(D[k][1][...,None],L[k],np.nan) for k in tr]),0)
    def fuse2(ks_,al):
        n=0;d=0
        for k in ks_:
            q=off[k] if al else (0,0,0); w=sh(W[k],*q[:2])[...,None]; n=n+w*sh(H[k],*q[:2]); d=d+w
        return n/np.maximum(d,1e-6)
    # 外れ値を除いた平均：細部の中央値から離れた写真（手前の物・動く反射）を除く
    top=sorted(tr,key=lambda k:-W[k].max())[:24]
    st=np.stack([np.where(W[k][...,None]>0,H[k],np.nan) for k in top]).astype(np.float32); ww=np.stack([W[k] for k in top])[...,None]
    md=np.nanmedian(st,0); ad=np.nanmedian(np.abs(g1(st)-g1(md)),0)*1.48+.5
    keep=(np.abs(g1(st)-g1(md))<2*ad)[...,None]; z=ww*keep; f=np.nansum(np.nan_to_num(st)*z,0)/np.maximum(z.sum(0),1e-6)
    # 写真ごとの食い違い（窓 2 mm の強さ）の中央値：平らでない所はどの写真でも大きい
    E=[];Q=[]
    for n_,k in enumerate(top):
        m=(W[k]>0).astype(np.float32); r=g1(np.nan_to_num(st[n_]))-g1(f); lp=G(r*m,.0006); E.append(np.where(m>0,np.sqrt(G(lp*lp,.002)),np.nan))
    e=np.nanmedian(np.stack(E),0); a=np.clip((T1-e)/(T1-T0),0,1); a=G(cv2.erode(a.astype(np.float32),np.ones((7,7))),.0015)[...,None]
    fl=base+f
    cand={'one':D[one][0],'mean':base+fuse2(tr,0),'clip':fl,'mix':base+a*f+(1-a)*H[one]}
    print('   e pct',np.round(np.nanpercentile(e,[10,50,90,99]),2),'a mean %.2f'%a.mean()); cv2.imwrite(s+'_a.png',a*255)
    print(s,'train',len(tr),'aligned',len(ok),'test',len(te),'one=',nm[one],'shift med mm %.2f'%(np.median([np.hypot(*off[k][:2]) for k in ok])*PX*1e3 if ok else 0))
    Mone=D[one][1]
    for n,c in cand.items():
        c=np.nan_to_num(c).astype(np.float32);a=[];b=[];e=[]
        for k in te:
            M=D[k][1]&Mone; hk=np.where(M,g1(D[k][0]-G(D[k][0],.004)),0); hc=np.where(M,g1(c-G(c,.004)),0)
            q=shift(hc.astype(np.float32),M.astype(np.float32),hk.astype(np.float32),M.astype(np.float32)); a.append(ncc(c,D[k][0],M)); b.append(ncc(sh(c,*q[:2]),D[k][0],M)); e.append(lowd(c,D[k][0],M))
        print('  %-9s ncc %.3f  ncc(aligned) %.3f  lowfreq diff %.1f  detail sd %.2f'%(n,np.mean(a),np.mean(b),np.mean(e),float((g1(c)-G(g1(c),.002))[Mone].std())),flush=True)
        cv2.imwrite('%s_%s.png'%(s,n),c.clip(0,255).astype(np.uint8))

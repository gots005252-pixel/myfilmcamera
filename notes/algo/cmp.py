import sys; sys.path.insert(0,'/home/claude/bench/cv410')
import cv2,numpy as np,time,glob
cv2.setNumThreads(1); o=sys.argv[1]; n=int(sys.argv[2])
def rf(p,t='>f4'): return np.fromfile(p,t).astype(np.float32)
G=[];K=[];tc=[];tb=[];kc=[];C=[]
s=cv2.SIFT_create(5000,3,0.02,10,1.6)
for i in range(n):
    w,h=map(int,open(f'{o}/{i}.wh').read().split()); g=rf(f'{o}/{i}.gray').reshape(h,w); G.append(g)
    u=np.clip(g*255+.5,0,255).astype(np.uint8)
    if i==0: s.detectAndCompute(u,None)
    t=time.time(); k,d=s.detectAndCompute(u,None); tc.append((time.time()-t)*1e3)
    d=d/ d.sum(1,keepdims=True); d=np.sqrt(d); C.append((np.float32([q.pt for q in k]),d))
    t=time.time(); b=cv2.GaussianBlur(g,(11,11),1.6,borderType=cv2.BORDER_REPLICATE); tb.append((time.time()-t)*1e3)
    K.append((rf(f'{o}/{i}.kp').reshape(-1,2),rf(f'{o}/{i}.des').reshape(-1,128)))
def mut(a,b,r=.8):
    m=cv2.BFMatcher(cv2.NORM_L2); t=time.time(); x=m.knnMatch(a,b,2); y=m.knnMatch(b,a,2); e=(time.time()-t)*1e3
    f={p.queryIdx:p.trainIdx for p,q in x if p.distance<r*q.distance}; g={p.queryIdx:p.trainIdx for p,q in y if p.distance<r*q.distance}
    return np.array([(i,j) for i,j in f.items() if g.get(j)==i]).reshape(-1,2),e
def inl(a,b,m):
    if len(m)<8: return 0,0
    t=time.time(); F,k=cv2.findFundamentalMat(a[m[:,0]],b[m[:,1]],cv2.USAC_MAGSAC,1.0,.999,2000); return int(k.sum()) if k is not None else 0,(time.time()-t)*1e3
print('cv sift ms %.0f  blur float %.2f'%(np.median(tc),np.median(tb)),'n cv',[len(c[0]) for c in C],'n k',[len(c[0]) for c in K])
for i in range(n-1):
    r=[]
    for S in (K,C):
        m,e=mut(S[i][1],S[i+1][1]); q,f=inl(S[i][0],S[i+1][0],m); r.append(f'match {len(m)} magsac_in {q} ({100*q/max(1,len(m)):.0f}%) match_ms {e:.0f} magsac_ms {f:.1f}')
    print(i,'K:',r[0],'| CV:',r[1])

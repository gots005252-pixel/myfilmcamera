import sys; sys.path.insert(0,'/home/claude/bench/cv410')
import cv2,numpy as np
# 2 倍拡大の影響を分ける：OpenCV の点のうち、拡大した段（octave -1）でしか出ない細かい点を除いて比べる
for o in 'FMSRA':
    s=cv2.SIFT_create(0,3,0.02,10,1.6); r=[]
    for i in range(6):
        w,h=map(int,open(f'out_{o}/{i}.wh').read().split()); g=np.fromfile(f'out_{o}/{i}.gray','>f4').reshape(h,w)
        k,d=s.detectAndCompute(np.clip(g*255+.5,0,255).astype(np.uint8),None); oc=np.array([(q.octave&255)-(256 if (q.octave&255)>127 else 0) for q in k])
        d=np.sqrt(d/d.sum(1,keepdims=True)); p=np.float32([q.pt for q in k]); sel=oc>=0; kk=np.fromfile(f'out_{o}/{i}.kp','>f4').astype(np.float32).reshape(-1,2); kd=np.fromfile(f'out_{o}/{i}.des','>f4').astype(np.float32).reshape(-1,128)
        r.append(((kk,kd),(p[sel],d[sel])))
    m=cv2.BFMatcher(); tot=[[0,0,0],[0,0,0]]
    for i in range(5):
        for v in (0,1):
            a,b=r[i][v],r[i+1][v]; x=m.knnMatch(a[1],b[1],2); y=m.knnMatch(b[1],a[1],2)
            f={p.queryIdx:p.trainIdx for p,q in x if p.distance<.8*q.distance}; g={p.queryIdx:p.trainIdx for p,q in y if p.distance<.8*q.distance}; M=np.array([(i_,j) for i_,j in f.items() if g.get(j)==i_])
            if len(M)<8: continue
            _,k=cv2.findFundamentalMat(a[0][M[:,0]],b[0][M[:,1]],cv2.USAC_MAGSAC,1.0,.999,2000); tot[v][0]+=len(M); tot[v][1]+=int(k.sum())
    print(o,'own match/in',tot[0][:2],'%.0f%%'%(100*tot[0][1]/tot[0][0]),'| cv without 2x layer',tot[1][:2],'%.0f%%'%(100*tot[1][1]/tot[1][0]),'pts',np.mean([len(q[0][0]) for q in r]).round(),np.mean([len(q[1][0]) for q in r]).round())

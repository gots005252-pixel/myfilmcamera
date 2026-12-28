# 前面に平行な面を深さごとに動かし、12枚の写真（真上寄り）を重ねる。網の細かい成分と、網を消した大きな明暗を別々に比べる
from com import *
o=Rec('スピーカー');v=np.load('w/veil.npz');C,n,ex,ey=v['C'],v['n'],v['ex'],v['ey'];S=480;half=.054;g=np.linspace(-half,half,S);X,Y=np.meshgrid(g,-g)
D=o.D;K0=o.K;cand=[]
for i in range(len(o.P)):
    d=o.t[i]-C;r=np.linalg.norm(d);c=d@n/r;cand.append((c>.75 and r<.7,c,r,i))
use=[c for c in cand if c[0]];print('使える写真',len(use));use=sorted(use,key=lambda c:c[2])[:14]
import json
I=[]
for _,c,r,i in use: im=cv2.cvtColor(cv2.imread(D+o.P[i][0]),cv2.COLOR_BGR2GRAY).astype(np.float32);I.append((i,cv2.createCLAHE(4,(8,8)).apply(im.astype(np.uint8)).astype(np.float32),im.shape[1]/W))
rad=np.hypot(X,Y);R=[('キャップ r<12mm',rad<.012),('コーン r15-30mm',(rad>.015)&(rad<.030)),('コーン外側 r30-45mm',(rad>.030)&(rad<.045))]
Z=np.arange(6,-40,-1.)/1000;cur={k:{r[0]:[] for r in R} for k in('網','奥')};img={}
for z in Z:
    st=[]
    for i,im,k in I:
        P=C+X[...,None]*ex+Y[...,None]*ey+z*n;u,w_,_=o.proj(P,i);st.append(cv2.remap(im,((u+.5)*k-.5).astype(np.float32),((w_+.5)*k-.5).astype(np.float32),cv2.INTER_CUBIC))
    st=np.stack(st);px=2*half/S*1000   # mm/画素
    fine=np.stack([a-cv2.GaussianBlur(a,(0,0),1.0/px) for a in st]);e=np.ones((int(3/px)|1,)*2);back=np.stack([cv2.GaussianBlur(cv2.erode(a,e),(0,0),1.2/px) for a in st]);back=np.stack([a-cv2.GaussianBlur(a,(0,0),7/px) for a in back])
    img[round(z*1000)]=st.mean(0)
    for nm,A in(('網',fine),('奥',back)):
        for r,m in R:
            a=A[:,m];a=a-a.mean(1,keepdims=True);a/=np.sqrt((a*a).sum(1,keepdims=True))+1e-6;c=a@a.T;cur[nm][r].append(np.median(c[np.triu_indices(len(a),1)]))
for nm in cur:
    for r in cur[nm]: a=np.array(cur[nm][r]);print(nm,r,'いちばん合う深さ %d mm 一致 %.2f'%(round(Z[a.argmax()]*1000),a.max()),'｜',' '.join('%d:%.2f'%(round(Z[j]*1000),a[j]) for j in range(0,len(Z),4)))
pickle.dump((Z,cur,img),open('w/v2.pkl','wb'))

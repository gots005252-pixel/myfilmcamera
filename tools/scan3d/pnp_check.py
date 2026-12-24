# 序盤(<190s)の写真を ARCore の姿勢で三角測量 → 終盤の写真を PnP。BA も prior も使わない
import json,cv2,numpy as np
S='/home/claude/scan/Scan_20261224_220745'
A=json.load(open(S+'/scan.json'));F=json.load(open('fixed/scan.json'));k=A['colorIntrinsics'];print(k,A['box'])
t0=min(int(l.split()[0]) for l in open(S+'/rec_poses.txt') if l[0]!='#')
K=np.array([[k['fx'],0,k['cx']],[0,k['fy'],k['cy']],[0,0,1.]])
ph=F['photos'];pa=A['photos'];n=len(ph);t=np.array([(p['timeNs']-t0)/1e9 for p in ph])
R=[np.array(p['R'],float).reshape(3,3) for p in ph];C=np.array([p['t'] for p in ph]);Ca=np.array([p['t'] for p in pa])
sf=cv2.SIFT_create(2500);ft=[]
for p in ph:
  g=cv2.imread(S+'/photos/'+p['file'].split('/')[-1],0);kp,d=sf.detectAndCompute(cv2.resize(g,None,fx=.5,fy=.5,interpolation=3),None)
  ft.append((np.array([x.pt for x in kp])*2+.5,d))
fl=lambda:cv2.FlannBasedMatcher(dict(algorithm=1,trees=4),dict(checks=48))
def M(i,j):
  m=[a for a,b in fl().knnMatch(ft[i][1],ft[j][1],2) if a.distance<.75*b.distance];return np.array([(a.queryIdx,a.trainIdx) for a in m]).reshape(-1,2)
Pm=[K@np.hstack([r.T,(-r.T@c)[:,None]]) for r,c in zip(R,C)]
ang=lambda i,j:np.degrees(np.arccos(np.clip(R[i][:,2]@R[j][:,2],-1,1)))
early=[i for i in range(n) if t[i]<190];cache={}
def pts(i):
  if i in cache:return cache[i]
  X={}
  js=sorted((j for j in early if j!=i and 4<ang(i,j)<25 and np.linalg.norm(C[i]-C[j])>.03),key=lambda j:np.linalg.norm(C[i]-C[j]))[:3]
  for j in js:
    m=M(i,j)
    if len(m)<15:continue
    a=ft[i][0][m[:,0]];b=ft[j][0][m[:,1]];x=cv2.triangulatePoints(Pm[i],Pm[j],a.T,b.T);x=(x[:3]/x[3]).T
    def e(q,z):
      y=np.c_[z,np.ones(len(z))]@Pm[q].T;return y[:,:2]/y[:,2:],y[:,2]
    ea,za=e(i,x);eb,zb=e(j,x);ok=(np.linalg.norm(ea-a,axis=1)<2)&(np.linalg.norm(eb-b,axis=1)<2)&(za>0)&(zb>0)
    for q,v in zip(m[ok,0],x[ok]):X.setdefault(q,v)
  cache[i]=X;return X

early=[i for i in range(n) if t[i]<300]   # 240〜300 s は上の検査で確認済みなので基準に加える
box=np.array(A['box']['center']);print('t el dist | 一致点 | 画像だけ(全体)の解: 内点 dy | ARCore近くから解いた解: 内点 dx dy dz | アプリ座標のままの内点(12px) ARCoreの内点(12px)')
out=[]
for q in range(n):
  if t[q]<300:continue
  near=sorted((i for i in early if ang(i,q)<35),key=lambda i:np.linalg.norm(C[i]-C[q]))[:10];o=[];u=[]
  for i in near:
    X=pts(i)
    for a,b in M(i,q) if X else []:
      if a in X:o.append(X[a]);u.append(ft[q][0][b])
  v=C[q]-box;el=np.degrees(np.arctan2(v[1],np.hypot(v[0],v[2])))
  if len(o)<20:print('%.1f el %.0f 一致点不足 %d'%(t[q],el,len(o)));continue
  o=np.array(o);u=np.array(u)
  pr=lambda c:(lambda y:np.where(y[:,2:]>0,y[:,:2]/y[:,2:],1e9))(np.c_[o,np.ones(len(o))]@(K@np.hstack([R[q].T,(-R[q].T@c)[:,None]])).T)
  na=(np.linalg.norm(pr(C[q])-u,axis=1)<12).sum();nb=(np.linalg.norm(pr(Ca[q])-u,axis=1)<12).sum()
  ok,rv,tv,inl=cv2.solvePnPRansac(o,u,K,None,reprojectionError=4,iterationsCount=5000,flags=cv2.SOLVEPNP_EPNP);g=(0,0)
  if ok and inl is not None:r=cv2.Rodrigues(rv)[0];g=(len(inl),1000*(C[q]-(-r.T@tv)[:,0])[1])
  # ARCore の姿勢から、しきい値を狭めながら
  rv=cv2.Rodrigues(R[q].T)[0];tv=(-R[q].T@C[q])[:,None]
  for th in(60,30,15,8,4,4):
    e=np.linalg.norm(cv2.projectPoints(o,rv,tv,K,None)[0][:,0]-u,axis=1);w=e<th
    if w.sum()<12:break
    rv,tv=cv2.solvePnPRefineLM(o[w],u[w],K,None,rv,tv)
  r=cv2.Rodrigues(rv)[0];d=1000*(C[q]-(-r.T@tv)[:,0]);l=(np.linalg.norm(cv2.projectPoints(o,rv,tv,K,None)[0][:,0]-u,axis=1)<4).sum()
  out.append((t[q],l,*d));print('%.1f el %.0f d %.2f | %d | %d %.0f | %d %.1f %.1f %.1f | %d %d'%(t[q],el,np.linalg.norm(v),len(o),*g,l,*d,nb,na))
x=np.array(out);g=x[x[:,1]>=30];print('内点30以上',len(g),'/',len(x),'ARCore−画像 |y| 中央 %.1f 最大 %.1f'%(np.median(abs(g[:,3])),abs(g[:,3]).max()))

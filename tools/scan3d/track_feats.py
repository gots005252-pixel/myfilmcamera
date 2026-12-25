"""TrackTool の入力を作る：track_feats.py <Scan（姿勢 raw）> <Scan（姿勢 ref）> <out> [step:<秒>:<x,y,z mm>:<向き°> | ramp:<秒>:<x,y,z mm/写真>:<枚数> …]
step は見失って戻った場合（suspect の合図つき、jump は合図なし）。特徴点はアプリと同じ：幅 960・ORB 1500"""
import sys,json,struct,os,cv2,numpy as np
A,B,O=sys.argv[1:4]; a=json.load(open(A+'/scan.json')); b=json.load(open(B+'/scan.json')); k=a['colorIntrinsics']; s=960/k['width']
cache='/tmp/track_%s.npz'%os.path.basename(os.path.realpath(A+'/photos/..')); ph=a['photos']
if os.path.exists(cache): z=np.load(cache,allow_pickle=True); F=list(z['f'])
else:
  orb=cv2.ORB_create(1500); F=[]
  for p in ph:
    g=cv2.imread(A+'/photos/'+p['file'].split('/')[-1],0); h=round(g.shape[0]*960/g.shape[1]); kp,d=orb.detectAndCompute(cv2.resize(g,(960,h),interpolation=cv2.INTER_AREA),None)
    F.append((np.array([q.pt for q in kp],np.float32).reshape(-1,2),d if d is not None else np.zeros((0,32),np.uint8)))
  o=np.empty(len(F),object); o[:]=F; np.savez(cache,f=o)
fx,fy,cx,cy=k['fx']*s,k['fy']*s,k['cx']*s-.5,k['cy']*s-.5; t0=ph[0]['timeNs']
ry=lambda w:np.array([[np.cos(w),0,np.sin(w)],[0,1,0],[-np.sin(w),0,np.cos(w)]])
with open(O,'wb') as f:
  f.write(struct.pack('>f3ffi',fx,*a['box']['center'],a['box']['size'],len(ph))); done=set(); cnt={}
  for i,(p,q) in enumerate(zip(ph,b['photos'])):
    R=np.array(p['R'],float).reshape(3,3); t=np.array(p['t'],float); sus=0; T=(p['timeNs']-t0)/1e9
    for e in sys.argv[4:]:
      c=e.split(':'); v=np.array([float(x) for x in c[2].split(',')])/1000
      if T<float(c[1]): continue
      if c[0]=='ramp': cnt[e]=min(cnt.get(e,0)+1,int(c[3])); t=t+v*cnt[e]
      else:
        w=ry(np.radians(float(c[3]))); R=w@R; t=w@t+v
        if e not in done: done.add(e); sus=int(c[0]=='step')
    f.write(struct.pack('>12f',*R.ravel(),*t)); f.write(struct.pack('>12f',*q['R'],*q['t']))
    xy,d=F[i]; f.write(struct.pack('>ii',sus,len(xy))); n=np.stack([(xy[:,0]-cx)/fx,(xy[:,1]-cy)/fy],1)
    if os.environ.get('K'): # 歪みを戻す：K=k1,k2
      k1,k2=map(float,os.environ['K'].split(',')); u=n.copy()
      for _ in range(4): r=(u**2).sum(1,keepdims=True); u=n/(1+k1*r+k2*r*r)
      n=u
    f.write(n.astype('>f4').tobytes()); f.write(d.astype(np.uint8).tobytes())

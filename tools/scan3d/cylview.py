import sys,re,pickle,numpy as np,cv2
src=open(__file__.replace('cylview','cyl')).read(); a=src.index("with ThreadPoolExecutor(2)"); m0=src.index("def basis(d)"); m1=src.index("def gather"); m2=src.index("TOL=6"); m3=src.index("good=[]\n")
pk,out,n,which=sys.argv[4],sys.argv[5],int(sys.argv[6]),[int(x) for x in sys.argv[7].split(',')]; sys.argv=sys.argv[:4]
exec(src[:a]); f=K[0]; h=lambda a:np.c_[a,np.ones(len(a))]; exec(src[m0:m1]); exec(src[m2:m3])
rows=[]
for q in which:
  z=pickle.load(open(pk,'rb'))[q]; o,vis=measure(z['x0'],z['d'],z['r'],z['ext']); row=[]
  for i in [vis[k] for k in np.linspace(0,len(vis)-1,n).astype(int)]:
    im=cv2.imread(scan+'/'+names[i]); s=im.shape[1]/W; U=[proj(i,limb(i,z['x0'],z['d'],z['r'],sg,np.linspace(*z['ext'],20)))[0] for sg in(1,-1)]
    p=(U[0]+U[1])/2; c=p.mean(0); e=p[-1]-p[0]; L=np.hypot(*e); e=e/L; g=460/L; A=np.array([[e[0]*g,e[1]*g],[-e[1]*g,e[0]*g]]); T=A@c; M=np.c_[A/s,[250-T[0],75-T[1]]]; cr=cv2.warpAffine(im,M,(500,150),flags=1); cr=np.clip(cr*1.25,0,255).astype(np.uint8); cl=cr.copy()
    tr=lambda u:(u@A.T-T+[250,75])
    for u in U: cv2.polylines(cl,[np.round(tr(u)*8).astype(np.int32)],False,(0,0,255),1,cv2.LINE_AA,3)
    for t in o:
      if t[0]==i: cv2.line(cl,*[tuple(int(v) for v in np.round(tr(x[None])[0])) for x in (t[2],t[3])],(0,255,255),1)
    cv2.putText(cl,names[i][7:11],(3,14),0,.45,(0,255,0),1); row.append(np.vstack([cr,cl]))
  rows.append(np.vstack([np.hstack(row[k:k+4]) for k in range(0,n,4)]))
cv2.imwrite(out,np.vstack(rows))

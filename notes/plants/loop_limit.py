exec(open('lay.py').read())
vt=views(VT,TF);kn=np.zeros((101,101,3),np.float32);nz_=np.random.default_rng(1).normal(0,1,(400,400,3)).astype(np.float32);nz_=cv2.GaussianBlur(nz_,(0,0),.6)*11;gn=cv2.GaussianBlur(nz_@np.array([.114,.587,.299],np.float32),(0,0),.6).std();print('雑音（灰色、明るさ 90 のとき） %.1f 階調'%gn)
A=[]
for i in np.nonzero(hold)[0]:
    q=CD[i];q=q[obj[i][q[:,1],q[:,0]]];D_,NN,nd=hints(i,q,vt[0],vt[1],False);js=NB8[i];o=[]
    for cu,jn in((False,6),(True,8)): s,z,su,ma_,tx,co=lsr(I,R,t,k4,i,js[:jn],q,D_,NN,nd,0.,STEP,3,CL[i],25.,vt[0],cu,.35,.004);o.append(s)
    zc=vt[0][i][q[:,1],q[:,0]];X=lift(i,q,zc);se=np.zeros(len(q),int)
    for j in js: p=(X-t[j])@R[j];u=np.round(K[0]*p[:,0]/p[:,2]+K[2]).astype(int);v=np.round(K[1]*p[:,1]/p[:,2]+K[3]).astype(int);g=(u>=0)&(v>=0)&(u<W)&(v<H);se[g]+=np.abs(vt[0][j][v[g],u[g]]-p[g,2])<.003
    zz=np.stack([vt[0][i][q[:,1]+b,q[:,0]+a] for a in(-3,0,3) for b in(-3,0,3)],1);mix=(np.ptp(zz,1)>.008);lum=cv2.GaussianBlur(cv2.cvtColor(G[i],cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),2)[q[:,1],q[:,0]];sn=gn*np.sqrt(np.clip(lum,8,255)/90);sig=np.maximum(tx**2-sn**2,0);A.append(np.c_[o[0],o[1],tx,se,mix,lum,sig/(sig+sn**2)])
a=np.concatenate(A);np.save('/tmp/limit.npy',a);k=a[:,2]>1;a=a[k];o0,o1=a[:,0]>.75,a[:,1]>.75
print('正解の形・求めた撮影位置で：一致 今の照合 %.0f%% → 層ごとの照合 %.0f%%（調べた画素 %d）'%(100*o0.mean(),100*o1.mean(),len(a)))
c1=a[:,3]<3;c2=~c1&(a[:,5]>245);c3=~c1&~c2&(a[:,6]<.75);c4=~c1&~c2&~c3&(a[:,4]>0);c5=~(c1|c2|c3|c4)
for nme,c in(('相手の写真 3 枚に写らない（物陰）',c1),('白飛び',c2),('模様が雑音より弱い',c3),('窓に手前と奥が混ざる',c4),('それ以外（見えて模様もある）',c5)): print('  %s：全体の %.0f%%、一致 今 %.0f%% → 層ごと %.0f%%'%(nme,100*c.mean(),100*o0[c].mean(),100*o1[c].mean()))
# 誤って一致する割合：8 mm 奥・手前にずらした面
for dz in(-.008,.008):
    f=[]
    for i in np.nonzero(hold)[0][::2]:
        q=CD[i];q=q[obj[i][q[:,1],q[:,0]]];D_,NN,nd=hints(i,q,vt[0],vt[1],False)
        f.append([(lsr(I,R,t,k4,i,NB8[i][:jn],q,D_+dz,NN,nd,0.,STEP,3,CL[i],25.,vt[0],cu,.35,.004)[0]>.75).mean() for cu,jn in((False,6),(True,8))])
    print('  %+.0f mm ずらした面が一致してしまう割合 今 %.0f%% 層ごと %.0f%%'%(dz*1e3,*100*np.mean(f,0)))

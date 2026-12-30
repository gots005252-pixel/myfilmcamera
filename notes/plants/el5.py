# 5) 選び直し：輪郭の点＋素材の色＋写真の切り分けとの重なり（正解は採点だけに使う）
s=open('el4.py').read();exec(s[:s.index("if __name__=='__main__':")]);OUT=pickle.load(open('/tmp/el4.pkl','rb'))
BY={int(i):[k for k,p in enumerate(PR) if p['v']==i] for i in UV};TB={i:KT(np.array([[PR[k]['x']+PR[k]['m'].shape[1]/2,PR[k]['y']+PR[k]['m'].shape[0]/2] for k in BY[i]])) for i in BY}
def miou(a,b):
    x0=max(a[0],b[0]);y0=max(a[1],b[1]);x1=min(a[0]+a[2].shape[1],b[0]+b[2].shape[1]);y1=min(a[1]+a[2].shape[0],b[1]+b[2].shape[0])
    if x1<=x0 or y1<=y0: return 0.
    n_=(a[2][y0-a[1]:y1-a[1],x0-a[0]:x1-a[0]]&b[2][y0-b[1]:y1-b[1],x0-b[0]:x1-b[0]]).sum();return n_/(a[3]+b[3]-n_)
def extra(o,a,mc,cs):
    x=o['X'][a];q,L=build(x,o['mu'],o['B'],o['o0'][a],o['o0'][a]);A,oc=pose(x,o['R0'][a],o['o0'][a]);c=q*L;h=x[11]*4*c[:,0]**2/L+x[12]*16*c[:,1]**2/L-(x[11]+x[12])*L*.3;Q=oc+np.c_[c,h]@A.T;P_=o['P'][a][::7];io=[];co=[]
    for i in BY:
        d=Q.mean(0)-t[i];d/=np.linalg.norm(d)
        if abs(d@A[:,2])<.35: continue
        p=(P_-t[i])@R[i];u=(K[0]*p[:,0]/p[:,2]+K[2]+.5).astype(int);v=(K[1]*p[:,1]/p[:,2]+K[3]+.5).astype(int)
        if u.min()<3 or v.min()<3 or u.max()>W-4 or v.max()>H-4: continue
        zs=ZS[i][v,u];vi=~((zs>0)&(zs<p[:,2]-.005))
        if vi.mean()<.7: continue
        co.append((np.linalg.norm((ab[i][v[vi],u[vi]][:,1:]-mc)/cs,axis=1)<3).mean())
        p=(Q-t[i])@R[i];U=np.c_[K[0]*p[:,0]/p[:,2]+K[2],K[1]*p[:,1]/p[:,2]+K[3]];mn=U.min(0);mx=U.max(0);og=np.floor(mn).astype(int);m=np.zeros(tuple((np.ceil(mx)-og+2).astype(int)[::-1]),np.uint8);cv2.fillPoly(m,[np.round(U-og).astype(np.int32)],1);aa=(og[0],og[1],m,int(m.sum()));b=0
        for k in TB[i].query_ball_point((mn+mx)/2,max(4,.3*np.sqrt(aa[3]))): g=PR[BY[i][k]];b=max(b,miou(aa,(g['x'],g['y'],g['m'],g['a']))) if min(aa[3],g['a'])/max(aa[3],g['a'])>b else b
        io.append(b)
    if len(io)<3: return 0,0,len(io)
    io=np.sort(io)[::-1];return io[:max(3,int(.6*len(io)))].mean(),np.median(co),len(io)
ANY=[samp(TV[k],T[c+'|T'],30000) for k,c in enumerate(cl)];AT=KT(np.concatenate(ANY));RES=[]
for o in OUT:
    c=CLS[o['ci']];mc,cs=c['mc'],np.maximum(c['cs'],3.);F=np.array([extra(o,a,mc,cs) for a in range(len(o['X']))]);S=o['S'];J=o['J'];g=np.array([j[1] for j in J]);print('要素 %d：正しい候補／そうでない候補の平均　輪郭 %.2f/%.2f 重なり %.2f/%.2f 色 %.2f/%.2f'%(o['ci']+1,S[g].mean(),S[~g].mean(),F[g,0].mean(),F[~g,0].mean(),F[g,1].mean(),F[~g,1].mean()))
    Y=np.where(F[:,1]>.6,F[:,0]+.5*S,-1);best=None
    for tq in(.7,.8,.9,1.,1.1):
        kp=select(o['P'],Y,tq,.35);rep_('重なり＋輪郭 %.1f'%tq,kp,J,Y)
        if tq==.9: best=kp
    d=AT.query(np.array([o['P'][a].mean(0) for a in best if not J[a][1]]))[1]//30000;print('   しきい値 0.9 で外れた物の場所',{cl[k]:int((d==k).sum()) for k in range(len(cl))});RES.append((o,best,Y,F))
pickle.dump(RES,open('/tmp/el5.pkl','wb'))
# 図
i=min(range(N),key=lambda i:0 if i==8 else 1);im=[]
for i in(8,20):
    b=[int(x) for x in box(i)];cr=np.s_[b[2]:b[3],b[0]:b[1]];z0=rast((VS-t[i])@R[i],FS,*K[:4],W,H);nn=np.cross(VS[FS[:,1]]-VS[FS[:,0]],VS[FS[:,2]]-VS[FS[:,0]])@R[i];nn/=np.linalg.norm(nn,axis=1)[:,None]+1e-12;cc=np.abs(nn@np.array([.4,-.5,-.77]));sh=cv2.merge([np.where(z0[1]>=0,40+140*cc[np.maximum(z0[1],0)],20).astype(np.uint8)]*3);zz=np.where(np.isfinite(z0[0]),z0[0],9.);bf=np.full((H,W),9.);ph=cv2.convertScaleAbs(den(i),alpha=1.4);rc=np.random.default_rng(3)
    for (o,best,Y,F),hue in zip(RES[:1],(60,)):
        for a in best:
            col=cv2.cvtColor(np.uint8([[[rc.integers(0,180),200,255]]]),cv2.COLOR_HSV2BGR)[0,0];p=(o['P'][a]-t[i])@R[i];u=(K[0]*p[:,0]/p[:,2]+K[2]+.5).astype(int);v=(K[1]*p[:,1]/p[:,2]+K[3]+.5).astype(int);g=(u>0)&(v>0)&(u<W-1)&(v<H-1);nz=abs(np.linalg.svd(o['P'][a][::5]-o['P'][a].mean(0))[2][2]@R[i].T@np.array([.4,.7,.5]))
            for uu,vv,q in zip(u[g],v[g],p[g,2]):
                for dx in(0,1):
                    for dy in(0,1):
                        if q<bf[vv+dy,uu+dx] and q<zz[vv+dy,uu+dx]+.006: bf[vv+dy,uu+dx]=q;sh[vv+dy,uu+dx]=(col*(.6+.4*nz)).astype(np.uint8)
    im.append(cv2.resize(np.hstack([ph[cr],sh[cr]]),(1600,int(1600*(b[3]-b[2])/(2*(b[1]-b[0])))),interpolation=cv2.INTER_AREA))
cv2.imwrite('leaf_split.jpg',np.vstack(im),[1,88])

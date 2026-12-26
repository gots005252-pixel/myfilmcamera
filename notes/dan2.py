exec(open('w/sec.py').read().split("ims=[]")[0])
W,H=[int(v) for v in open(sys.argv[1]+'/cam.txt').readline().split()[:2]]; N=90; raw=np.fromfile(sys.argv[1]+'/raw.bin','>f4').reshape(N,H,W); fin=np.fromfile(sys.argv[1]+'/fin.bin','>f4').reshape(N,H,W)
cam=np.loadtxt(sys.argv[1]+'/cam.txt'); nb=[list(map(int,l.split())) for l in open(sys.argv[1]+'/nb.txt')]
O=np.loadtxt('h1/obs.txt'); im=O[:,0].astype(int); Y=O[:,3:]
def proj(k,Y):
    c=cam[k];R=c[6:15].reshape(3,3);q=(Y-c[15:18])@R; return c[2]*q[:,0]/q[:,2]+c[4],c[3]*q[:,1]/q[:,2]+c[5],q[:,2]
near=(np.abs(Y[:,0]-cen[0])<.33)&(np.abs(Y[:,2]-cen[2])<.43)
hd=np.zeros(len(Y),bool)
for c in C.values():
    o=np.array(c[:3])/1e3;d=np.array(c[3:6]);d/=np.linalg.norm(d);w=Y-o;t=w@d; hd|=(np.abs(np.linalg.norm(w-t[:,None]*d,axis=1)-c[6]/1e3)<.004)&(np.abs(t)<.13)
reg={'支柱':near&(Y[:,1]>.12)&(Y[:,1]<.5),'流しの底と縁':near&~hd&(Y[:,1]>.68)&(Y[:,1]<.75),'石の側面':near&~hd&(Y[:,1]>.6)&(Y[:,1]<.68),'手すり':hd,'蛇口・札':near&(Y[:,1]>.77)&(Y[:,1]<.9)}
for k in (0,40,80):
    c=cam[k];sz=.985
# 刻み：画素のずれ
st=[];dz=[]
for k in range(N):
    c=cam[k];R=c[6:15].reshape(3,3);t=c[15:18]
    g=np.array([[a,b,e] for a in(-1,1) for b in(-1,1) for e in(-1,1)])*.4922+np.array(json_c) if 0 else None
z0=raw[raw>0]; zmin,zmax=np.quantile(z0,.0005),np.quantile(z0,.9995)
for n,m in reg.items():
    r=[];f=[];zz=[]
    for k in range(N):
        s=m&(im==k)
        if not s.any(): continue
        u,v,z=proj(k,Y[s]); a=np.round(u).astype(int);b=np.round(v).astype(int);ok=(a>=0)&(b>=0)&(a<W)&(b<H)
        r+=list(raw[k,b[ok],a[ok]]);f+=list(fin[k,b[ok],a[ok]]);zz+=list(z[ok])
    r=np.array(r);f=np.array(f);zz=np.array(zz)
    if len(zz)<5: print(n,'観測',len(zz));continue
    er=(r-zz)*1e3;ef=(f-zz)*1e3;vr=r>0;vf=f>0
    print('%s：観測 %d 距離 %.2f m｜最初の深度 取れた %.0f%% うち 15mm以内 %.0f%%｜検査の後 残った %.0f%% うち15mm以内 %.0f%% 偏り %+.0f mm'%(n,len(zz),np.median(zz),100*vr.mean(),100*(np.abs(er[vr])<15).mean() if vr.any() else 0,100*vf.mean(),100*(np.abs(ef[vf])<15).mean() if vf.any() else 0,np.median(ef[vf]) if vf.any() else 0))
# 中身とみなした格子
h=open('dd/occ.txt').read().split();vx=float(h[0]);lo=np.array(h[1:4],int);nn=np.array(h[4:7],int);occ=np.fromfile('dd/occ.bin',np.int8).reshape(nn[2],nn[1],nn[0])
def vis(p):  # この点を通り越して奥が見えた写真・手前で止まった写真・深度なし
    a=b=c=0
    for k in range(N):
        u,v,z=proj(k,p[None]);x,y=int(round(u[0])),int(round(v[0]))
        if z[0]<.1 or not(0<=x<W and 0<=y<H): continue
        d=fin[k,y,x]
        if d<=0:c+=1
        elif d>z[0]+3*vx:a+=1
        else:b+=1
    return a,b,c
for n,c in C.items():
    o=np.array(c[:3])/1e3;d=np.array(c[3:6]);d/=np.linalg.norm(d);u=np.cross([0,1.,0],d);u/=np.linalg.norm(u);u*=np.sign(u@(cen-o))
    q=[o+u*(c[6]/1e3+s)+d*t for s in(.012,.022,.03) for t in(-.06,0,.06)]
    V=np.array([vis(p) for p in q]); i=[np.round(p/vx).astype(int)-lo for p in q]; print(n,'すき間の点：奥まで見通した',V[:,0],' 手前で止まった',V[:,1],' 深度なし',V[:,2],' 格子の値',[int(occ[j[2],j[1],j[0]]) for j in i])
V=np.array([vis(p+[0,.02,0]) for p in Y[reg['流しの底と縁']][::400]]);print('流しの面の 20 mm 上：見通した 中央',np.median(V[:,0]),'手前',np.median(V[:,1]),'なし',np.median(V[:,2]))
import re;b=re.search(r'"center":\s*\[([^\]]*)\],\s*"size":\s*([0-9.]+)',open(D+'scan.json').read());bc=np.array([float(x) for x in b[1].split(',')]);bs=float(b[2]);print('箱',bc,bs)
E=np.array([[a,b,e] for a in(-1,1) for b in(-1,1) for e in(-1,1)])*bs/2+bc; st=[];dz=[];an=[]
for k in range(N):
    if len(nb[k])<2: continue
    z=proj(k,E)[2]; a=max(z.min()*.97,.05);e=max(z.max()*1.03,.1); di=(1/a-1/e)/63; zc=proj(k,np.array([[cen[0],.7,cen[2]]]))[2][0]; bl=np.median([np.linalg.norm(cam[j][15:18]-cam[k][15:18]) for j in nb[k]]); st.append(cam[k][2]*bl*di);dz.append(zc*zc*di*1e3)
print('深さの刻み 中央 %.0f mm＝隣の写真で %.1f 画素（最大 %.1f）'%(np.median(dz),np.median(st),max(st)),'写真',len(st))
print('--- すき間を45°以上で見下ろす写真')
for n,c in C.items():
    o=np.array(c[:3])/1e3;d=np.array(c[3:6]);d/=np.linalg.norm(d);u=np.cross([0,1.,0],d);u/=np.linalg.norm(u);u*=np.sign(u@(cen-o));g=o+u*(c[6]/1e3+.02);r=dict(奥=0,手前=0,なし=0);rr=dict(奥=0,手前=0,なし=0);w_=[];zg=[]
    for k in range(N):
        a,b,z=proj(k,g[None]);x,y=int(round(a[0])),int(round(b[0]))
        if z[0]<.1 or not(0<=x<W and 0<=y<H): continue
        q=g-cam[k][15:18]
        if np.degrees(np.arctan2(-q[1],abs(q@u)))<45: continue
        for D_,R_ in((fin,r),(raw,rr)): v=D_[k,y,x]; R_['なし' if v<=0 else '奥' if v>z[0]+.02 else '手前']+=1
        h=proj(k,np.array([g-u*.02,g+u*.022]));w_.append(np.hypot(h[0][1]-h[0][0],h[1][1]-h[1][0]))
    print(n,'最初',rr,'検査後',r,'すき間の幅 %.0f 画素'%np.median(w_))

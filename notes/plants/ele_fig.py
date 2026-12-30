# 認識した要素だけを色分けして描く
s=open('run2.py').read();exec(s[:s.index("ab=np.stack")] if 0 else open('ele.py').read())
def cube(P,i,z,im,col,nrm=None):
    u,d=proj(P,i);v=np.round(u).astype(int);g=(v>1).all(1)&(v[:,0]<W-2)&(v[:,1]<H-2)
    for (a,b),q,k in zip(v[g],d[g],np.nonzero(g)[0]):
        y=slice(b-1,b+2);x=slice(a-1,a+2);m=q<z[y,x];z[y,x][m]=q;im[y,x][m]=col if col.ndim==1 else col[k]
EL=[];hsv=lambda h,s,v:cv2.cvtColor(np.uint8([[[h,s,v]]]),cv2.COLOR_HSV2BGR)[0,0].astype(float);rg=np.random.default_rng(2)
if TAG=='i2':
    CLS,E_,R_,sm,Pv,Cv=pickle.load(open('/tmp/r2_i2.pkl','rb'));o=R_['葉'][0]
    for a in o['on']: EL.append((o['P'][a],hsv(rg.integers(35,95),rg.integers(150,255),rg.integers(150,255))))
    fz=open('flower.py').read();NU_,NW_=7,4;exec(fz[fz.index("@nb_.njit(fastmath=True)\ndef petal"):fz.index("@nb_.njit(fastmath=True)\ndef fdraw")]+fz[fz.index("@nb_.njit(fastmath=True)\ndef fgeom"):fz.index("@nb_.njit(parallel=True,fastmath=True)\ndef fscore")]+fz[fz.index("def fpatch"):fz.index("def transfer")])
    for a in pickle.load(open('/tmp/fl2_i2.pkl','rb'))[1]:
        for p in fpatch(a): EL.append((p,hsv(rg.integers(145,179),rg.integers(90,220),255)))
else:
    o,JJ=pickle.load(open('/tmp/outl_b2.pkl','rb'))
    for a in o['on']: EL.append((o['P'][a],hsv(rg.integers(35,95),rg.integers(150,255),rg.integers(150,255))))
ts=open('tube.py').read();exec(ts[ts.index("def tpoints"):ts.index("if __name__")]);C,d,r,S,sg=pickle.load(open('/tmp/tubef_%s.pkl'%TAG,'rb'));_,sf=tpoints(C,r,sg);EL.append((sf,np.array([60.,130,190])))
rw=[]
for i in sorted(range(N),key=lambda i:-(t[i][1]))[4:N:max(1,N//3)][:2]:
    z=np.full((H,W),9.,np.float32);im=np.full((H,W,3),25.)
    for P,c in EL:
        w=np.linalg.svd(P[::7]-P.mean(0),full_matrices=False)[2][2] if len(P)>60 and P is not sf else None;f=.6+.4*abs(w@np.array([.4,.8,.45])) if w is not None else 1.
        cube(P if P is not sf else P[::1],i,z,im,np.asarray(c)*f)
    b,_=proj(VS[::50],i);x0,y0=np.maximum(b.min(0)-15,0).astype(int);x1,y1=(b.max(0)+15).astype(int);x1=min(x1,W);y1=min(y1,H);cut=lambda a:cv2.resize(a[y0:y1,x0:x1],(800,int(800*(y1-y0)/(x1-x0))),interpolation=cv2.INTER_AREA);rw.append(np.hstack([cut(cv2.convertScaleAbs(G[i],alpha=1.3)),cut(im.astype(np.uint8))]))
cv2.imwrite('elements_%s.jpg'%TAG,np.vstack(rw),[1,88])

# 場所ごとの採否：今の面 A と新しい面 B を、使う写真どうしの似方で比べ、良い所だけ B にして 1 枚の面へまとめる。確かめ用の写真は使わない
# gate.py <記録> <出力> <要素 npz> <枚数>
import sys;import mesh as M_;from mesh import *;from agree import agree,zs
def simmap(d,Z,g,i,js): # 写真 i の画素ごとの似方（上から 3 枚の平均）
    K=d.K;x0,x1,y0,y1=d.box[i];u0,v0=np.meshgrid(np.arange(x0,x1),np.arange(y0,y1));z=Z[i][y0:y1,x0:x1];z=np.where(np.isfinite(z),z,0);X=np.stack([(u0-K[2])/K[0]*z,(v0-K[3])/K[1]*z,z],-1)@d.R[i].T+d.t[i];a=g[i][y0:y1,x0:x1];p_=lambda q:cv2.boxFilter(q,-1,(9,9));ma=p_(a);va=p_(a*a)-ma*ma;ss=[]
    for j in js:
        p=(X-d.t[j])@d.R[j];zz=np.maximum(p[...,2],.01);u=(K[0]*p[...,0]/zz+K[2]).astype(np.float32);v=(K[1]*p[...,1]/zz+K[3]).astype(np.float32);b=cv2.remap(g[j],u,v,1);zj=cv2.remap(np.where(np.isfinite(Z[j]),Z[j],9).astype(np.float32),u,v,0);mb=p_(b);vb=p_(b*b)-mb*mb;s=(p_(a*b)-ma*mb)/np.sqrt(np.maximum(va,1)*np.maximum(vb,1));ss.append(np.where((zj>p[...,2]-.004)&(z>0),s,-1))
    s=np.sort(np.stack(ss),0)[-3:].mean(0);return np.where(z>0,s.clip(0,1),np.nan),X,va
def gate(d,ZA,ZB,cell,lo,m,dl=E_('DL',.03),NEU=E_('NEU',.55)):
    g=[cv2.GaussianBlur(cv2.cvtColor(a,cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),1.) for a in d.I];S=np.zeros(m);C=np.zeros(m);dirs=d.R[:,:,2];te=set(d.te)
    for i in d.tr:
        c=np.degrees(np.arccos(np.clip(dirs@dirs[i],-1,1)));js=[j for j in np.argsort(c) if c[j]>4 and j not in te][:6];a,XA,va=simmap(d,ZA,g,i,js);b,XB,_=simmap(d,ZB,g,i,js);na,nb_=np.isnan(a),np.isnan(b);k=~(na&nb_)&(va>4);df=np.where(nb_,NEU-a,np.where(na,b-NEU,b-a)).clip(-.5,.5);far=np.abs(ZA[i]-ZB[i])[d.box[i][2]:d.box[i][3],d.box[i][0]:d.box[i][1]]>cell*.5
        for X,q in((XA,k&~na),(XB,k&~nb_&(na|far))): c_=np.floor((X[q]-lo)/cell).astype(int);o=((c_>=0)&(c_<m)).all(1);np.add.at(S,tuple(c_[o].T),df[q][o]);np.add.at(C,tuple(c_[o].T),1)
    from scipy.ndimage import gaussian_filter as G;s,c=G(S,.8),G(C,.8);return np.where(c>.5,s/np.maximum(c,1e-9),-1)-dl,C>0
def aselem(V,F,vx): # 今の面も同じ種類の要素にする
    rng=np.random.default_rng(0);ar=np.linalg.norm(np.cross(V[F[:,1]]-V[F[:,0]],V[F[:,2]]-V[F[:,0]]),axis=1).sum()/2;sp=1.1*vx;X,n=samp(V,F,int(ar/sp**2*3),rng);nv=vnor(V,F);return X,n,sp
def merged(d,z,w,lo,cell,A,vx0=.0005):
    U=float(z['u']) if 'u' in z else 1.;X=z['X'];at=lambda P:map_(w,((P-lo)/cell-.5).T);zz={k:z[k] for k in('q','s','o','obj','X')};zz['obj']=z['obj']&(at(X)>0);V,F=A;vx=max(vx0*U**.5,.0005);XA,nA,sp=aselem(V,F,vx);k=at(XA)<=0;XA,nA=XA[k],nA[k];n=len(XA)
    dens=3/sp**2*2*np.pi*(sp*.7)**2;o=min(.95,2.2/ dens);s=np.log(max(sp*.7,.00026*U));zz=dict(q=np.r_[zz['q'],qfrom(nA)].astype(np.float32),s=np.r_[zz['s'],np.full((n,2),s)].astype(np.float32),o=np.r_[zz['o'],np.full(n,np.log(o/(1-o)))].astype(np.float32),obj=np.r_[zz['obj'],np.ones(n,bool)],X=np.r_[zz['X'],XA].astype(np.float32),u=U,amin=min(.3,o*.9));return mesh(d,zz,amin=zz['amin'],na=n)
def map_(w,c): from scipy.ndimage import map_coordinates as mc;return mc(w,c,order=1,mode='nearest')
if __name__=='__main__':
    D,O,f,NP=sys.argv[1:5];d=load(D,O,int(NP));z=np.load(f);fm=f.replace('.npz','_m.npz');m=np.load(fm);U=float(z['u']) if 'u' in z else 1.;cell=.008*U**.5;lo=d.V.min(0)-.03*U;n=np.ceil((d.V.max(0)+.03*U-lo)/cell).astype(int);ZA,ZB=zs(d,d.V,d.F),zs(d,m['V'],m['F']);w,occ=gate(d,ZA,ZB,cell,lo,n);print('新しい形を採る升 %.0f %%'%(100*(w>0)[occ].mean()))
    V,F,vx=merged(d,z,w,lo,cell,(d.V,d.F));ZC=zs(d,V,F);np.savez(f.replace('.npz','_g.npz'),V=V,F=F,w=w);print('三角形 %d'%len(F));r=agree(d,ZA,ZC);r2=agree(d,ZA,ZB);print('写真どうしの似方 今 %.3f 新だけ %.3f 採否後 %.3f、合う画素 %.0f → %.0f → %.0f %%'%(r[0],r2[1],r[1],r[2],r2[3],r[3]))
    if d.true:
        for nm,(v,f_),Z in(('今',(d.V,d.F),ZA),('新',(m['V'],m['F']),ZB),('採否後',(V,F),ZC)): q=samp(v,f_,200000,np.random.default_rng(0));print(nm,shape(d,q[0],lambda i:np.isfinite(Z[i]),q))

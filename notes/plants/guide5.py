# 1) 縁の点を色で手前・奥に振り分ける 2) 点を手がかりに画素ごとの奥行き→面
exec(open('guide3.py').read().split("# すき間の空き")[0].replace("rep('今の特徴点',o3);rep('拾った点 全部',Xb[ab]);rep('　2 枚以上で一致',Xb[ab&(two>=2)]);rep('　3 枚以上で一致',Xb[ab&(two>=3)])","rep('2 枚以上で一致',Xb[ab&(two>=2)])"))
from skimage.measure import marching_cubes
keep=np.zeros(len(X),bool);keep[np.nonzero(ib)[0][two>=2]]=True;keep|=np.abs(X[:,1]-fl)<.004
PT=[]   # 写真ごと：画素、奥行き
nsw=0;okb=[0,0];oka=[0,0]
for i in range(N):
    a=A_[(ii==i)&keep];uv=a[:,1:3].astype(int);z=a[:,3].copy();c=CL[i][uv[:,1],uv[:,0]];tb=table(i);tr=KT(uv);d,j=tr.query(uv,60,distance_upper_bound=40);j=np.where(np.isfinite(d),j,len(uv));zz=np.r_[z,np.nan];cc=np.r_[c,np.full((1,3),np.nan)];dz=zz[j]-z[:,None];back=dz>.008;fr=np.abs(dz)<.006
    nb=back.sum(1);sw=np.zeros(len(uv),bool);new=z.copy()
    for p in np.nonzero(nb>=3)[0]:
        jb=j[p][back[p]][:7];cb=np.median(cc[jb],0);jf=j[p][fr[p]];cf=cc[jf];df=np.abs(cf-cb).sum(1);far=np.median(df[df>=np.median(df)]) if len(df) else 0   # 奥の色から遠い半分＝手前の本当の色
        if far<8: continue
        if np.abs(c[p]-cb).sum()<.45*far: sw[p]=True;new[p]=np.median(z[jb])
    zo=np.where(obj[i],Z[i],0);on=zo[uv[:,1],uv[:,0]]>0;fz=z<tb[uv[:,1],uv[:,0]]-.01
    okb[0]+=(on&fz).sum();okb[1]+=(~on&fz).sum();f2=fz&~sw;oka[0]+=(on&f2).sum();oka[1]+=(~on&f2).sum();nsw+=sw.sum();PT.append((uv,np.where(sw,new,z),sw))
print('縁の振り分け：手前とした点のうち物の外の画素 %.0f%% → %.0f%%（動かした点 %d、物の上の点の残り %.0f%%）'%(100*okb[1]/sum(okb),100*oka[1]/sum(oka),nsw,100*oka[0]/okb[0]),flush=True)
@nb_.njit(parallel=True)
def fill(nn,dd,pz,pc,im,out,sc): # 画素ごと：近くて色の似た点の奥行き
    h,w,k=nn.shape
    for y in nb_.prange(h):
        for x in range(w):
            b=1e9;zb=0.
            for q in range(k):
                j=nn[y,x,q]
                if j>=len(pz): break
                e=dd[y,x,q]/4.
                for c in range(3): e+=abs(im[y,x,c]-pc[j,c])/sc
                if e<b: b=e;zb=pz[j]
            if b>4: continue
            s=0.;sw=0.
            for q in range(k):
                j=nn[y,x,q]
                if j>=len(pz): break
                if abs(pz[j]-zb)<.005:
                    e=dd[y,x,q]/4.
                    for c in range(3): e+=abs(im[y,x,c]-pc[j,c])/sc
                    g=np.exp(-e);s+=g*pz[j];sw+=g
            out[y,x]=s/sw
def dense(i,sort_,sc=12.):
    uv,z,sw=PT[i]
    if not sort_: z=A_[(ii==i)&keep][:,3]
    b=[int(q) for q in box(i)];g=np.stack(np.meshgrid(np.arange(b[0],b[1]),np.arange(b[2],b[3])),-1);d,j=KT(uv).query(g,16,distance_upper_bound=14,workers=2);o=np.zeros(g.shape[:2],np.float32);fill(j,np.where(np.isfinite(d),d,0),z,CL[i][uv[:,1],uv[:,0]],CL[i][b[2]:b[3],b[0]:b[1]],o,sc);M=np.zeros((H,W),np.float32);M[b[2]:b[3],b[0]:b[1]]=o;return M
@nb_.njit(parallel=True)
def fuse(D,R,t,K,lo,n,vx,tau,F,Wt):
    for a in nb_.prange(n[0]):
        for b in range(n[1]):
            for c in range(n[2]):
                X=lo[0]+(a+.5)*vx;Y=lo[1]+(b+.5)*vx;Z_=lo[2]+(c+.5)*vx;s=0.;w=0.
                for i in range(len(D)):
                    dx=X-t[i,0];dy=Y-t[i,1];dz=Z_-t[i,2];z=R[i,0,2]*dx+R[i,1,2]*dy+R[i,2,2]*dz
                    if z<.05: continue
                    u=K[0]*(R[i,0,0]*dx+R[i,1,0]*dy+R[i,2,0]*dz)/z+K[2]+.5;v=K[1]*(R[i,0,1]*dx+R[i,1,1]*dy+R[i,2,1]*dz)/z+K[3]+.5
                    if u<0 or v<0 or u>=D.shape[2] or v>=D.shape[1]: continue
                    q=D[i,int(v),int(u)]
                    if q<=0: continue
                    e=(q-z)/tau
                    if e<-1: continue
                    s+=min(e,1.);w+=1
                F[a,b,c]=s/w if w>0 else 1.;Wt[a,b,c]=w
def surf(Dm,vx,tau,wmin=3):
    lo=np.array([-.15,fl+.003,-.15]);n=np.array([int(.30/vx),int(.285/vx),int(.30/vx)]);F=np.ones(n,np.float32);Wt=np.zeros(n,np.float32);fuse(Dm,R,t,np.array(K[:4]),lo,n,vx,tau,F,Wt);F[Wt<wmin]=np.nan
    v,f,_,_=marching_cubes(F,0.,mask=Wt>=wmin);bad=np.isnan(v).any(1);f=f[~bad[f].any(1)]
    import scipy.sparse as S_;g=S_.coo_matrix((np.ones(len(f)*2),(np.r_[f[:,0],f[:,1]],np.r_[f[:,1],f[:,2]])),(len(v),len(v)));_,l=S_.csgraph.connected_components(g,False);c=np.bincount(l[f[:,0]]);f=f[c[l[f[:,0]]]>=200];return lo+(np.nan_to_num(v)+.5)*vx,f
def gaps(V,F): # すき間の画素を物が覆う割合・物の画素の抜け
    a=[];b=[]
    for i in range(3,N,8): c=render(V,F,None,None,None,R[i],t[i],kk,W,H)[2];c=np.isfinite(c)&(c>0)&(c<9);m=obj[i];g=(cv2.morphologyEx(m.astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(41,41)))>0)&~m;a.append(c[g].mean());b.append((~c)[m].mean())
    return 100*np.mean(a),100*np.mean(b)
if __name__=='__main__':
    from backtest import load_glb
    out={};g=load_glb('/home/claude/x0/model.glb');mods=[('今の模型',(g[0].astype(float),g[1]))]
    for s in(False,True):
        Dm=np.stack([dense(i,s) for i in range(N)]);np.save('g5_%d.npy'%s,Dm);e=[];gz=[]
        for i in range(3,N,8):
            m=obj[i]&(Dm[i]>0);e.append((np.abs(Dm[i]-Z[i])[m]<.003).mean());tb=table(i);q=(cv2.morphologyEx(obj[i].astype(np.uint8),cv2.MORPH_CLOSE,cv2.getStructuringElement(2,(41,41)))>0)&~obj[i]&(tb>0);gz.append((np.abs(Dm[i]-tb)[q]<.01).mean())
        print('画素ごとの奥行き 振り分け%s：物の画素の正しさ %.0f%% すき間を机と分かる %.0f%%'%('あり' if s else 'なし',100*np.mean(e),100*np.mean(gz)),flush=True)
        mods.append(('拾った点から 振り分け'+('あり' if s else 'なし'),surf(Dm,.0012,.003)))
    for nme,(Vm,Fm) in mods:
        M=samp(Vm,Fm,300000);rep(nme,M[M[:,1]>fl+.006]);print('     すき間を覆う %.0f%%・物の抜け %.0f%%・三角形 %d'%(*gaps(Vm,Fm),len(Fm)),flush=True);np.savez('/tmp/%s.npz'%nme,V=Vm,F=Fm)

s=open('guide5.py').read();s=s[:s.index("def surf(")]+"\n"+s[s.index("def gaps("):s.index("if __name__")]
s=s[:s.index("def gaps(")]+"def gaps("+s.split("def gaps(")[1]
exec(s)
import scipy.sparse as S_
@nb_.njit(parallel=True)
def shell(D,R,t,K,lo,n,vx,ts,fr,A,Fr): # 近い（板の上）の重みと、見通した写真の数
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
                    e=q-z
                    if abs(e)<ts: s+=1-abs(e)/ts
                    elif e>fr: w+=1
                A[a,b,c]=s;Fr[a,b,c]=w
def clean(v,f,m=200): g=S_.coo_matrix((np.ones(len(f)*2),(np.r_[f[:,0],f[:,1]],np.r_[f[:,1],f[:,2]])),(len(v),len(v)));_,l=S_.csgraph.connected_components(g,False);c=np.bincount(l[f[:,0]]);return f[c[l[f[:,0]]]>=m]
vx=.0012;lo=np.array([-.15,fl+.003,-.15]);n=np.array([int(.30/vx),int(.285/vx),int(.30/vx)])
if __name__=='__main__':
    from scipy.ndimage import gaussian_filter
    for s_ in(0,1):
        Dm=np.load('g5_%d.npy'%s_);Ft=np.ones(n,np.float32);Wt=np.zeros(n,np.float32);fuse(Dm,R,t,np.array(K[:4]),lo,n,vx,.003,Ft,Wt);Ft[Wt<3]=1
        for ts in(.0024,.0036):
            A3=np.zeros(n,np.float32);Fr=A3.copy();shell(Dm,R,t,np.array(K[:4]),lo,n,vx,ts,.004,A3,Fr);np.savez('/tmp/sh_%d_%d.npz'%(s_,round(ts*1e4)),A=A3,Fr=Fr,Ft=Ft)
            for al,th in((.3,.35),(.3,.5),(.6,.4)):
                P_=gaussian_filter(A3/(A3+al*Fr+1.),.6);v,f,_,_=marching_cubes(np.minimum(Ft*.5,th-P_),0.);f=clean(v,f);V_=lo+(v+.5)*vx;M=samp(V_,f,300000);rep('振分%d 幅%.1f α%.1f θ%.2f'%(s_,ts*1e3,al,th),M[M[:,1]>fl+.006]);print('     すき間を覆う %.0f%%・物の抜け %.0f%%'%gaps(V_,f),flush=True)

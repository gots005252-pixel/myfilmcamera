import sys;A_=sys.argv[1:];sys.argv=['x','/home/claude/sm','/home/claude/bd','/home/claude/bd','1'];from sp import *
import scipy.sparse as S_,scipy.sparse.linalg as SL,trimesh
g=load_glb('/home/claude/dbg/1hull.glb');V=g[0].astype(float);F=g[1]
t=trimesh.Trimesh(V,F,process=False);print(len(V),t.is_watertight,t.volume)
fl=V[:,1].min();sg=np.sign(t.volume)
def lap(V,F):
    n=len(V);a=np.r_[F[:,0],F[:,1],F[:,2]];b=np.r_[F[:,1],F[:,2],F[:,0]];W=S_.csr_matrix((np.ones(len(a)),(a,b)),(n,n));W=((W+W.T)>0).astype(float);d=np.asarray(W.sum(1)).ravel();return S_.diags(1/np.maximum(d,1))@W-S_.eye(n)
def nrm(V,F): m=trimesh.Trimesh(V,F,process=False);return m.vertex_normals*sg
L=lap(V,F)
def rp(k,X):
    trimesh.Trimesh(X,F,process=False).export('/tmp/q.glb') if 0 else None
    x,_=sample(X,F,step,np.random.default_rng(0));m=trimesh.Trimesh(f(X),F,process=False)
    Y=f(x);Y=Y[Y[:,1]>.006];d=tt.query(Y)[0]*1e3;h=KT(Y).query(TX[vis])[0]*1e3
    # 向きのずれ：へこみ・筋の指標
    fn=m.face_normals*sg;c=m.triangles_center;k2=c[:,1]>.006;j=tt.query(c[k2])[1];a=np.degrees(np.arccos(np.clip(np.abs((fn[k2]*TN[j]).sum(1)),0,1)))
    print('%-26s 中央 %.2f 9割 %.2f 2mm以内 %.0f%% 向き 中央 %.1f 9割 %.1f 度'%(k,np.median(d),np.percentile(d,90),100*(d<2).mean(),np.median(a),np.percentile(a,90)),flush=True)
def fair(V0,lam,it=1,bias=0,fix=None,order=2):
    n=len(V0);X=V0.copy();LL=L if order==1 else L.T@L
    M=(L.T@L if order==2 else (L@L).T@(L@L));A=(M+lam*S_.eye(n)).tocsc()
    lu=SL.splu(A)
    b=V0.copy()
    for i in range(it): X=lu.solve(lam*b)
    return X
if __name__=='__main__':
    for q in('1hull','3planes','5smooth'):
        g2=load_glb('/home/claude/dbg/%s.glb'%q);FF=F;F=g2[1];rp(q,g2[0].astype(float));F=FF
    for lam in(1e-1,1e-2,1e-3,1e-4,1e-5): rp('thin %.0e'%lam,fair(V,lam))

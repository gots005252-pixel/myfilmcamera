# 要素（向きと 2 方向の大きさを持つ薄い楕円）を手前から重ねて描く。前向きと勾配。数式は一般的なガウス要素の描画と同じ
import numba as nb,numpy as np
AM=.995;TE=2e-3
@nb.njit(parallel=True,fastmath=True,cache=True)
def fwd(uv,S,o,f,bx,order,W,H,NS=16): # S=逆共分散(a,b,c)、f=(n,C)、bx=描く半径。order=手前から
    C=f.shape[1];img=np.zeros((H,W,C));T=np.ones((H,W));stop=np.full((H,W),len(order),np.int32);h=(H+NS-1)//NS
    for s in nb.prange(NS):
        y0,y1=s*h,min(H,(s+1)*h)
        for k in range(len(order)):
            i=order[k];u,v=uv[i,0],uv[i,1];ry=bx[i,1];a=max(y0,int(np.ceil(v-ry)));b=min(y1-1,int(np.floor(v+ry)))
            if a>b: continue
            rx=bx[i,0];c=max(0,int(np.ceil(u-rx)));d=min(W-1,int(np.floor(u+rx)))
            for y in range(a,b+1):
                dy=y-v
                for x in range(c,d+1):
                    if stop[y,x]<=k: continue
                    dx=x-u;q=S[i,0]*dx*dx+2*S[i,1]*dx*dy+S[i,2]*dy*dy
                    if q>9: continue
                    al=o[i]*np.exp(-.5*q)
                    if al>AM: al=AM
                    t=T[y,x];w=t*al
                    for m in range(C): img[y,x,m]+=w*f[i,m]
                    t*=1-al;T[y,x]=t
                    if t<TE: stop[y,x]=k+1
    return img,T,stop
@nb.njit(parallel=True,fastmath=True,cache=True)
def bwd(uv,S,o,f,bx,order,T,stop,g,gT,NS=16): # g=(H,W,C) 損失の絵の勾配、gT=残った透過の勾配
    H,W,C=g.shape;n=len(o);h=(H+NS-1)//NS;G=np.zeros((NS,n,6+C),np.float32)
    for s in nb.prange(NS):
        y0,y1=s*h,min(H,(s+1)*h);Tc=T[y0:y1].copy();A=gT[y0:y1].copy()
        for k in range(len(order)-1,-1,-1):
            i=order[k];u,v=uv[i,0],uv[i,1];ry=bx[i,1];a=max(y0,int(np.ceil(v-ry)));b=min(y1-1,int(np.floor(v+ry)))
            if a>b: continue
            rx=bx[i,0];c=max(0,int(np.ceil(u-rx)));d=min(W-1,int(np.floor(u+rx)))
            for y in range(a,b+1):
                dy=y-v
                for x in range(c,d+1):
                    if stop[y,x]<=k: continue
                    dx=x-u;q=S[i,0]*dx*dx+2*S[i,1]*dx*dy+S[i,2]*dy*dy
                    if q>9: continue
                    e=np.exp(-.5*q);al=o[i]*e;cl=al>AM
                    if cl: al=AM
                    t=Tc[y-y0,x]/(1-al);Tc[y-y0,x]=t;gc=0.
                    for m in range(C): r=g[y,x,m];gc+=r*f[i,m];G[s,i,6+m]+=t*al*r
                    da=t*(gc-A[y-y0,x]);A[y-y0,x]=al*gc+(1-al)*A[y-y0,x]
                    if cl: continue
                    G[s,i,0]+=da*e;w=da*al;G[s,i,1]+=w*(S[i,0]*dx+S[i,1]*dy);G[s,i,2]+=w*(S[i,1]*dx+S[i,2]*dy);G[s,i,3]-=.5*w*dx*dx;G[s,i,4]-=w*dx*dy;G[s,i,5]-=.5*w*dy*dy
    out=np.zeros((n,6+C))
    for i in nb.prange(n):
        for s in range(NS):
            for m in range(6+C): out[i,m]+=G[s,i,m]
    return out
import torch
class Ras(torch.autograd.Function):
    @staticmethod
    def forward(c,uv,S,o,f,bx,order,W,H):
        a=[x.detach().numpy().astype(np.float64) for x in(uv,S,o,f)];img,T,st=fwd(*a,bx,order,W,H);c.a=(a,bx,order,T,st);return torch.from_numpy(img).float(),torch.from_numpy(T).float()
    @staticmethod
    def backward(c,g,gT):
        a,bx,order,T,st=c.a;G=torch.from_numpy(bwd(*a,bx,order,T,st,g.numpy().astype(np.float64),gT.numpy().astype(np.float64))).float();return G[:,1:3],G[:,3:6],G[:,0],G[:,6:],None,None,None,None
if __name__=='__main__': # 数値微分で確かめる
    import time;torch.manual_seed(0);n=40;uv=torch.rand(n,2)*20+5;L=torch.rand(n,3);S=torch.stack([.05+.2*L[:,0],.04*(L[:,1]-.5),.05+.2*L[:,2]],1);o=torch.rand(n)*.8+.1;f=torch.rand(n,4);bx=np.full((n,2),40.);od=np.arange(n);w=torch.rand(30,30,4);wt=torch.rand(30,30)
    P=[uv,S,o,f];[p.requires_grad_() for p in P];i,T=Ras.apply(*P,bx,od,30,30);((i*w).sum()+(T*wt).sum()).backward()
    def L_(): a,b,_=fwd(*[p.detach().numpy().astype(np.float64) for p in P],bx,od,30,30);return (a*w.numpy()).sum()+(b*wt.numpy()).sum()
    for nm,p in zip('uv S o f'.split(),P):
        for j in range(3):
            k=(j*7,)+((j%p.shape[1],) if p.dim()>1 else ());h=1e-3 if nm!='S' else 1e-4;q=p.data[k].item();p.data[k]=q+h;a=L_();p.data[k]=q-h;b=L_();p.data[k]=q;print(nm,k,round((a-b)/2/h,4),round(p.grad[k].item(),4))

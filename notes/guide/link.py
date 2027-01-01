# 写真の組がつながる確率（同時の調整で使った組の点の数）と、物から見た方向の差・距離の比。d.bin は InspectTool の -Ds3d.dumpin
import json,struct,sys,numpy as np
D='/home/claude/scan-data/'; S=dict(A='Scan_20261227_173243',R='Scan_20261226_101404',M='Scan_20261223_225450',F='Scan_20261223_123932',S='Scan_20261225_222515')
def load(n):
    b=open(f'/home/claude/i{n}/d.bin','rb').read(); o=0
    def i():
        nonlocal o; v=struct.unpack_from('>i',b,o)[0]; o+=4; return v
    def fa():
        nonlocal o; k=i(); v=np.frombuffer(b,'>f4',k,o); o+=4*k; return v
    N=i(); fa(); U=[];P=[];O=[]
    for _ in range(N):
        U.append(i()); fa();fa();fa();P.append(fa()); [fa() for _ in range(4)]; O.append(len(fa())//4); fa()
    Q=[(i(),i(),i()) for _ in range(i())]; return U,np.array(P),O,Q
def comp(N,E):
    c=list(range(N))
    def f(x):
        while c[x]!=x: x=c[x]
        return x
    for a,b in E: c[f(a)]=f(b)
    g={}
    for x in range(N): g.setdefault(f(x),[]).append(x)
    return sorted(g.values(),key=len,reverse=True)
if __name__=='__main__':
  H={}
  for n in S:
    js=json.load(open(D+S[n]+'/scan.json')); c=np.array(js['box']['center']); ph=js['photos']; U,P,O,Q=load(n); N=len(U)
    def dr(p): q=np.array(p)-c; r=np.linalg.norm(q); return q/r,r
    V=np.array([dr(ph[u]['t'])[0] for u in U]); Rr=np.array([dr(ph[u]['t'])[1] for u in U]); A=np.degrees(np.arccos(np.clip(V@V.T,-1,1))); m=np.zeros((N,N),int)
    for a,b,k in Q: m[a,b]=m[b,a]=k
    iu=np.triu_indices(N,1); a=A[iu]; k=m[iu]; bins=[0,6,12,18,24,30,36,45,60]
    print('==',n,'使った',N,'/',len(ph),'組',len(Q)); print('  角度  組  20点以上の割合  点の中央')
    for x,y in zip(bins,bins[1:]):
        s=(a>=x)&(a<y); print(f'  {x}-{y}: {s.sum()} {np.mean(k[s]>=20)*100 if s.sum() else 0:.0f}% {np.median(k[s]) if s.sum() else 0:.0f}',end='')
    print(); cc=comp(N,[(i,j) for i,j,z in Q if z>=20]); print('  20点以上のつながり',[len(g) for g in cc]); main=set(cc[0])
    Va=np.array([dr(p['t'])[0] for p in ph]); el=np.degrees(np.arcsin(V[:,1])); az=np.degrees(np.arctan2(V[:,0],V[:,2]))
    for i in range(N):
        if i not in main:
            o=[j for j in range(N) if j!=i]; mm=sorted(main); j=mm[int(np.argmin(A[i][mm]))]; al=np.degrees(np.arccos(np.clip(Va@V[i],-1,1)))
            print(f'   写真{U[i]} 方位{az[i]:.0f} 仰角{el[i]:.0f} 距離{Rr[i]:.2f} 観測{O[i]}｜本体の一番近い {A[i][j]:.0f}°（{U[j]} 仰角{el[j]:.0f} 距離{Rr[j]:.2f}）近い全写真<15° {int((al<15).sum())-1}')

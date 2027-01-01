# 面の各点から見た写真：見える・入射角。撮る向きの選び方（3 通り）で N 枚を選び、scan.json を作る
import json,sys,os,re,numpy as np,trimesh
H='/home/claude/'; D=H+'scan-data/'; R=dict(S='Scan_20261225_222515',R='Scan_20261226_101404',A='Scan_20261227_173243',M='Scan_20261223_225450',F='Scan_20261223_123932')
def load(n,full='full',N=3000):
    j=json.load(open(D+R[n]+'/scan.json')); o=H+'work/out/%s/%s/'%(n,full); m=trimesh.load(o+'model.glb',force='mesh'); fy=float(open(o+'floor.txt').read().split()[0])
    P,f=trimesh.sample.sample_surface_even(m,N,seed=0); P=np.asarray(P); k=P[:,1]>fy+.004
    return j,m,P[k],m.face_normals[f][k],fy
def views(j,m,P,Nn):  # cos[写真,点]（見えなければ 0）
    K=j['colorIntrinsics']; rr=trimesh.ray.ray_pyembree.RayMeshIntersector(m) if hasattr(trimesh.ray,'ray_pyembree') else m.ray
    C=np.zeros((len(j['photos']),len(P)),np.float32)
    for i,p in enumerate(j['photos']):
        t=np.array(p['t']); Rm=np.array(p['R']).reshape(3,3); q=(P-t)@Rm; u=K['fx']*q[:,0]/q[:,2]+K['cx']; v=K['fy']*q[:,1]/q[:,2]+K['cy']
        d=t-P; L=np.linalg.norm(d,axis=1); d/=L[:,None]; c=(d*Nn).sum(1); ok=(q[:,2]>.05)&(u>20)&(u<K['width']-20)&(v>20)&(v<K['height']-20)&(c>.35)
        s=np.where(ok)[0]
        if len(s): hit=rr.intersects_any(P[s]+Nn[s]*.0015+d[s]*.001,d[s]); C[i,s[~hit]]=c[s[~hit]]
    return C
def dirs(j,c): X=np.array([p['t'] for p in j['photos']])-c; r=np.linalg.norm(X,axis=1); return X/r[:,None],r
def azel(V): return np.degrees(np.arctan2(V[:,0],V[:,2]))%360,np.degrees(np.arcsin(V[:,1]))
def pick_dirs(V,T):  # 目標の向きの列に近い写真を 1 枚ずつ
    left=set(range(len(V))); o=[]
    for t in T:
        b=max(left,key=lambda i:V[i]@t); left.discard(b); o.append(b)
    return o
def sph(az,el): a,e=np.radians(az),np.radians(el); return np.array([np.cos(e)*np.sin(a),np.sin(e),np.cos(e)*np.cos(a)])
def grid(V,N,o=0):  # 今の案内：0〜20° 5 枚・20〜40° 2 枚／30°、上 4 枚 の比のまま N 枚
    lo=round((N-4)*5/7); mi=N-4-lo; return pick_dirs(V,[sph(360*k/lo+o,10) for k in range(lo)]+[sph(360*(k+.5)/mi+o,30) for k in range(mi)]+[sph(90*k+45+o,52) for k in range(4)])
def equal(V,N,e0=5,e1=75):  # 半球を等面積に（らせん）
    s0,s1=np.sin(np.radians([e0,e1])); return pick_dirs(V,[sph(k*137.50776,np.degrees(np.arcsin(s0+(s1-s0)*(k+.5)/N))) for k in range(N)])
def ring3(V,N):  # 3 段に同じ間隔の輪（10・32・55°、枚数は cos に比例）
    w=np.cos(np.radians([10,32,55])); k=np.round(w/w.sum()*N).astype(int); k[0]+=N-k.sum(); return pick_dirs(V,[sph(360*(i+.5*(r%2))/k[r],[10,32,55][r]) for r in range(3) for i in range(k[r])])
def gain_state(C,V):
    return None
def score(C,V,sel,need=4):  # 点ごと：cos の大きい順 need 枚の平均（入射角と枚数）× 視差（選んだ写真どうしの最大の開き 8° で 1、広がりすぎは減らさない）
    c=-np.sort(-C[sel],0)[:need].sum(0)/need; return c
def surface(C,V,N,need=4,link=22):  # 面の足りない所がいちばん減る写真を 1 枚ずつ。前の写真から link° 以内（つながる）に限る
    sel=[int(np.argmax((C>.5).sum(1)))]; 
    while len(sel)<N:
        near=(V@V[sel].T).max(1); cand=[i for i in np.where((near>np.cos(np.radians(link)))&(near<np.cos(np.radians(4))))[0] if i not in sel]
        if not cand: cand=[i for i in range(len(V)) if i not in sel]
        cur=-np.sort(-C[sel],0)[:need]; 
        if len(cur)<need: cur=np.vstack([cur,np.zeros((need-len(cur),C.shape[1]))])
        w=np.array([1,.8,.6,.4])[:need,None]   # 1 枚目ほど重い
        base=(cur*w).sum(0)
        def g(i):
            x=-np.sort(-np.vstack([cur,C[i]]),0)[:need]; return ((x*w).sum(0)-base).mean()
        sel.append(max(cand,key=g))
    return sel
def write(n,mode,sel):
    src=D+R[n]; dst=H+'work/in/%s/%s'%(n,mode); txt=open(src+'/scan.json').read(); j=json.loads(txt); keep={j['photos'][i]['file'] for i in sel}; i=txt.index('"photos"'); head,body=txt[:i],txt[i:]
    for p in j['photos']:
        if p['file'] not in keep: body,k=re.subn(r'\{"file":\s*"%s"[^{}]*\},?'%re.escape(p['file']),'',body); assert k==1
    body=re.sub(r',(\s*\])',r'\1',body); json.loads(head+body); os.makedirs(dst,exist_ok=True); open(dst+'/scan.json','w').write(head+body)
    for f in os.listdir(src):
        if f!='scan.json' and not os.path.lexists(dst+'/'+f): os.symlink(src+'/'+f,dst+'/'+f)
if __name__=='__main__':
    N=int(sys.argv[2])
    for n in sys.argv[1]:
        j,m,P,Nn,fy=load(n); C=views(j,m,P,Nn); np.save(H+'work/C_%s.npy'%n,C); V0,r0=dirs(j,np.array(j['box']['center']))
        lo,hi=m.vertices.min(0),m.vertices.max(0); V,r=dirs(j,(lo+hi)/2); sz=j['box']['size']; az,el=azel(V)
        print('==',n,'箱 %.0f mm 物 %s mm 体積の割合 %.0f%% 中心のずれ %.0f mm 向きのずれ 中央 %.1f° 90%% %.1f° 最大 %.1f°'%(sz*1e3,np.round((hi-lo)*1e3),100*np.prod(hi-lo)/sz**3,np.linalg.norm((lo+hi)/2-j['box']['center'])*1e3,*np.percentile(np.degrees(np.arccos(np.clip((V*V0).sum(1),-1,1))),[50,90,100])))
        for name,f in dict(grid=lambda:grid(V,N),gridb=lambda:grid(V,N,9),equal=lambda:equal(V,N),ring3=lambda:ring3(V,N),surf=lambda:surface(C,V,N)).items():
            sel=f(); sc=score(C,V,sel); G=V[sel]@V[sel].T; np.fill_diagonal(G,-1)
            print('  %-6s %d 枚（重なり除き %d）点数 中央 %.2f 下1割 %.2f | 3 枚未満の面 %4.1f%% | 隣の写真まで 最大 %.0f° | 仰角 <20 %d 20-40 %d >40 %d'%(name,len(sel),len(set(sel)),np.median(sc),np.percentile(sc,10),100*((C[sel]>.5).sum(0)<3).mean(),np.degrees(np.arccos(G.max(1))).max(),(el[sel]<20).sum(),((el[sel]>=20)&(el[sel]<40)).sum(),(el[sel]>=40).sum()))
            write(n,name+str(N),sel)
        a=list(range(len(V))); sc=score(C,V,a); print('  全部 %d 枚 3 枚未満の面 %.1f%%（撮っても写らない所）'%(len(a),100*((C>.5).sum(0)<3).mean()))

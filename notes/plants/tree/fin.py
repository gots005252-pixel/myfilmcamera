# 仕上げ：見えた枝（grow.py の結果）＋葉のかたまりから推定した枝。枝の親子・付け根・太さの採点と図
exec(open('load.py').read());import struct;from sklearn.cluster import KMeans
TR=pickle.load(open('/tmp/tree_%s.pkl'%TAG,'rb'));YR,YR2=np.load('/tmp/rim_%s.npy'%TAG);sc_=open('score.py').read();exec(sc_[:sc_.index("if SKT:")])
s=open('grow.py').read();exec(s[s.index("def disc("):s.index("def cov(P")]);plen=lambda P:np.linalg.norm(np.diff(P,axis=0),axis=1).sum()
z=open('zs.py').read();exec(z[z.index("b=open(O"):z.index("print(len(V)")])
def od(k): return 0 if TR[k]['pa']<0 else 1+od(TR[k]['pa'])
for k,b in enumerate(TR): b['od']=od(k)
log('見えた枝：段ごとの本数',np.bincount([b['od'] for b in TR]));score([b['P'] for b in TR],'見えた枝')
INF=[]
# 主な枝ごとの採点
nf=0;ja=[];rr_=[];cnt=0
TS=[(k,b) for k,b in enumerate(SKT) if b['od']==1]
for k,b in TS:
    p,_=dens([b['P']]);best=(0,None)
    for m,x in enumerate(TR):
        if x['od']!=1: continue
        ds=[y for y,w in enumerate(TR) if y==m or w['pa']==m or (w['pa']>0 and TR[w['pa']]['pa']==m)];h=(KT(dens([TR[y]['P'] for y in ds])[0]).query(p)[0]<.003).mean()
        if h>best[0]: best=(h,m)
    ok=best[0]>=.35;nf+=ok
    if ok: x=TR[best[1]];ja.append(np.linalg.norm(x['P'][0]-b['P'][0])*1e3);rr_.append(np.median(x['r'][1:max(2,len(x['r'])//2)])/np.median(b['r'][:len(b['r'])//2]))
    print('  主な枝 %d（長さ %.0f mm、太さ %.1f mm）：%s 再現 %.0f%%'%(k,1e3*plen(b['P']),2e3*np.median(b['r']),'○' if ok else '×',100*best[0]))
q=np.concatenate([dens([x['P']])[0] for x in TR if x['od']==1 and plen(x['P'])>.012]);log('主な枝 %d/%d 本を幹につないで認識、付け根のずれ 中央 %.1f mm、太さの比 中央 %.2f'%(nf,len(TS),np.median(ja),np.median(rr_)))
# 幹の太さ
p,r=disc(TR[0]['P'],TR[0]['r']);d,j=KT(p).query(SKT[0]['P'][3:-6]);log('幹：中心線のずれ 中央 %.1f mm、太さの比 %.2f'%(1e3*np.median(d),np.median(r[j]/SKT[0]['r'][3:-6])))
pickle.dump((TR,INF),open('/tmp/fin_%s.pkl'%TAG,'wb'))
# 図：写真｜認識した枝ぶり｜正解
COL=[(70,110,200),(60,190,250),(120,220,120),(230,190,90),(200,120,220)]
def draw(BR,i,bg=25,inf=()):
    im=np.full((H,W,3),bg,np.uint8);S_=[]
    for q in inf: S_+=[(x,.0004,(95,95,95)) for x in disc(q,np.full(len(q),.0004))[0]]
    for b in BR:
        for x,r in zip(*disc(b['P'],b['r'])): S_.append((x,max(r,.0004),COL[min(b['od'],4)]))
    X=np.array([a[0] for a in S_]);u,z=proj(X,i)
    for k in np.argsort(-z): c=np.array(S_[k][2]);rp=K[0]*S_[k][1]/z[k];cv2.circle(im,tuple(int(v*8) for v in u[k]),int(rp*8),tuple(int(v) for v in c*.8),-1,8,3);cv2.circle(im,tuple(int(v*8) for v in u[k]-[rp*.3,rp*.3]),int(rp*4),tuple(int(v) for v in c),-1,8,3)
    return im
r_=[]
for i in(N//2,N*2//3 if TAG!='b2' else N*3//4,6):
    A=np.concatenate([b['P'] for b in SKT]);u,_=proj(A,i);x0,y0=np.maximum(u.min(0)-[60,70],0).astype(int);x1,y1=np.minimum(u.max(0)+[60,40],[W,H]).astype(int);w=max(x1-x0,int((y1-y0)*1.15));x0=max(0,(x0+x1-w)//2);c=np.s_[y0:y1,x0:min(W,x0+w)]
    r_.append(np.hstack([cv2.resize(a[c],(620,540)) for a in(cv2.convertScaleAbs(I0[i],alpha=1.25),draw(TR,i,inf=INF),draw([b for b in SKT if b['od']<3],i))]))
cv2.imwrite('branch_%s.jpg'%TAG,np.vstack(r_),[1,88])

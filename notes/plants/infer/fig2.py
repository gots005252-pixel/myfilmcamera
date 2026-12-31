# 図：写真｜認識できた枝（灰）＋推測の枝（橙）｜正解の枝｜見えている葉＋推測の葉（赤）
exec(open('load.py').read());z=pickle.load(open('real_%s.pkl'%TAG,'rb'));TR=z['TR'];P,N_,C,X,NN,CC=z['lf']
s=open('grow.py').read();exec(s[s.index("def disc("):s.index("def cov(P")])
def draw(L,i,bg=250): # (点, 半径, 色)
    im=np.full((H,W,3),bg,np.uint8);P=np.concatenate([a for a,_,_ in L]);r=np.concatenate([b for _,b,_ in L]);c=np.concatenate([np.broadcast_to(c,(len(a),3)) for a,_,c in L]);u,zz=proj(P,i)
    for k in np.argsort(-zz): cv2.circle(im,tuple(int(v*8) for v in u[k]),int(max(K[0]*r[k]/zz[k],1.2)*8),tuple(int(v) for v in c[k]),-1,8,3)
    return im
def br(l,c): return [(p,np.maximum(q,.0004),np.array(c)*(.75+.25*np.linspace(0,1,len(p))[:,None])) for b in l for p,q in[disc(b['P'],b['r'])]]
r_=[]
for i in(N//2,int(N*.75),6):
    A=np.concatenate([b['P'] for b in SKT]+[P]);u,_=proj(A,i);x0,y0=np.maximum(np.percentile(u,.3,0)-40,0).astype(int);x1,y1=np.minimum(np.percentile(u,99.7,0)+40,[W,H]).astype(int);w=max(x1-x0,int((y1-y0)*1.1));x0=max(0,(x0+x1-w)//2);c=np.s_[y0:y1,x0:min(W,x0+w)]
    a=I0[i];b=draw(br([b for b in TR if not b['inf']],(90,90,90))+br([b for b in TR if b['inf']],(0,130,255)),i);g=draw(br(SKT,(90,90,90)),i);l=draw(br([b for b in TR if not b['inf']],(90,90,90))+br([b for b in TR if b['inf']],(0,130,255))+[(X,np.full(len(X),.0008),CC)],i)
    r_.append(np.hstack([cv2.resize(q[c],(520,473),interpolation=cv2.INTER_AREA) for q in(a,b,g)]))
cv2.imwrite('infer_%s.jpg'%TAG,np.vstack(r_),[1,86])

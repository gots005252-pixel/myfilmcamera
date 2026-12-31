# 1 件につき 2 方向：写真｜認識できた枝｜＋推測の枝（橙）｜＋葉（緑＝見えた葉、赤＝推測の葉）｜正解の枝
s=open('fig2.py').read();exec(s[:s.index("r_=[]")]);r_=[]
a_=[b for b in TR if not b['inf']];b_=[b for b in TR if b['inf']];G=np.full(3,0)+[70,150,80]
for i in(N//2,int(N*.75)):
    A=np.concatenate([b['P'] for b in SKT]+[P]);u,_=proj(A,i);x0,y0=np.maximum(np.percentile(u,.3,0)-40,0).astype(int);x1,y1=np.minimum(np.percentile(u,99.7,0)+40,[W,H]).astype(int);w=max(x1-x0,int((y1-y0)*1.1));x0=max(0,(x0+x1-w)//2);c=np.s_[y0:y1,x0:min(W,x0+w)]
    k=(90,90,90);o=(0,130,255);L=br(a_,k)+br(b_,o);sh=lambda n:(.6+.4*np.abs(n@R[i][:,2]))[:,None]
    r_.append(np.hstack([cv2.resize(q[c],(440,400),interpolation=cv2.INTER_AREA) for q in(I0[i],draw(br(a_,k),i),draw(L,i),draw(L+[(P[::3],np.full(len(P[::3]),.0008),G*sh(N_[::3])),(X,np.full(len(X),.0008),np.array([60,60,230])*sh(NN))],i),draw(br(SKT,k),i))]))
cv2.imwrite('f3_%s.png'%TAG,np.vstack(r_))

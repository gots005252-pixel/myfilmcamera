exec(open('/home/claude/refl/fine.py').read().split("if __name__")[0])
rng=np.random.default_rng(0)
def split_cyl(I,M,px,sa=.014,sc=.00035,fine=.0003): # 円柱：映り込みは長さ方向に同じ
    m=M.astype(np.float32);g=lambda a:cv2.GaussianBlur(a,(0,0),sigmaX=sa/px,sigmaY=sc/px);w=g(m)+1e-6;L=g(I*m)/w;H=(I-L)*m;return L,cv2.GaussianBlur(H,(0,0),fine/px)
def norm(q,m,s): q=np.where(m,q,0).astype(np.float32);sd=np.sqrt(cv2.GaussianBlur(q*q,(0,0),s)/np.maximum(cv2.GaussianBlur(m.astype(np.float32),(0,0),s),1e-3));return np.where(m,q/(sd+.35*np.median(sd[m])+1e-9),0).astype(np.float32)
def dets(resp,m,px,n=400,md=.0014): # 点（汚れ）・傷の端や曲がり：2乗和(a,b の強さ)の山
    r=np.where(m,resp,0);d=int(round(md/px));mx=cv2.dilate(r,np.ones((2*d+1,)*2));y,x=np.nonzero((r==mx)&(r>0));o=np.argsort(-r[y,x])[:n];return np.stack([x[o],y[o]],1),r[y[o],x[o]]
def blob(ch,px,s=.0005): # 点らしさ：小さいぼかし−大きいぼかし、直線は除く（構造テンソル）
    out=0
    for q in ch:
        g=lambda k:cv2.GaussianBlur(q,(0,0),k*s/px);d=g(1)-g(1.8);gx,gy=cv2.Sobel(d,5,1,0),cv2.Sobel(d,5,0,1);w=lambda a:cv2.GaussianBlur(a,(0,0),2*s/px);A,B,C=w(gx*gx),w(gy*gy),w(gx*gy);tr=A+B;de=A*B-C*C;out=out+np.sqrt(np.maximum(de,0))/(np.sqrt(tr)+1e-9)*1.
    return out
def patches(ch,pt,px,r=.0025,k=11):
    g=np.linspace(-r,r,k)/px;gx,gy=np.meshgrid(g,g);u=(pt[:,0,None]+gx.ravel()).astype(np.float32);v=(pt[:,1,None]+gy.ravel()).astype(np.float32);P=np.stack([cv2.remap(q.astype(np.float32),u,v,1) for q in ch],1);P-=P.mean(2,keepdims=True);return P/(np.linalg.norm(P,axis=2,keepdims=True)+1e-6)
def match(ch1,m1,ch2,m2,px,shift=(0,0),R=.004,n=250): # 点の組：半径4mm の中でいちばん似た点。互いに一番、似方 0.6 以上。位置の差で採点
    m=m1&m2;q1,r1=dets(blob(ch1,px),m,px,n);q2,r2=dets(blob(ch2,px),m,px,n)
    if len(q1)<8 or len(q2)<8: return 0,0,[]
    P1,P2=patches(ch1,q1,px),patches(ch2,q2,px);S=np.einsum('ick,jck->ij',P1,P2)/P1.shape[1];D=np.linalg.norm(q1[:,None]-q2[None]-np.array(shift)/px,axis=2)*px;S=np.where(D<R,S,-9);j=S.argmax(1);i2=S.argmax(0);k=(i2[j]==np.arange(len(j)))&(S[np.arange(len(j)),j]>.6);return len(q1),int(k.sum()),D[np.arange(len(j)),j][k]
if __name__=='__main__':
    rows=[]
    for n in('スピーカー上面','手すり前','手すり横'):
        X,N,S,_,_,_,px=pickle.load(open('refl/f_%s.pkl'%n,'rb'));cyl=n.startswith('手')
        if cyl:
            for s in S: s['L'],s['H']=split_cyl(s['I'],s['M'],px)
        a,b,c=maps(S,px);m=c>=6;m=cv2.erode(m.astype(np.uint8),np.ones((9,9)))>0;Lm=np.median([np.median(s['L'][s['M']>0]) for s in S])
        if not cyl: m[:,:int(.012/px)]=False   # 縁の溝（長い直線）は別扱い：ここでは細かい傷・汚れだけを見る
        print('==',n,'写真',len(S),'使える面 %.0f cm2'%(m.sum()*px*px*1e4))
        # 写真を交互に2群：別々に地図を作り、同じ点が同じ所に出るか
        res={}
        def half(ix): a_,b_,c_=maps(S,px,ix);return a_,b_,c_>=3
        for tr in range(4):
            p=rng.permutation(len(S));A,B=p[::2],p[1::2];a1,b1,m1=half(A);a2,b2,m2=half(B);mm=m&m1&m2;f=lambda q:norm(q,mm,.004/px)
            av=lambda ix:(lambda w:(sum(w[k]*(S[ix[k]]['H']/(S[ix[k]]['L']+.003)) for k in range(len(ix)))/np.maximum(sum(w),1e-9)))([ (S[k]['M']/S[k]['res']**2).astype(np.float32) for k in ix])
            raw=lambda ix:(lambda w:(sum(w[k]*S[ix[k]]['I'] for k in range(len(ix)))/np.maximum(sum(w),1e-9)))([ (S[k]['M']/S[k]['res']**2).astype(np.float32) for k in ix])
            one=lambda k:norm(S[k]['H']/(S[k]['L']+.003),mm&(S[k]['M']>0),.004/px)
            for nm,c1,c2 in(('写真の平均（従来）',[f(raw(A)-cv2.GaussianBlur(raw(A),(0,0),.004/px))],[f(raw(B)-cv2.GaussianBlur(raw(B),(0,0),.004/px))]),('映り込みを除いた平均',[f(av(A))],[f(av(B))]),('2成分に分離',[f(a1),f(b1)],[f(a2),f(b2)])):
                nn,k,d=match(c1,mm,c2,mm,px);res.setdefault(nm,[]).append((nn,k,np.sum(np.array(d)<.0006),np.corrcoef(c1[0][mm],c2[0][mm])[0,1],np.median(d)*1e3 if k else np.nan))
                _,k0,d0=match(c1,mm,[np.roll(q,(int(.013/px),int(.011/px)),(0,1)) for q in c2],mm,px);res.setdefault(nm+' でたらめ',[]).append((nn,k0,np.sum(np.array(d0)<.0006),0,np.median(d0)*1e3 if k0 else np.nan))
        for k,v in res.items(): v=np.mean(v,0);print('  %-22s 点 %3.0f 組 %3.0f うち0.6mm以内 %3.0f（%.0f%%） 位置の差 中央 %.2f mm 地図の相関 %.2f'%(k,v[0],v[1],v[2],100*v[2]/max(v[1],1),v[4],v[3]))
        # 1枚の写真どうし：普通の画像と、映り込みを除いた画像
        R={};ks=[k for k in range(len(S)) if S[k]['res']<np.median([s['res'] for s in S])*1.05]
        for _ in range(60):
            i,j=rng.choice(ks,2,False);mm=m&(S[i]['M']>0)&(S[j]['M']>0)
            if mm.mean()<.12: continue
            g=lambda k:[norm(np.sqrt(S[k]['I'])-cv2.GaussianBlur(np.sqrt(S[k]['I']),(0,0),.004/px),mm,.004/px)];h=lambda k:[norm(S[k]['H']/(S[k]['L']+.003),mm,.004/px)]
            dl=abs(np.log(np.median(S[i]['L'][mm])/np.median(S[j]['L'][mm])))
            for nm,q in(('そのまま',g),('映り込みを除く',h)): c1,c2=q(i),q(j);nn,k,d=match(c1,mm,c2,mm,px);cc=np.corrcoef(c1[0][mm],c2[0][mm])[0,1];R.setdefault(nm,[]).append((k,np.sum(np.array(d)<.0006),cc,dl))
        for k,v in R.items(): v=np.array(v);print('  1枚どうし %s：組 %.0f 0.6mm以内 %.0f 相関 %.2f（明るさの近い組 %.2f、大きく違う組 %.2f）'%(k,*v[:,:3].mean(0),v[v[:,3]<.4,2].mean() if (v[:,3]<.4).any() else np.nan,v[v[:,3]>1,2].mean() if (v[:,3]>1).any() else np.nan))
        # 1枚の写真を、他の写真で作った地図（a+b*明るさ＝その写真での見え方の予想）と照合
        Q=[]
        for k in ks[:24]:
            o_=[q for q in range(len(S)) if q!=k];a_,b_,c_=maps(S,px,o_);mm=m&(S[k]['M']>0)&(c_>=4)
            if mm.mean()<.1: continue
            pr=(a_+b_*S[k]['L'])/(S[k]['L']+.003);c1=[norm(S[k]['H']/(S[k]['L']+.003),mm,.004/px)];c2=[norm(pr,mm,.004/px)];nn,kk,d=match(c1,mm,c2,mm,px);_,k0,d0=match(c1,mm,[np.roll(c2[0],(int(.013/px),int(.011/px)),(0,1))],mm,px)
            t=c1[0]*mm;best=[]
            for dy in range(-8,9):
                for dx in range(-8,9): best.append(((t*np.roll(c2[0],(dy,dx),(0,1))).sum()/mm.sum(),dx,dy))
            z=np.array([q[0] for q in best]);b_=max(best);Q.append((kk,np.sum(np.array(d)<.0006),np.sum(np.array(d0)<.0006),(b_[0]-z.mean())/z.std(),np.hypot(b_[1],b_[2])*px*1e3,np.corrcoef(c1[0][mm],c2[0][mm])[0,1]))
        Q=np.array(Q);print('  1枚 対 地図（その写真は使わず）：組 %.0f 0.6mm以内 %.0f（でたらめ %.0f） 相関 %.2f、面全体で合わせた位置のずれ 中央 %.2f mm'%(*np.mean(Q[:,:3],0),Q[:,5].mean(),np.median(Q[:,4])))
        pickle.dump((a,b,m,px,S[0]['I'].shape),open('refl/g_%s.pkl'%n,'wb'));pt,_=dets(blob([norm(a,m,.004/px),norm(b,m,.004/px)],px),m,px,150);v=lambda q:(np.clip(.5+norm(q,m,.004/px)/7,0,1)*255).astype(np.uint8);im=[cv2.cvtColor(v(q),cv2.COLOR_GRAY2BGR) for q in(a,b)];s0=S[int(np.argmin([s['res'] for s in S]))];h0=cv2.cvtColor((np.clip(.5+norm(s0['H']/(s0['L']+.003),s0['M']>0,.004/px)/7,0,1)*255).astype(np.uint8),cv2.COLOR_GRAY2BGR);im=[cv2.resize(q,None,fx=2,fy=2,interpolation=cv2.INTER_CUBIC) for q in[h0]+im]
        for x,y in pt: cv2.circle(im[1],(int(2*x),int(2*y)),7,(0,140,255),1,cv2.LINE_AA)
        rows.append(np.vstack(im) if cyl else np.hstack(im));cv2.imwrite('refl/feat_%s.jpg'%n,rows[-1],[1,92]);sys.stdout.flush()

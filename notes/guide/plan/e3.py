# 階調の検査：続けて撮った静止画どうし（約 1〜5 秒・同じ点を SIFT で対応）の明るさの差と、露出量の差
import json,numpy as np,cv2
D='/home/claude/scan-data/'; R=dict(S='Scan_20261225_222515',R='Scan_20261226_101404'); sf=cv2.SIFT_create(1500); bf=cv2.BFMatcher()
for n,d in R.items():
    st=sorted(json.load(open(D+d+'/stills.json'))['stills'],key=lambda s:s['timeNs']); pv=None; X=[]; PT=[]
    for s in st:
        im=cv2.imread(D+d+'/'+s['file'],cv2.IMREAD_REDUCED_COLOR_4); g=cv2.cvtColor(im,cv2.COLOR_BGR2GRAY); k,f=sf.detectAndCompute(g,None); b=cv2.GaussianBlur(im,(0,0),1.5).astype(float); cur=(s,k,f,b)
        if pv is not None and f is not None and pv[2] is not None:
            m=[a for a,c in bf.knnMatch(pv[2],f,k=2) if a.distance<.75*c.distance]
            if len(m)>=20:
                A=np.float32([pv[1][q.queryIdx].pt for q in m]); B=np.float32([k[q.trainIdx].pt for q in m]); _,ok=cv2.findFundamentalMat(A,B,cv2.FM_RANSAC,1.5,.999)
                if ok is not None:
                    ok=ok.ravel()>0; a=pv[3][A[ok,1].astype(int),A[ok,0].astype(int)]; c=b[B[ok,1].astype(int),B[ok,0].astype(int)]; z=((a>14)&(a<238)&(c>14)&(c<238)).all(1)
                    if z.sum()>=15:
                        r=np.log2(c[z]/a[z]); dt=(s['timeNs']-pv[0]['timeNs'])/1e9; e=np.log2(s['exposureS']*s['iso']/pv[0]['exposureS']/pv[0]['iso']); y=np.median(r.mean(1)); lo=a[z].mean(1)<60; 
                        PT.append((e,dt,a[z].mean(1),c[z].mean(1))) if dt<6 else None; X.append([e,y,dt,np.median(r[:,2]-r[:,1]),np.median(r[:,0]-r[:,1]),np.median(abs(r.mean(1)-y))*1.48,np.median(r[lo].mean(1)) if lo.sum()>8 else np.nan,np.median(r[~lo].mean(1)) if (~lo).sum()>8 else np.nan])
        pv=cur
    X=np.array(X); k=X[:,2]<6; X=X[k]; big=abs(X[:,0])>.3; np.save('e3_%s.npy'%n,X)
    fit=lambda x,y:(lambda g:np.polyfit(x[g],y[g],1))(np.isfinite(y)); p=fit(X[:,0],X[:,1])
    print('==',n,'組',len(X),'間隔 中央 %.1f 秒'%np.median(X[:,2]),'傾き %.2f'%p[0],'相関 %.2f'%np.corrcoef(X[:,0],X[:,1])[0,1],'露出差0.3段超 %d 組 傾き %.2f'%(big.sum(),fit(X[big,0],X[big,1])[0]),'暗い点 %.2f 明るい点 %.2f'%(fit(X[:,0],X[:,6])[0],fit(X[:,0],X[:,7])[0]))
    print('   残り SD %.3f | 露出差の小さい組（<0.1段）の明るさの差 SD %.3f'%(np.std(X[:,1]-np.polyval(p,X[:,0])),np.std(X[abs(X[:,0])<.1,1])),'| 色味 R/G SD %.3f B/G SD %.3f'%(np.std(X[:,3]),np.std(X[:,4])))

    # 1 本の決まった階調 g（明るさ→放射の log2）で説明できるか：組を半分ずつに分け、片方で g を作り、もう片方の露出差を当てる
    kn=np.linspace(14,240,12); bas=lambda y:np.array([np.interp(y,kn,np.eye(12)[i]) for i in range(12)]).T
    rng=np.random.default_rng(0); o=rng.permutation(len(PT)); h=len(o)//2; pr=[];tr=[]
    for tr_,te in((o[:h],o[h:]),(o[h:],o[:h])):
        A=np.vstack([(bas(PT[i][3])-bas(PT[i][2]))/len(PT[i][2])**.5 for i in tr_]); y=np.concatenate([np.full(len(PT[i][2]),PT[i][0]/len(PT[i][2])**.5) for i in tr_]); Rg=np.diff(np.eye(12),2,axis=0)*.5
        w=np.linalg.lstsq(np.vstack([A,Rg,np.ones(12)*.1]),np.concatenate([y,np.zeros(11)]),rcond=None)[0]
        for i in te: pr.append(np.median((bas(PT[i][3])-bas(PT[i][2]))@w)); tr.append(PT[i][0])
    pr,tr=np.array(pr),np.array(tr); print('   決まった階調 1 本：露出差の SD %.2f 段 → 残り %.2f 段、相関 %.2f ／ 階調 明るさ60→200 で %.1f 段（sRGB 相当なら %.1f）'%(tr.std(),(pr-tr).std(),np.corrcoef(pr,tr)[0,1],((bas(np.array([200.]))-bas(np.array([60.])))@w)[0],np.log2(200/60)*2.2))

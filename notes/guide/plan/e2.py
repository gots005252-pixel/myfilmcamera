# 静止画：同じ点の明るさと露出量の関係（階調の傾き・残り）、露出の差と組のつながり、露出を固定したときの白とび・黒つぶれの見込み
import json,numpy as np,cv2,re,sys
D='/home/claude/scan-data/'; R=dict(S='Scan_20261225_222515',R='Scan_20261226_101404')
for n,d in R.items():
    o='out/%s/full/'%n; K=[float(x) for x in open(o+'poses.txt').read().split('K ')[1].split()]; st={s['photo']:s for s in json.load(open(D+d+'/stills.json'))['stills']}
    L=[l.split() for l in open(o+'poses.txt') if l[0]!='K']; J=json.load(open(D+d+'/scan.json')); AR={p['file']:p for p in J['photos']}; ob=np.loadtxt(o+'obs.txt'); ids={}; B=[]; E=[]; V=[]; allY=[]; c=np.array(json.load(open(D+d+'/scan.json'))['box']['center']); hs=json.load(open(D+d+'/scan.json'))['box']['size']/2; nm=[]
    key=np.round(ob[:,3:]*1e5).astype(int); _,pid=np.unique(key,axis=0,return_inverse=True); M={}
    for i,l in enumerate(L):
        k=int(re.search(r'(\d+)\.jpg',l[0])[1])
        if k not in st: continue
        im=cv2.GaussianBlur(cv2.imread(D+d+'/'+st[k]['file'],cv2.IMREAD_REDUCED_GRAYSCALE_2),(0,0),1.5); Rm=np.array(l[1:10],float).reshape(3,3); t=np.array(l[10:13],float); c0=AR[l[0]]; Rc=np.array(c0['R']).reshape(3,3); T=Rm@Rc.T; t=T@(np.array(st[k]['t'])-np.array(c0['t']))+t; Rm=T@np.array(st[k]['R']).reshape(3,3)
        s=im.shape[1]/1280; e=st[k]['exposureS']*st[k]['iso']; q=ob[ob[:,0]==i]; p=pid[ob[:,0]==i]; X=(q[:,3:]-t)@Rm; x,y=X[:,0]/X[:,2],X[:,1]/X[:,2]; r2=x*x+y*y; f=1+K[4]*r2+K[5]*r2*r2
        u=((K[0]*x*f+K[2])*s).astype(int); v=((K[1]*y*f+K[3])*s).astype(int); ok=(u>=0)&(v>=0)&(u<im.shape[1])&(v<im.shape[0])
        M[i]=dict(zip(p[ok],im[v[ok],u[ok]].astype(float))); E.append(e); nm.append(i); w=t-c; V.append(w/np.linalg.norm(w))
        Q=(np.array([[a,b,g] for a in(-hs/2,hs/2) for b in(-hs/2,hs/2) for g in(-hs/2,hs/2)])+c-t)@Rm; U=(K[0]*Q[:,0]/Q[:,2]+K[2])*s; W=(K[1]*Q[:,1]/Q[:,2]+K[3])*s
        a=im[max(0,int(W.min())):int(W.max()),max(0,int(U.min())):int(U.max())].ravel(); allY.append(a[::max(1,len(a)//4000)].astype(float))
    E=np.array(E); V=np.array(V); dE=[];dY=[];spread=[];cnt=[];ang=[]
    for a in range(len(nm)):
        for b in range(a+1,len(nm)):
            A,Bm=M[nm[a]],M[nm[b]]; cm=[x for x in A if x in Bm]; g=np.degrees(np.arccos(np.clip(V[a]@V[b],-1,1)))
            if g<24: ang.append(g); cnt.append(len(cm)); dE.append(np.log2(E[a]/E[b]))
            if g<24:
                z=np.array([[A[x],Bm[x]] for x in cm]) if cm else np.zeros((0,2)); z=z[((z>12)&(z<240)).all(1)] if len(z) else z
                if len(z)>=15: r=np.log2(z[:,0]/z[:,1]); dY.append(np.median(r)); spread.append(np.median(abs(r-np.median(r)))*1.48)
                else: dY.append(np.nan); spread.append(np.nan)
    dE,dY,spread,cnt,ang=map(np.array,(dE,dY,spread,cnt,ang)); k=np.isfinite(dY); sl=np.sum(dE[k]*dY[k])/np.sum(dE[k]**2); res=dY[k]-sl*dE[k]
    print('==',n,'組',k.sum(),'明るさの log2 の傾き %.2f（1/2.2=0.45）'%sl,'露出で直した残り SD %.2f 段(表示) ／直さない SD %.2f'%(np.std(res),np.std(dY[k])))
    for lo,hi in((0,.3),(.3,.7),(.7,1.5),(1.5,9)):
        m=(abs(dE)>=lo)&(abs(dE)<hi); 
        for al,ah in((0,12),(12,24)):
            q=m&(ang>=al)&(ang<ah)
            if q.sum(): print('  露出差 %.1f〜%.1f 段 角度 %d〜%d°: 組 %4d 点の中央 %4.0f つながる(20点) %3.0f%% 点ごとの明るさのばらつき %.3f'%(lo,hi,al,ah,q.sum(),np.median(cnt[q]),100*(cnt[q]>=20).mean(),np.nanmedian(spread[q])))
    # 固定：物の範囲の放射 = lin(Y)/E。白とびの所は下限なので楽観
    lin=[(a/255)**(1/sl)/e for a,e in zip(allY,E)]; now=np.array([[(a>=250).mean(),(a<=16).mean()] for a in allY])*100
    print('  今（1 枚ずつ）白とび 平均 %.2f%% 黒つぶれ %.2f%%'%tuple(now.mean(0)),' 最悪 %.1f %.1f'%tuple(now.max(0)))
    for pc in (50,80,90,95,99):  # 固定の露出：全写真の物の範囲の明るい側 pc% が 225 になる
        e=(225/255)**(1/sl)/np.percentile(np.concatenate(lin),pc); y=[np.clip(255*(l*e)**sl,0,255) for l in lin]; z=np.array([[(a>=250).mean(),(a<=16).mean()] for a in y])*100
        print('  固定 P%d→225  E=%.2f（今の中央 %.2f、%+.1f 段） 白とび 平均 %.2f 最悪 %.1f 黒つぶれ 平均 %.2f 最悪 %.1f'%(pc,e,np.median(E),np.log2(e/np.median(E)),*z.mean(0)[:1],z.max(0)[0],z.mean(0)[1],z.max(0)[1]))

# 机 = 木目 R × (環境光 E0 + V1 E1 + V2 E2) + つや。R は木目の向きに続く、V は 0〜1 でなめらか（影の縁だけ急）
from com import *
from skimage.restoration import denoise_tv_chambolle as tv
from scipy.ndimage import percentile_filter
import importlib.util
def aniso(L,w,ang,sa,sc):   # 木目の向き ang に長いぼかし（重み w の所だけ使う）
    h,W_=L.shape[:2];D=int(np.hypot(h,W_))+4;M=cv2.getRotationMatrix2D((W_/2,h/2),np.degrees(ang),1);M[:,2]+=(D/2-W_/2,D/2-h/2);r=lambda a:cv2.warpAffine(a.astype(np.float32),M,(D,D),flags=1)
    a=cv2.GaussianBlur(r(np.nan_to_num(L)*w[...,None]),(0,0),sigmaX=sa,sigmaY=sc);b=cv2.GaussianBlur(r(w),(0,0),sigmaX=sa,sigmaY=sc);q=a/np.maximum(b,1e-4)[...,None];return cv2.warpAffine(q,cv2.invertAffineTransform(M),(W_,h),flags=1)
def nnls2(Q,E1,E2): # Q = 1-(1-V1)E1-(1-V2)E2 → 遮られた割合 a1,a2 を 0〜1 で
    y=(1-Q);A=np.stack([E1,E2],1);G=np.linalg.inv(A.T@A)@A.T;a=np.clip(y@G.T,0,1)
    for _ in range(4): a[...,0]=np.clip(((y-a[...,1:]*E2)@E1)/(E1@E1),0,1);a[...,1]=np.clip(((y-a[...,:1]*E1)@E2)/(E2@E2),0,1)
    return a
def split(D,ok,near,ang,px,E=None):
    # near：影があり得る範囲。外の木目を、木目の向きに沿って中へ延ばした予想 Wl と比べる
    L=np.log(np.maximum(D,1e-4));q=max(3,int(.0052/px)|1)   # 細い木目に左右されない明るさ：5mm 角の上寄りの値（影の縁は保つ）
    Lm=np.stack([percentile_filter(np.where(ok,L[...,c],-30),70,size=q) for c in range(3)],-1);er=cv2.erode(ok.astype(np.uint8),np.ones((q//2|1,)*2))>0;L=np.where(er[...,None],Lm,L)
    w=(ok&~near).astype(np.float32);Wl=aniso(L,w,ang,.045/px,.0008/px);lo=L-Wl;f=ok.astype(np.float32);s=.0011/px;bl=lambda a:cv2.GaussianBlur(np.nan_to_num(a)*f[...,None],(0,0),s)/np.maximum(cv2.GaussianBlur(f,(0,0),s),1e-3)[...,None]
    Q=np.exp(bl(lo));Q=np.clip(Q,0.005,1.6)
    if E is None: # 2つの照明の強さ：影の中の色の偏り（赤/青の比）で2群に分け、平らな所の中央値
        inn=er&near&(Q.mean(2)<.72)&(Q.mean(2)>.2);c=np.log(Q[...,2]/Q[...,0]);m=[inn&(c<np.quantile(c[inn],.3)),inn&(c>np.quantile(c[inn],.7))];E=[]
        for k in m: q=Q[k];b=q.mean(1);h_,e_=np.histogram(np.log(b),24);p_=np.convolve(h_,[1,1,1],'same').argmax();t=q[np.abs(np.log(b)-(e_[p_]+e_[p_+1])/2)<.12];E.append(1-np.median(t,0))
    k_=(E[0]+E[1]).max();E=[e/max(1,k_/.96) for e in E]
    U=er&near;q_=Q[U]   # 照明の強さ E と影 a を交互に：影の本体は 0 か 1 と考え、中間（縁）は使わない
    for _ in range(12):
        a_=nnls2(q_,*E);b_=np.where(a_>.62,1.,np.where(a_<.38,0.,np.nan));k=np.isfinite(b_).all(1)&(b_.sum(1)>0)
        if min((k&(b_[:,0]>0)).sum(),(k&(b_[:,1]>0)).sum())<50: break
        wt=1/np.array([max(1,(k&(b_[:,0]==x)&(b_[:,1]==y)).sum()) for x,y in((1,0),(0,1),(1,1))]);w_=np.where(b_[k,1]==0,wt[0],np.where(b_[k,0]==0,wt[1],wt[2]))**.5;X_=np.linalg.lstsq(b_[k]*w_[:,None],(1-q_[k])*w_[:,None],rcond=None)[0];E=[np.clip(X_[0],.05,.95),np.clip(X_[1],.05,.95)];k_=(E[0]+E[1]).max();E=[e/max(1,k_/.97) for e in E]
    a=nnls2(Q,*E);a[~near]=0;a=np.stack([tv(a[...,k],weight=.18) for k in(0,1)],-1);Sh=np.clip(1-a[...,:1]*E[0]-a[...,1:]*E[1],.01,1);return D/Sh,Sh,a,E,Wl
def grain(D,ok,far): # 木目の向き：構造テンソル
    l=np.log(np.maximum(D,1e-4)).mean(2);l=np.where(ok,l,np.median(l[ok]));gx=cv2.Sobel(l,5,1,0);gy=cv2.Sobel(l,5,0,1);k=far;return .5*np.arctan2(2*(gx*gy)[k].sum(),((gx*gx)-(gy*gy))[k].sum())+np.pi/2
if __name__=='__main__':
    o=Rec('リンゴ');Zf=np.load('w/tb.npz');px=float(Zf['px']);C=Zf['c'];used=Zf['used'];S=Zf['T'].shape[0];g=(np.arange(S)-S/2)*px;X,Z=np.meshgrid(C[0]+g,C[2]+g);P=np.stack([X,np.full_like(X,C[1]),Z],-1);A=[]
    for n,i in enumerate(used):
        im=cv2.imread(o.D+o.P[i][0]).astype(np.float32);k=im.shape[1]/W;u,v,q=o.proj(P,i);ob=cv2.dilate((o.depth(i)>0).astype(np.uint8),np.ones((9,9)));bad=cv2.remap(ob,u.astype(np.float32),v.astype(np.float32),0,borderValue=1)>0;a=cv2.remap(im,((u+.5)*k-.5).astype(np.float32),((v+.5)*k-.5).astype(np.float32),cv2.INTER_CUBIC);bad|=(u<2)|(v<2)|(u>W-3)|(v>H-3);a=(a.clip(1,255)/255)**2.2/np.exp(Zf['g'][n]);a[bad]=np.nan;A.append(a.astype(np.float32))
    A=np.stack(A);n=np.isfinite(A[...,0]).sum(0);D=np.concatenate([np.nanpercentile(A[:,y:y+50],30,axis=0) for y in range(0,S,50)]).astype(np.float32);ok=n>=4;D[~ok]=1e-4   # つやは足し算で増えるだけなので低い側を採る
    rr=np.hypot(X-C[0]-(385-425)*px,Z-C[2]-(420-425)*px);near=rr<.076;ang=grain(D,ok,ok&~near);R,Sh,a,E,Wl=split(D,ok,near,ang,px)
    print('木目の向き %.1f 度'%np.degrees(ang),'照明1（B,G,R）',np.round(E[0],2),'照明2',np.round(E[1],2),'残る環境光',np.round(1-E[0]-E[1],2))
    lg=lambda x:np.log(np.maximum(x,1e-4));hi=lambda x:x-cv2.GaussianBlur(x,(0,0),.002/px);z1=ok&near&(cv2.erode(((a.max(2)>.75)&(a.min(2)<.25)).astype(np.uint8),np.ones((9,9)))>0)&(cv2.erode(ok.astype(np.uint8),np.ones((41,41)))>0);out=ok&~near;ps=lambda x,k:np.std(x[k])
    for nm,I in(('元',D),('木目の層',R)):
        d=lg(I)-Wl;print(nm,'影の中と外の明るさの比 B,G,R',np.round(np.exp(np.median(d[z1],0)-np.median(d[out],0)),2),'木目の細かい模様の強さ 中/外 %.2f'%(ps(hi(lg(I)).mean(2),z1)/ps(hi(lg(I)).mean(2),out)))
    print('影の層に残った木目（細かい模様の割合）%.1f%%'%(100*ps(hi(lg(Sh)).mean(2),z1)/ps(hi(lg(D)).mean(2),z1)))
    pickle.dump(dict(D=D,ok=ok,R=R,Sh=Sh,a=a,E=E,near=near,ang=ang,px=px,C=C),open('w/tb2.pkl','wb'));v=lambda x:(np.clip(x,0,1)**(1/2.2)*255).astype(np.uint8);x=lambda q:np.where(ok[...,None],q,0)
    cv2.imwrite('w/tb2.jpg',np.vstack([np.hstack([v(x(D)*1.3),v(x(R)*1.3)]),np.hstack([v(x(Sh)),v(np.stack([1-a[...,0],1-a[...,0]*.5-a[...,1]*.5,1-a[...,1]],-1))])]))
    # つや：写真ごとに、そろえた机から足し算で残る分
    G=np.clip(A-D,0,None);np.savez('w/tb2g.npz',gl=np.nanmean(G,axis=(1,2,3)));
    # 元の写真の見た目で層に分ける
    j=int(np.argmax([np.nanmean((G[n].mean(2)>.08))*(np.linalg.norm(o.t[used[n]]-C)<.75) for n in range(len(used))]));L_=[j,int(np.argmin([np.linalg.norm(o.t[i]-C)+3*abs((o.t[i][1]-C[1])/np.linalg.norm(o.t[i]-C)-.6) for i in used]))];rows=[]
    for n in L_:
        i=used[n];im=cv2.imread(o.D+o.P[i][0]).astype(np.float32);k=im.shape[1]/W;hh,ww=960,960;u,v_,q=o.proj(np.array([C[0],C[1]+.03,C[2]]),i);sc=.24*o.K[0]*k/q/hh;gx=(np.arange(ww)-ww/2)*sc+(u+.5)*k-.5;gy=(np.arange(hh)-hh/2)*sc+(v_+.5)*k-.5;gx,gy=np.meshgrid(gx,gy);I=cv2.remap(im,gx.astype(np.float32),gy.astype(np.float32),3);I=(I.clip(0,255)/255)**2.2/np.exp(Zf['g'][n]).reshape(3)
        r=o.ray((gx+.5)/k-.5,(gy+.5)/k-.5)@o.R[i].T;z=(C[1]-o.t[i][1])/r[...,1];Pw=o.t[i]+r*z[...,None];tx=((Pw[...,0]-C[0])/px+S/2).astype(np.float32);ty=((Pw[...,2]-C[2])/px+S/2).astype(np.float32);sm=lambda a,b=np.nan:cv2.remap(np.where(ok[...,None],a,np.nan).astype(np.float32),tx,ty,1,borderValue=(b,b,b));Rv,Sv=sm(R),sm(Sh);ob=cv2.remap((o.depth(i)>0).astype(np.float32),((gx+.5)/k-.5).astype(np.float32),((gy+.5)/k-.5).astype(np.float32),1)>.5
        bg=np.isfinite(Rv[...,0]);Gv=np.where(bg[...,None],np.clip(I-Rv*Sv,0,None),0);Gv[cv2.dilate(ob.astype(np.uint8),np.ones((7,7)))>0]=0;pk=np.array([1,.58,1])**1;c=lambda x,m,f=(1.,.78,1.):v(np.where(m[...,None],np.nan_to_num(x),np.array(f)**2.2))
        rows.append(np.hstack([v(I*1.2),c(Rv*1.2,bg,(.35,.35,.35)),c(Sv,bg,(.35,.35,.35)),v(Gv*1.5),c(I*1.2,ob)]))
        rec=np.where(bg[...,None],Rv*Sv,np.nan);m=bg&~(cv2.dilate(ob.astype(np.uint8),np.ones((9,9)))>0);print('写真',i,'つやを除いた組み立て直しの誤差 %.1f%%（机の画素の中央）'%(100*np.median(np.abs((rec+Gv)/np.maximum(I,1e-3)-1).mean(2)[m])),'つやの画素 %.0f%%'%(100*(Gv.mean(2)>.05)[m].mean()))
    cv2.imwrite('w/tb2v.jpg',np.vstack(rows),[1,90])
    # 正解のある検査：影の無い本物の木目に、計算で作った2色の影を掛け、同じ手順で戻す
    y0=S-330;Rt=D[y0:,:].copy();kt=ok[y0:,:];hh,ww=kt.shape;yy_,xx_=np.mgrid[0:hh,0:ww]*px;at=np.stack([1/(1+np.exp((np.hypot(xx_-cx,yy_-.066)-.032)/w)) for cx,w in((.135,.0016),(.170,.0009))],-1);St=1-at[...,:1]*E[0]-at[...,1:]*E[1];nr=np.hypot(xx_-.152,yy_-.066)<.06;R2,S2,a2,E2,_=split(Rt*St,kt,nr,ang,px);k=kt&(at.max(2)>.5);k1=k&(at.max(2)>.95)&(at.min(2)<.05);k2=k&(at.min(2)>.9)
    print('検査：推定した照明',np.round(E2,2).tolist());e=lambda p,q:100*np.median(np.abs(p/q-1)[k]);print('検査：影の中の誤差 分ける前 %.0f%% → 木目の層 %.1f%%、影の層 %.1f%%、木目の模様の相関 %.3f'%(e(Rt*St,Rt),e(R2,Rt),e(S2,St),np.corrcoef(hi(lg(R2)).mean(2)[k],hi(lg(Rt)).mean(2)[k])[0,1]))
    ee=lambda p,q,k:100*np.median(np.abs(p/q-1)[k]);print('検査：影1つの所 木目 %.1f%% 模様の相関 %.3f／2つ重なる所 木目 %.1f%% 模様の相関 %.3f'%(ee(R2,Rt,k1),np.corrcoef(hi(lg(R2)).mean(2)[k1],hi(lg(Rt)).mean(2)[k1])[0,1],ee(R2,Rt,k2),np.corrcoef(hi(lg(R2)).mean(2)[k2],hi(lg(Rt)).mean(2)[k2])[0,1]))
    cv2.imwrite('w/tb2c.jpg',np.vstack([v(Rt*St*1.3),v(Rt*1.3),v(R2*1.3),v(S2)]))

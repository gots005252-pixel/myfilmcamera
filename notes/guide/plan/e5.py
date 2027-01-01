# 測光の範囲を箱→物の範囲に替えたとき、露出量（欲しい値）がどう変わるか。0.7 段までは前の露出を保つ案の回数も
from cov import *; import cv2
def rect(j,p,a,b,s,W,H):
    K=j['colorIntrinsics']; t=np.array(p['t']); R_=np.array(p['R']).reshape(3,3); X=np.array([[x,y,z] for x in(a[0],b[0]) for y in(a[1],b[1]) for z in(a[2],b[2])]); q=(X-t)@R_; g=W/K['width']; u=(K['fx']*q[:,0]/q[:,2]+K['cx'])*g; v=(K['fy']*q[:,1]/q[:,2]+K['cy'])*g
    mu,mv=(u.min()+u.max())/2,(v.min()+v.max())/2; du,dv=np.ptp(u)/2*s,np.ptp(v)/2*s; return slice(int(np.clip(mv-dv,0,H-2)),int(np.clip(mv+dv,2,H))),slice(int(np.clip(mu-du,0,W-2)),int(np.clip(mu+du,2,W)))
def ratio(y,yh): r=min(max((100/max(y,4))**2.2,.25),16); return min(r,max(1,(225/yh)**2.2))
for n in 'SR':
    j,m,P,Nn,fy=load(n); V=m.vertices; V=V[V[:,1]>fy+.004]; lo,hi=np.percentile(V,2,0),np.percentile(V,98,0); c=np.array(j['box']['center']); h=j['box']['size']/2
    st={s['photo']:s for s in json.load(open(D+R[n]+'/stills.json'))['stills']}; A=[]
    for p in j['photos']:
        k=int(p['file'][7:11]); 
        if k not in st: continue
        im=cv2.imread(D+R[n]+'/'+p['file'],cv2.IMREAD_REDUCED_GRAYSCALE_4); H,W=im.shape; sl=cv2.imread(D+R[n]+'/'+st[k]['file'],cv2.IMREAD_REDUCED_GRAYSCALE_8)
        f=lambda I,a,b,s:I[rect(j,p,a,b,s,I.shape[1],I.shape[0])]
        y0,h0=np.median(f(im,c-h,c+h,.5)),np.percentile(f(im,c-h,c+h,1),90); y1,h1=np.median(f(im,lo,hi,.5)),np.percentile(f(im,lo,hi,1),90); e=st[k]['exposureS']*st[k]['iso']; e0=e/ratio(y0,h0)
        A.append([y0,y1,np.median(f(sl,lo,hi,.5)),(f(sl,lo,hi,1)>=250).mean()*100,np.log2(e),np.log2(e0*ratio(y1,h1)),np.log2(ratio(y0,h0)),np.log2(ratio(y1,h1))])
    A=np.array(A); q=lambda v:'%.1f（%.1f〜%.1f）'%(np.median(v),*np.percentile(v,[10,90]))
    print(n,len(A),'プレビュー：箱 %s 物 %s ｜今の静止画の物 %s 白とび最大 %.1f%%'%(q(A[:,0]),q(A[:,1]),q(A[:,2]),A[:,3].max())); print('  露出量 log2：今 %s → 物で測る %s、差 %s'%(q(A[:,4]),q(A[:,5]),q(A[:,5]-A[:,4])))
    for nm,w in(('今の測り方',A[:,4]),('物で測る',A[:,5])):
        for th in(.5,.7,1):
            cur=w[0]; N=0; E=[]
            for x in w:
                if abs(x-cur)>th: cur=x; N+=1
                E.append(cur)
            print('   %s %.1f 段まで保つ：変えた回数 %d/%d、同じ露出の続き 中央 %.0f 枚、露出の SD %.2f→%.2f 段'%(nm,th,N,len(w),np.median(np.diff(np.r_[0,np.where(np.diff(E)!=0)[0]+1,len(E)])),w.std(),np.std(E)))
    print('  直近 15 枚の中央値を 0.7 段まで保つ案：'); w=A[:,5]
    for win,th in((15,.7),(25,.7),(15,1.)):
        cur=None; N=0; E=[]
        for i in range(len(w)):
            md=np.median(w[max(0,i-win+1):i+1])
            if cur is None or abs(md-cur)>th: cur=md; N+=cur is not None
            E.append(cur)
        E=np.array(E); d=E-w; print('   窓 %d・%.1f 段：変えた回数 %d、SD %.2f 段、欲しい値との差 10-90%% %+.1f〜%+.1f、1.5 段超明るい %.0f%%・暗い %.0f%%'%(win,th,N-1,E.std(),*np.percentile(d,[10,90]),100*(d>1.5).mean(),100*(d<-1.5).mean()))

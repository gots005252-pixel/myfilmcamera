# 房の中心の候補：写真ごとの「放射状に集まる所」を立体で足し合わせる
from fit1 import *;from orient import *
def votes(z,X,L=.0118,rf=(.45,.8),undist=True):
    Kd=z['Kd'];KM=np.array([[Kd[0],0,Kd[2]],[0,Kd[1],Kd[3]],[0,0,1.]]);dist=np.array([Kd[4],Kd[5],0,0.]);S=np.zeros((len(X),len(z['R'])),np.float32);W=S.copy()
    for i in range(len(z['R'])):
        im=cv2.undistort(cv2.imread(z['D']+'/'+z['nm'][i]),KM,dist);p=(X-z['t'][i])@z['R'][i];u=Kd[0]*p[:,0]/p[:,2]+Kd[2];v=Kd[1]*p[:,1]/p[:,2]+Kd[3];x0,y0=int(max(u.min()-60,0)),int(max(v.min()-60,0));x1,y1=int(min(u.max()+60,im.shape[1])),int(min(v.max()+60,im.shape[0]));Q,lf,_=field(im[y0:y1,x0:x1],.6,1.);cl=cv2.resize(z['CLS'][i],(im.shape[1],im.shape[0]),interpolation=0)[y0:y1,x0:x1]
        Q=Q*(cl==0);z0,z1=np.percentile(p[:,2],[2,98]);lv=np.geomspace(z0,z1+1e-3,3);M=[]
        for zz in lv: M.append(sum(burst(Q,lf,Kd[0]*L*r/zz)[0] for r in rf))
        M=np.stack(M);a=np.clip(np.log(p[:,2]/lv[0])/np.log(lv[-1]/lv[0])*2,0,2);k=np.round(a).astype(int);x=np.round(u-x0).astype(int);y=np.round(v-y0).astype(int);g=(x>=0)&(y>=0)&(x<x1-x0)&(y<y1-y0)&(p[:,2]>0)
        S[g,i]=M[k[g],y[g],x[g]];Zs=z['Z'][i];zz=np.zeros(len(X));zz[g]=Zs[np.clip((y[g]+y0)//2,0,Zs.shape[0]-1),np.clip((x[g]+x0)//2,0,Zs.shape[1]-1)]
        d=p[:,2]-zz;W[:,i]=np.where(g&(zz>0),np.where(d<.004,1.,np.exp(-((d-.004)/.004)**2)),0)
    return S,W
if __name__=='__main__':
    from sklearn.metrics import roc_auc_score as auc
    z=pickle.load(open('pad_p2.pkl','rb'));V=z['LC'];TC=V.reshape(-1,52,7,3)[:,:,:3].mean((1,2))
    # 正解の松葉が何枚に写るか
    src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."))
    F=np.array([[0,1,4],[0,4,3],[1,2,5],[1,5,4],[2,0,3],[2,3,5],[3,4,6],[4,5,6],[5,3,6]]);F=(F[None]+7*np.arange(len(V))[:,None,None]).reshape(-1,3).astype(np.int64);A=V[:,:3].mean(1);B=V[:,6];n=np.zeros(len(V));Kd=z['Kd']
    for i in range(len(z['R'])):
        zz=rast((V.reshape(-1,3)-z['t'][i])@z['R'][i],F,Kd[0],Kd[1],Kd[2],Kd[3],1920,1080)[0];q=0
        for f in(.4,.6,.8): x=(A+f*(B-A)-z['t'][i])@z['R'][i];u=np.round(np.c_[Kd[0]*x[:,0]/x[:,2]+Kd[2],Kd[1]*x[:,1]/x[:,2]+Kd[3]]).astype(int);g=(u>=0).all(1)&(u[:,0]<1920)&(u[:,1]<1080);w=np.zeros(len(A));w[g]=np.abs(zz[u[g,1],u[g,0]]-x[g,2])<.0008;q=q+w
        n+=q>=2
    np.save('vis_p2.npy',n);tv=n.reshape(-1,52).mean(1);print('5 枚以上に写る松葉',(n>=5).mean().round(2),'房の平均',np.percentile(tv,[10,50,90]).round(1))
    rng=np.random.default_rng(0);G,Fr=hull(z);Rn=G[rng.integers(len(G),size=6000)];d=KT(TC).query(Rn)[0];Rn=Rn[d>.003]
    for L in(.010,.0125,.015):
        S,W=votes(z,np.r_[TC,Rn],L)
        for nm,s in(('平均',S.mean(1)),('手前だけ',(S*W).sum(1)/(W.sum(1)+3)),('上位 8',np.sort(S*W,1)[:,-8:].mean(1)),('上位 20',np.sort(S*W,1)[:,-20:].mean(1))): m=len(TC);print(L,nm,'AUC 全部 %.3f'%auc(np.r_[np.ones(m),np.zeros(len(Rn))],s),'よく写る房 %.3f'%auc(np.r_[np.ones((tv>8).sum()),np.zeros(len(Rn))],np.r_[s[:m][tv>8],s[m:]]),flush=True)

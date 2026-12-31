# 房の「つながり」は固定し、形は房ごとに写真へ合わせる：軸（短い枝）→ 軸に沿って並ぶ葉の束 → 束から 2 本の松葉 → 曲がった線（2 区間）
# 使い方：fit3.py <pad> <出力> [房の数] [1 房の束の数] [回数]
import re,os
s_=open('fit.py').read().replace('q=K[0]*rn/z[k]','q=K[0]*rn[k]/z[k]').replace('T=np.ones((H,W),np.float32)','T=np.ones((H,W))')   # 太さを区間ごとに
open('fitr.py','w').write(s_)
import fitr;from fitr import *;from scipy.spatial import cKDTree as KT;from scipy.ndimage import distance_transform_edt
def psnr(a,b,m): return -10*np.log10(((a-b)[m]**2).mean())
E_=lambda k,d:float(os.environ.get(k,d))
def geom(p): # 変数 → 線分。返り値は（房・束・2 本・3 点）
    T,A,D,S,H=p['T'],p['A'],p['D'],p['S'],p['H'];NT,NF=D.shape[:2];s=(np.arange(NF)+.5)/NF-.5
    r=T[:,None]+A[:,None]*s[None,:,None];e=np.stack([D+S,D-S],2);r=np.repeat(r[:,:,None],2,2);h=H[:,:,None]
    return np.stack([r,r+.5*e-.25*h,r+e],3)
def segs(p):
    X=geom(p);A=X[...,:2,:].reshape(-1,3);B=X[...,1:,:].reshape(-1,3);C=np.stack([p['C'],p['C']*np.exp(p['E'][:,None])],2);C=np.repeat(C[:,:,None],2,2).reshape(-1,3);O=np.repeat(p['O'].reshape(-1),4);return A,B,np.clip(C,.005,1.2),O
def back(p,gA,gB,gC,gO): # 線分の勾配 → 変数の勾配
    NT,NF=p['D'].shape[:2];s=(np.arange(NF)+.5)/NF-.5;f=lambda g:g.reshape(NT,NF,2,2,3);a,b,c=f(gA),f(gB),f(gC);r=a[...,0,:];m=a[...,1,:]+b[...,0,:];t=b[...,1,:]
    al=(r+m+t).sum(2);d=.5*m+t;e=np.exp(p['E'])[:,None];c=c.sum(2);return dict(T=al.sum(1),A=(al*s[None,:,None]).sum(1),D=d.sum(2),S=d[:,:,0]-d[:,:,1],H=-.25*m.sum(2),C=c[:,:,0]+c[:,:,1]*e,E=(c[:,:,1]*p['C']*e).sum(1),O=gO.reshape(NT,NF,4).sum(2))
LR=dict(T=.00008,A=.0001,D=.0004,S=.0002,H=.0003,C=.012,E=.01,O=.025)
def main(f,out,NT=700,NF=20,IT=500,seed=0):
    z=pickle.load(open(f,'rb'));I,BG,ZL,WT,OX=prep(z);N=len(I);te=np.arange(5,N,10);tr=np.setdiff1d(np.arange(N),te);rng=np.random.default_rng(seed);G,F=hull(z);tag=os.path.basename(f)[4:-4]
    lo=G.min(0)-.0045;g=((G-lo)/.0015+.5).astype(int);V=np.zeros(g.max(0)+4,bool);V[tuple(g.T)]=True;inside=lambda X:V[tuple(np.clip(((X-lo)/.0015+.5).astype(int),0,np.array(V.shape)-1).T)]
    sd=np.load('sd_%s.npz'%tag);SG,SS=sd['G'],sd['a'];od=np.argsort(-SS);kt=KT(SG)
    def place(m,have,sep=.0027):
        o=[];dead=np.zeros(len(SG),bool)
        for h in have: dead[kt.query_ball_point(h,sep)]=True
        for i in od:
            if dead[i]: continue
            o.append(SG[i]);dead[kt.query_ball_point(SG[i],sep)]=True
            if len(o)>=m: break
        return np.array(o)
    def dirs(c,k,L): # 先が葉の中に入る向き。L は房ごとの長さ
        e=rng.normal(size=(len(c),k*4,3))+[0,.6,0];e/=np.linalg.norm(e,axis=-1)[...,None];ok=inside((c[:,None]+e*np.reshape(L,(-1,1,1))).reshape(-1,3)).reshape(len(c),-1);j=np.argsort(~ok,axis=1,kind='stable')[:,:k];return np.take_along_axis(e,j[...,None],1)*np.reshape(L,(-1,1,1))*rng.uniform(.9,1.1,(len(c),k,1))
    def order(D,A): # 束の並び：軸の先ほど軸の向きに近い葉
        c=(D*A[:,None]).sum(-1)/np.linalg.norm(D,axis=-1);j=np.argsort(c,1);return np.take_along_axis(D,j[...,None],1)
    T=place(NT,np.zeros((0,3)));NT=len(T);L0=.0115;D=dirs(T,NF,np.full(NT,L0));A=D.mean(1);A=A/np.linalg.norm(A,axis=1)[:,None]*.003;D=order(D,A)
    S=rng.normal(size=D.shape);S-=D*((S*D).sum(-1)/(D*D).sum(-1))[...,None];S*=(.10*L0/np.linalg.norm(S,axis=-1))[...,None]
    p=dict(T=T,A=A,D=D,S=S,H=np.zeros_like(D),C=np.tile([.12,.22,.12],(NT,NF,1))*rng.uniform(.6,1.4,(NT,NF,1)),E=np.zeros((NT,3)),O=np.full((NT,NF),.6));ad={k:Adam(p[k],LR[k]) for k in p};tryn=np.zeros((NT,NF),int)
    rn=np.tile([.00031,.00026],NT*NF*2);t0=time.time();ls=[];wL,wH,wS=E_('WL',.8),E_('WH',.6),E_('WS',.5)
    def test():
        a,b,c,o_=segs(p);r=[];q=np.zeros((1,3))
        for j in te: o=np.zeros(I[j].shape,np.float32);one(a,b,c,o_,z['R'][j],z['t'][j],z['K1'],*OX[j],I[j],BG[j],ZL[j],WT[j],q,q,q,q[0],o,False,rn);m=np.abs(BG[j]-I[j]).sum(-1)>.06;r.append(psnr(o,I[j],m))
        return np.mean(r)
    def rep(it):
        g=p['O']>.25;l=np.linalg.norm(p['D'],axis=-1);w=np.array([np.median(l[i][g[i]]) if g[i].sum()>2 else np.nan for i in range(NT)]);print('%5.0f s 回 %d 誤差 %.0f 取り置き PSNR %.2f 房の長さ %s 束の数 %s'%(time.time()-t0,it,np.mean(ls[-40:] or [0]),test(),np.nanpercentile(w*1e3,[10,50,90]).round(1),np.percentile(g.sum(1),[10,50,90])),flush=True)
    rep(0)
    for it in range(IT):
        js=rng.choice(tr,2,replace=False);a,b,c,o_=segs(p);gA,gB,gC,gO,l=two(js,a,b,c,o_.copy(),z['R'],z['t'],z['K1'],OX,I,BG,ZL,WT,rn);ls.append(l.sum());fa=.15**(it/IT);g=back(p,gA.sum(0),gB.sum(0),gC.sum(0),gO.sum(0))
        D=p['D'];ln=np.linalg.norm(D,axis=-1)[...,None];w=p['O'][...,None];md=(ln*w).sum(1,keepdims=True)/w.sum(1,keepdims=True);s=np.median(np.abs(g['D']).sum(-1))+1e-9;g['D']+=wL*3*s*(ln-md)/md*D/ln     # 長さは「その房」の平均へ
        H=p['H'];hm=(H*w).sum(1,keepdims=True)/w.sum(1,keepdims=True);sh=np.median(np.abs(g['H']).sum(-1))+1e-9;g['H']=g['H'].mean(1,keepdims=True)*E_('GH',4)+g['H']+wH*sh*(H-hm)/(.1*md)+.15*sh*H/(.1*md)   # 反りは房で共通の分＋1 本ずつの小さな分
        S=p['S'];sn=np.linalg.norm(S,axis=-1)[...,None]+1e-9;ss=np.median(np.abs(g['S']).sum(-1))+1e-9;g['S']+=wS*ss*((sn-.10*ln)/(.05*ln)*S/sn+(S*D).sum(-1,keepdims=True)/ln*D/ln/(.05*ln))
        an=np.linalg.norm(p['A'],axis=1)[:,None]+1e-9;sa=np.median(np.abs(g['A']).sum(-1))+1e-9;g['A']+=.6*sa*(an-.004)/.002*p['A']/an
        for k in ad: ad[k].step(g[k],fa)
        np.clip(p['O'],.02,.95,p['O']);np.clip(p['C'],.01,1,p['C']);np.clip(p['E'],-.7,.9,p['E'])
        if it%50==49 and it<IT*.75:
            a_,b_=np.nonzero((p['O']<.12)&(tryn<2));tryn[a_,b_]+=1   # 消えた束は 2 回まで向きを変えて試す。それでも要らなければ消えたまま＝本数が房ごとに変わる
            if len(a_):
                p['D'][a_,b_]=dirs(p['T'][a_],1,md[a_,0,0])[:,0];p['H'][a_,b_]=hm[a_,0];p['O'][a_,b_]=.4
                for k in('D','S','H','C','O'): ad[k].m[a_,b_]=0;ad[k].v[a_,b_]=0
            w_=p['O'].mean(1);k=np.argsort(w_)[:NT//25];k=k[w_[k]<.15]
            if len(k):
                q=place(len(k),np.delete(p['T'],k,0));k=k[:len(q)];p['T'][k]=q;p['D'][k]=dirs(q,NF,np.full(len(k),L0));p['A'][k]=p['D'][k].mean(1)*.3;p['H'][k]=0;p['O'][k]=.5;p['E'][k]=0;p['C'][k]=np.median(p['C'],(0,1));tryn[k]=0
                for n in ad: ad[n].m[k]=0;ad[n].v[k]=0
        if it%100==99 or it==IT-1: rep(it+1)
    np.savez(out,**p);return p
if __name__=='__main__': a=sys.argv;main(a[1],a[2],*[int(x) for x in a[3:6]])

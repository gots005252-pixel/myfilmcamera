# 房の状態（軸の向き・開き・長さ・垂れ・反り・色・束ごとの濃さ）だけを動かして写真に合わせる → そのあと 1 本ずつ自由にする
# 使い方：fit4.py <tag> <出力> [房の数] [束の数] [状態だけの回数] [1 本ずつの回数]。CEN=true で正解の中心から（上限を見る試験）
import gc,fit3;from fit3 import *;from rays import rays,sph
s_=open('fitr.py').read().replace('BL2=.55','BL2=5.');open('fitb.py','w').write(s_);import fitb   # ぼかした写真用
GA=np.pi*(3-5**.5);UP=np.array([0,1.,0])
def fr(a): u=np.where(np.abs(a[:,1:2])<.95,UP,[1.,0,0]);x=np.cross(u,a);x/=np.linalg.norm(x,axis=1)[:,None];return x,np.cross(a,x)
class St: # 状態 → 房の線
    def __init__(s,T,ax,NF,rng): n=len(T);s.NF=NF;s.T=T.copy();s.ax=ax.copy();s.x,s.y=fr(ax);s.op=np.full(n,np.radians(50.));s.L=np.full(n,.0115);s.g=np.full(n,.06);s.cu=np.zeros(n);s.al=np.full(n,.004);s.C=np.tile([.12,.22,.12],(n,1));s.E=np.zeros((n,3));s.O=np.full((n,NF),.6);s.u=(np.arange(NF)+.5)/NF;s.ph=rng.uniform(0,6.28,n)[:,None]+GA*np.arange(NF);s.js=rng.uniform(.85,1.15,(n,NF));s.sp=rng.normal(size=(n,NF,3));s.br=rng.uniform(.6,1.4,(n,NF,1))
    def mk(s):
        s.rd=np.cos(s.ph)[...,None]*s.x[:,None]+np.sin(s.ph)[...,None]*s.y[:,None];s.th=s.op[:,None]*(1.3-.6*s.u)*s.js;c,q=np.cos(s.th)[...,None],np.sin(s.th)[...,None];e=c*s.ax[:,None]+q*s.rd;s.e=e;s.de=(-q*s.ax[:,None]+c*s.rd)*((1.3-.6*s.u)*s.js)[...,None];ln=s.L[:,None]*(1.1-.2*s.u);s.ln=ln;D=e*ln[...,None]
        S=s.sp-e*(s.sp*e).sum(-1,keepdims=True);S*=(.10*ln/np.linalg.norm(S,axis=-1))[...,None];s.hr=(UP*s.g[:,None,None]+s.rd*s.cu[:,None,None]);H=-s.hr*ln[...,None]   # 曲がり：中ほどが -H/4 だけ持ち上がる
        return dict(T=s.T-s.ax*s.al[:,None]*.5+s.ax*0,A=s.ax*s.al[:,None],D=D,S=S,H=H*1.,C=np.repeat(s.C[:,None],s.NF,1)*s.br,E=s.E,O=s.O)
    def grad(s,g): # D・H の勾配 → 状態
        l=s.ln[...,None];D=s.e*l;w=np.cross(D,g['D']).sum(1)+np.cross(-s.rd*s.cu[:,None,None]*l,g['H']).sum(1)+np.cross(s.ax*s.al[:,None],g['A']-.5*g['T'])
        return dict(T=g['T'],w=w,op=(s.de*l*g['D']).sum((1,2)),L=((s.e*g['D']-s.hr*g['H']).sum(-1)*(1.1-.2*s.u)).sum(1),g=-(l[...,0]*g['H'][...,1]).sum(1),cu=-(l*s.rd*g['H']).sum((1,2)),C=(g['C']*s.br).sum(1),E=g['E'],O=g['O'])
SLR=dict(T=.0001,w=E_('WA',.04),op=.02,L=.00025,g=.02,cu=.015,C=.01,E=.02,O=.02)
def setup(z):
    I,BG,ZL,WT,OX=prep(z);b=lambda a:cv2.GaussianBlur(a,(0,0),np.sqrt(5.-.55));IB=nb.typed.List([b(a) for a in I]);BB=nb.typed.List([b(a) for a in BG]);return z,I,BG,ZL,WT,OX,IB,BB
def seeds(z,tag,NT,sep=.0027):
    sd=np.load('sd_%s.npz'%tag);G,a=sd['G'],sd['a'];kt=KT(G);dead=np.zeros(len(G),bool);o=[]
    for i in np.argsort(-a):
        if dead[i]: continue
        o.append(i);dead[kt.query_ball_point(G[i],sep)]=True
        if len(o)>=NT: break
    return G[o]
def axis0(z,T):
    E,A,B,W=rays(z,T);w=np.clip(A[:,:,1:6].mean(2),0,None);m=(w[...,None]*E).sum(1)/(w.sum(1)[:,None]+1e-9);m/=np.linalg.norm(m,axis=1)[:,None]+1e-9;return m
def main(tag,out,NT=700,NF=20,IA=300,IB_=200,seed=0,verbose=True):
    z=pickle.load(open('pad_%s.pkl'%tag,'rb'));z.pop('im');N=len(z['R']);te=np.arange(5,N,10);tr=np.setdiff1d(np.arange(N),te);rng=np.random.default_rng(seed)
    if os.environ.get('CEN')=='true': from evs import truth;off=np.array([0,.7,.9])*1e-3;P,Ii,K=z['ND'];T=np.array([P[Ii==i][:,0].mean(0) for i in range(len(K))])+off
    else: T=seeds(z,tag,NT,E_('SEP',.0027))
    nz=np.load(os.environ['NET']);T=nz['T'][:NT];ax=nz['A'][:NT].copy();l0=nz['L'][:NT].copy();NT=len(T);gc.collect();z,I,BG,ZL,WT,OX,IBl,BBl=setup(z);z.pop('Z');z.pop('CLS');gc.collect();s=St(T,ax,NF,rng);s.L=np.clip(l0,.005,.02);ad={k:Adam(np.zeros((NT,3)) if k=='w' else getattr(s,k),v) for k,v in SLR.items()};rn=np.tile([.00031,.00026],NT*NF*2);t0=time.time();ls=[]
    def test(p):
        a,b,c,o_=segs(p);r=[];q=np.zeros((1,3))
        for j in te: o=np.zeros(I[j].shape,np.float32);one(a,b,c,o_,z['R'][j],z['t'][j],z['K1'],*OX[j],I[j],BG[j],ZL[j],WT[j],q,q,q,q[0],o,False,rn);m=np.abs(BG[j]-I[j]).sum(-1)>.06;r.append(psnr(o,I[j],m))
        return np.mean(r)
    def save(p): np.savez(out,**p,ax=s.ax,op=s.op,L=s.L,g=s.g,cu=s.cu)
    for it in range(IA):
        p=s.mk();a,b,c,o_=segs(p);js=rng.choice(tr,2,replace=False);sh=it>=IA*.6;f=fitr.two if sh else fitb.two
        gA,gB,gC,gO,l=f(js,a,b,c,o_.copy(),z['R'],z['t'],z['K1'],OX,I if sh else IBl,BG if sh else BBl,ZL,WT,rn);ls.append(l.sum());g=s.grad(back(p,gA.sum(0),gB.sum(0),gC.sum(0),gO.sum(0)));fa=.15**(it/IA)
        for k,v0,sc,wt in(('op',.87,.35,.15),('L',l0,.003,E_('WLN',.3)),('g',.06,.05,E_('WG',.6)),('cu',0,.1,.2)): g[k]=g[k]+wt*(np.median(np.abs(g[k]))+1e-12)*(getattr(s,k)-v0)/sc*1.5   # 弱い事前の広がり（全体の中央へ）
        if E_('SP',0): g['O']+=E_('SP',0)*np.median(np.abs(g['O']))*(.35/(.1+s.O.mean(1,keepdims=True)))*(it<IA*.6)   # 要らない房を房ごと消す
        for k in ad: ad[k].step(g[k],fa)
        w=ad['w'].x;t_=np.linalg.norm(w,axis=1)[:,None]+1e-12;kx=w/t_
        for nm in('ax','x','y'): v=getattr(s,nm);v[:]=v*np.cos(t_)+np.cross(kx,v)*np.sin(t_)+kx*(kx*v).sum(1,keepdims=True)*(1-np.cos(t_))
        w[:]=0;np.clip(s.op,.2,1.6,s.op);np.clip(s.L,.005,.020,s.L);np.clip(s.g,-.3,.8,s.g);np.clip(s.cu,-.4,.4,s.cu);np.clip(s.O,.02,.95,s.O);np.clip(s.C,.01,1,s.C);np.clip(s.E,-.7,.9,s.E)
        if E_('SP',0) and it in(int(IA*.25),int(IA*.45),int(IA*.6)): # 房の間引き：ほかの房で説明できる物を外す
            k=np.nonzero(s.O.mean(1)*s.L>E_('CUT',.22)*.0115)[0]
            for nm in('T','ax','x','y','op','L','g','cu','al','C','E','O','ph','js','sp','br'): setattr(s,nm,getattr(s,nm)[k].copy())
            for nm in ad: a_=ad[nm];a_.m=a_.m[k];a_.v=a_.v[k];a_.x=np.zeros((len(k),3)) if nm=='w' else getattr(s,nm)
            NT=len(k);rn=np.tile([.00031,.00026],NT*NF*2);print('房',NT,flush=True)
        if it%100==99: print('%5.0f s 状態 %d PSNR %.2f 長さ %s 開き %s 垂れ %s'%(time.time()-t0,it+1,test(s.mk()),np.percentile(s.L*1e3,[10,50,90]).round(1),np.degrees(np.percentile(s.op,[10,50,90])).round(),np.percentile(s.g,[10,50,90]).round(2)),flush=True)
    p=s.mk();save(p)
    if not IB_: return
    q=p;p={k:np.array(v,float) for k,v in p.items()};ad={k:Adam(p[k],LR[k]*.6) for k in p};D0,H0,S0=p['D'].copy(),p['H'].copy(),p['S'].copy()
    for it in range(IB_): # 1 本ずつ：状態から離れすぎない範囲で写真に合わせる
        a,b,c,o_=segs(p);js=rng.choice(tr,2,replace=False);gA,gB,gC,gO,l=fitr.two(js,a,b,c,o_.copy(),z['R'],z['t'],z['K1'],OX,I,BG,ZL,WT,rn);g=back(p,gA.sum(0),gB.sum(0),gC.sum(0),gO.sum(0));m=lambda x:np.median(np.abs(x).sum(-1))+1e-12;ln=np.linalg.norm(D0,axis=-1)[...,None]
        g['D']+=m(g['D'])*(p['D']-D0)/(.25*ln);g['H']+=m(g['H'])*(p['H']-H0)/(.12*ln);g['S']+=m(g['S'])*(p['S']-S0)/(.05*ln)
        for k in ad: ad[k].step(g[k],.15**(it/IB_))
        np.clip(p['O'],.02,.95,p['O']);np.clip(p['C'],.01,1,p['C']);np.clip(p['E'],-.7,.9,p['E'])
        if it%100==99: print('%5.0f s 1 本ずつ %d PSNR %.2f'%(time.time()-t0,it+1,test(p)),flush=True)
    np.savez(out.replace('.npz','_n.npz'),**p,ax=s.ax,op=s.op,L=s.L,g=s.g,cu=s.cu)
if __name__=='__main__': a=sys.argv;main(a[1],a[2],*[int(x) for x in a[3:7]])

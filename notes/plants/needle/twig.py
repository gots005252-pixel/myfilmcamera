# 房 → 枝（棚）ごとに分ける → 棚ごとに主な枝を 1 本通し、房まで小枝をつなぐ。使い方：twig.py <scan> <harness> 60
s_=open('grow.py').read();exec(s_[:s_.index("GMIN=float")])
import evi,infer;from evi import dens;from infer import resamp,cum,plen as pl_,orders,look3
from scipy.cluster.hierarchy import linkage,fcluster;from sklearn.metrics import silhouette_score as sil
z=pickle.load(open('pad_%s.pkl'%TAG,'rb'));g=np.load('g_%s.npz'%TAG);ok=g['O'].mean(1)>.3;T=g['T'][ok];Dn_=g['D'][ok];ax=(Dn_*g['O'][ok][...,None]).mean(1);ax/=np.linalg.norm(ax,axis=1)[:,None]+1e-9
TR0=pickle.load(open('/tmp/tree_%s.pkl'%TAG,'rb'));orders(TR0);tk=TR0[0];n_=max(3,int((tk['r']>.0008).sum()));tk['P'],tk['r']=tk['P'][:n_],tk['r'][:n_]   # 幹の先の糸のような延びは切る
def groups(T,ys=2.,lo=3,hi=25): X=T*[1,ys,1];L=linkage(X,'ward');c={n:fcluster(L,n,'maxclust') for n in range(lo,hi)};s={n:sil(X,c[n]) for n in c};n=max(s,key=s.get);return c[n]
lab=groups(T);log('棚の数',lab.max(),np.bincount(lab)[1:])
kd=KT(resamp(tk['P'],.001));tkP=resamp(tk['P'],.001);tkr=np.interp(np.linspace(0,1,len(tkP)),cum(tk['P'])/pl_(tk['P']),tk['r'])
def quad(a,m,b,n=12): u=np.linspace(0,1,n)[:,None];return (1-u)**2*a+2*u*(1-u)*(2*m-.5*(a+b))+u*u*b
SL,SS=0.,.2   # 主な枝はほぼ水平に出る（盆栽の松の一般の姿。学習ではなく決め打ち）
def under(Q): # 枝は棚の下側を通り、小枝が上へ出る：近くの房のうち低い方（15 %）の高さ
    j=KT(Q[:,[0,2]]).query_ball_point(Q[:,[0,2]],.012);return np.c_[Q[:,0],[np.percentile(Q[i,1],15) for i in j],Q[:,2]]-[0,.001,0]
def main_branch(Q,it=int(os.environ.get('IT','600'))):
    n=len(Q);d=np.linalg.norm(Q[:,None]-tkP[None],axis=-1).min(1);Qd=under(Q);o_=np.argsort(-d);far=Qd[o_[n//8:n//8+max(3,n//6)]].mean(0);rm=.00028*np.sqrt(n)
    H_=np.ones(3)   # 房からの隔たりは、上下を軽く見る（房は枝の上に立つ）
    def cost(p):
        a=tkP[int(np.clip(p[0],0,len(tkP)-1))];P=quad(a,p[1:4],p[4:7]);r=np.linspace(1.15,.5,len(P))*p[7];L=pl_(P);e=cov(P,r);dq=KT(resamp(P,.002)*H_).query(Qd*H_)[0];v=P[-1]-a;h=np.hypot(v[0],v[2])+1e-9;w=p[1:4]-.5*(a+p[4:7])
        return WE*e/(2e3*p[7]*L*1e3)-np.mean(np.minimum(dq,.03))/.008-.3*((v[1]/h-SL)/SS)**2-.5*np.log(p[7]/rm)**2-3*(np.linalg.norm(w)/np.linalg.norm(v))**2-L/.15
    best=(-9e9,None)
    for q in range(300):
        a=rg.integers(len(tkP)//8,len(tkP));p=np.r_[a,.5*(tkP[a]+far)+rg.normal(0,.004,3),far+rg.normal(0,.004,3),rm];e=cost(p)
        if e>best[0]: best=(e,p)
    e,p=best
    for q in range(it):
        f=.12**(q/it);p2=p.copy();u=rg.random()
        if u<.35: p2[0]+=rg.normal()*14*f
        elif u<.6: p2[1:4]+=rg.normal(0,.007,3)*f
        elif u<.85: p2[4:7]+=rg.normal(0,.007,3)*f
        else: p2[7]*=np.exp(rg.normal()*.25*f)
        if not .0004<p2[7]<.008: continue
        e2=cost(p2)
        if e2>e: e,p=e2,p2
    a=tkP[int(np.clip(p[0],0,len(tkP)-1))];P=quad(a,p[1:4],p[4:7]);return P,np.linspace(1.15,.5,len(P))*p[7],e
WE=float(os.environ.get('WE','4'))
def build(T,ax,lab):
    TR=[dict(P=tk['P'],r=tk['r'],pa=-1,inf=False,tuft=[])];cov(tk['P'],tk['r'],1)
    ks=sorted(range(1,lab.max()+1),key=lambda k:-(lab==k).sum())
    for k in ks:
        g=np.nonzero(lab==k)[0];Q=T[g];P,r,e=main_branch(Q);cov(P,r,1);m=len(TR);TR.append(dict(P=P,r=r,pa=0,inf=False,e=e,tuft=[]))
        # 小枝：枝元に近い房から順に、向きがなめらかで回り道にならない所へつなぐ
        N_=resamp(P,.002);nd=[N_];nb_=[np.full(len(N_),m)];ln=[np.linspace(0,pl_(P),len(N_))];tg=[np.gradient(N_,axis=0)];dm=KT(N_).query(Q)
        for j in np.lexsort((dm[0],)):
            A_=np.concatenate(nd);B_=np.concatenate(nb_);Ln=np.concatenate(ln);Tg=np.concatenate(tg);Tg=Tg/(np.linalg.norm(Tg,axis=1)[:,None]+1e-9);v=Q[j]-A_;l=np.linalg.norm(v,axis=1)+1e-9;co=(v*Tg).sum(1)/l;q=np.argmin(l*(1+.5*np.maximum(0,.55-co))+.25*Ln)
            x=A_[q];b=int(B_[q]);
            if l[q]<.0012: TR[b]['tuft'].append(int(g[j]));continue
            h=.35*l[q];c1=x+.6*h*Tg[q]+.4*h*v[q]/l[q];c2=Q[j]-h*(.6*ax[g[j]]+.4*v[q]/l[q]);u=np.linspace(0,1,max(4,int(l[q]/.0015)))[:,None];C_=(1-u)**3*x+3*u*(1-u)**2*c1+3*u*u*(1-u)*c2+u**3*Q[j]
            i=len(TR);TR.append(dict(P=C_,r=np.full(len(C_),.0004),pa=b,inf=True,tuft=[int(g[j])]));nd.append(C_[1:]);nb_.append(np.full(len(C_)-1,i));ln.append(Ln[q]+np.linspace(0,l[q],len(C_))[1:]);tg.append(np.gradient(C_,axis=0)[1:])
    # 太さ：先にある房の数から（枝分かれの前後で断面積がほぼ等しい）
    ch=[[] for _ in TR];[ch[b['pa']].append(i) for i,b in enumerate(TR) if b['pa']>=0]
    def cnt(i): return max(1,len(TR[i]['tuft']))+sum(cnt(c) for c in ch[i])
    for i,b in enumerate(TR):
        if b['inf']: r=.00028*cnt(i)**.5;b['r']=np.linspace(r,max(.8*r,.00025),len(b['P']))
    orders(TR);return TR
if __name__=='__main__':
    TR=pickle.load(open('twig_%s.pkl'%TAG,'rb'))['TR'] if '--ev' in sys.argv else build(T,ax,lab);log('枝',np.bincount([b['od'] for b in TR]));pickle.dump(dict(TR=TR,T=T,lab=lab),open('twig_%s.pkl'%TAG,'wb'))
    LC=z['LCT'];evi.ev(TR0,TR0,SKT,LC,None,'前の認識');evi.ev(TR,TR0,SKT,LC,None,'房からの枝')
    P,qi=dens([b['P'] for b in SKT]);od=np.array([b['od'] for b in SKT])[qi]
    for nm,X in(('前の認識',TR0),('房からの枝',TR)):
        for o_ in((0,1),(2,9)) if nm!='前の認識' else ((0,9),):
            B=[b['P'] for b in X if o_[0]<=b['od']<=o_[1]];d=KT(dens([b['P'] for b in X])[0]).query(P)[0];dT=KT(P).query(dens(B)[0])[0];print(nm,o_,'段ごとの再現 3 mm',[round(100*(d[od==o]<.003).mean()) for o in range(4)],'5 mm',[round(100*(d[od==o]<.005).mean()) for o in range(4)],'正しさ 3/5 mm',round(100*(dT<.003).mean()),round(100*(dT<.005).mean()))
    M=[b for b in TR if b['od']==1];n=0;off=[]
    for b in SKT:
        if b['od']!=1: continue
        d=[np.median(KT(dens([x['P']])[0]).query(dens([b['P']])[0])[0]) for x in M];j=int(np.argmin(d));n+=d[j]<.006;d_=0;off.append((float(round(1e3*d[j],1)),float(round(1e3*np.linalg.norm(M[j]['P'][0]-b['P'][0]),1)),round(float(np.median(M[j]['r'])/np.median(b['r'])),2)))
    print('主な枝：中央で 6 mm 以内 %d/11'%n,'(ずれ, 付け根のずれ mm, 太さの比)',off)

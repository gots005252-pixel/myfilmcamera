# 形だけの模擬の木（写真は描かない）：<maple|pine> <乱数> → sim_<kind><seed>.pkl。隠れ・色分けは正解の形から作り、「認識できた枝」は写る枚数で決める
import re,sys,math,random,pickle,numpy as np,numba as nb
from scipy.spatial import cKDTree as KT
KIND,SEED=sys.argv[1],int(sys.argv[2]);s=open('scene3.py').read()
g=s[s.index("nv=lambda a"):s.index("# 机・壁")];g=s[s.index("class Acc:"):s.index("nv=lambda a")]+g
kind={'maple':'bonsai','pine':'pine'}[KIND];objs={};SK=[];CL=[]
def mat(*a,**k): return None
def mesh(c,V,F,m,smooth=True): objs.setdefault(c,[]).append((np.array(V,float),F))
random.seed(SEED);np.random.seed(SEED);rj=np.random.default_rng(SEED+100)
g=g.replace("default_rng(11)","default_rng(%d)"%(11+SEED))
if SEED!=5: # 主な枝の向き・長さと幹の曲がりを変える
    g=g.replace("for i,(az,L) in enumerate([(20,.075),(170,.08),(275,.06),(75,.055),(210,.055),(330,.05),(120,.04)]):","for i,(az,L) in enumerate([(a+rj.normal(0,25),l*rj.uniform(.8,1.2)) for a,l in [(20,.075),(170,.08),(275,.06),(75,.055),(210,.055),(330,.05),(120,.04)]]):")
    g=re.sub(r"for k,az,L,r in (\[.*?\]):",r"for k,az,L,r in [(k,az+rj.normal(0,25),L*rj.uniform(.8,1.2),r) for k,az,L,r in \1]:",g)
exec(g)
def tri(F): return np.array([(f[0],f[i],f[i+1]) for f in F for i in range(1,len(f)-1)],np.int64)
V=[];F=[];C=[];o=0;cid={'葉':1,'幹と枝':2,'神':2}
for k,l in objs.items():
    for v,f in l: q=tri(f);V.append(v);F.append(q+o);C.append(np.full(len(q),cid.get(k,3)));o+=len(v)
V=np.concatenate(V);F=np.concatenate(F);C=np.concatenate(C);lv=objs['葉'][0][0]
src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."))
import json;js=json.load(open('/home/claude/S5/Scan_20261227_173243/scan.json'));ph=js['photos'];sel=np.linspace(0,len(ph)-1,72).astype(int);tp=dict(R=np.array([ph[k]['R'] for k in sel]).reshape(-1,3,3),t=np.array([ph[k]['t'] for k in sel])*(.88 if KIND=='maple' else 1.)+[0,(.125 if KIND=='maple' else .12)-.045,0]);ix=np.linspace(0,len(tp['R'])-1,32).astype(int)
R=tp['R'][ix];t=tp['t'][ix];W,H=960,540;K=np.array([1378.*.5*1.0,0,0,0.]);import json
fx=json.load(open('/home/claude/S5/Scan_20261227_173243/scan.json'))['colorIntrinsics']['fx'];K=np.array([fx/2,fx/2,479.5,269.5])
Z=np.zeros((32,H,W),np.float32);CLS=np.full((32,H,W),2,np.uint8)   # 0 葉・不明 1 枝 2 何もない
SKT=[dict(P=b[3],r=b[4],pa=b[0],pk=b[1],od=b[2]) for b in SK]
def dens(pl,st=.0007):
    o=[];q=[]
    for k,p in enumerate(pl):
        for a,b in zip(p[:-1],p[1:]): n=max(1,int(np.linalg.norm(b-a)/st));f=(np.arange(n)+.5)[:,None]/n;o.append(a*(1-f)+b*f);q.append(np.full(n,k))
    return np.concatenate(o),np.concatenate(q)
n=[np.zeros(len(b['P'])) for b in SKT]
for i in range(32):
    z,d=rast((V-t[i])@R[i],F,*K,W,H);g=d>=0;c=C[d.clip(0)];CLS[i]=np.where(g,np.where(c==2,1,0),2);Z[i]=np.where(g,z,0)
    for k,b in enumerate(SKT):
        p=(b['P']-t[i])@R[i];u=np.round(K[0]*p[:,0]/p[:,2]+K[2]).astype(int);v=np.round(K[1]*p[:,1]/p[:,2]+K[3]).astype(int);ok=(u>=0)&(u<W)&(v>=0)&(v<H);n[k][ok]+=np.abs(z[v[ok],u[ok]]-p[ok,2])<b['r'][ok]*1.3+.0006
# 認識できた枝：4 枚以上に写る点が続く所。小枝は 3 割を取りこぼす
rng=np.random.default_rng(SEED);TR=[];mp={}
for k,b in enumerate(SKT):
    if b['od']>0 and b['pa'] not in mp: continue
    if b['od']==3 or rng.random()<((0,.1,.6) if KIND=="maple" else (0,.1,.5))[b["od"]]: continue
    w=n[k]>=4;g=np.nonzero(w)[0]
    if b['od']==0: a=len(w)
    else:
        if len(g)<2 or w.mean()<.35: continue
        a=g[-1]+1
    if a<3: continue
    P=b['P'][:a]+rng.normal(0,.0006,(a,3));P=P[np.linspace(0,a-1,max(3,a//2 if a>12 else a)).astype(int)];mp[k]=len(TR);TR.append(dict(P=P,r=np.interp(np.linspace(0,1,len(P)),np.linspace(0,1,a),b['r'][:a]),pa=-1 if b['od']==0 else mp[b['pa']]))
Z=np.where(Z>0,Z+np.random.default_rng(1).normal(0,.0008,Z.shape),0).astype(np.float32)
nl=20 if KIND=='maple' else 7;LC=lv.reshape(-1,nl,3)
pot=.045 if KIND=='maple' else .036
pickle.dump(dict(TR=TR,CLS=CLS,Z=Z,R=R,t=t,K=K,SKT=SKT,LV=LC,YR2=pot+.004,nv=n,V=V,F=F,C=C),open('sim_%s%d.pkl'%(KIND,SEED),'wb'))
od=np.array([b['od'] for b in SKT]);print(KIND,SEED,'枝',np.bincount(od),'認識',len(TR),'段ごとの見える割合',[round(np.mean(np.concatenate([n[k]>=4 for k in np.nonzero(od==o)[0]])),2) for o in range(od.max()+1)],'葉',len(LC))

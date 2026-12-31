# 採点：認識できていない枝だけを見る
import sys,pickle,time,numpy as np
from infer import *
def dens(pl,st=.0007): Q=[resamp(p,st) for p in pl];return np.concatenate(Q),np.concatenate([np.full(len(q),k) for k,q in enumerate(Q)])
def main1(TR,k): # 主な枝の番号
    while TR[k]['pa']>=0 and TR[TR[k]['pa']]['pa']>=0: k=TR[k]['pa']
    return k
def ev(TR,T0,SKT,LC,see=None,name='',nv=None):
    P,qi=dens([b['P'] for b in SKT]);od=np.array([b['od'] for b in SKT]);A,_=dens([b['P'] for b in T0]);d0=KT(A).query(P)[0];un=d0>.003
    I=[b for b in TR if b.get('inf')];o=dict(n=len(I));m0=sum(1 for k,b in enumerate(SKT) if b['od']==1 and un[qi==k].mean()>.6);n1=[b for b in I if b['od']==1];m1=0
    for k,b in enumerate(SKT):
        if b['od']==1 and un[qi==k].mean()>.6 and n1: m1+=(KT(dens([x['P'] for x in n1])[0]).query(P[qi==k])[0]<.006).mean()>.6
    o['無い主な枝']='%d 本中 %d（置いた %d）'%(m0,m1,len(n1))
    if I:
        B,bi=dens([b['P'] for b in I]);d=KT(B).query(P)[0];dT=KT(P).query(B)[0];o['見えない枝の再現 3/5/8mm']=[round(100*(d[un&(od[qi]>0)]<x).mean()) for x in(.003,.005,.008)];
        if nv is not None: q=np.concatenate([np.interp(np.linspace(0,1,(qi==k).sum()),np.linspace(0,1,len(n)),n) for k,n in enumerate(nv)]);h=un&(q<.5)&(od[qi]>0);o['うち 1 枚にも写らない枝 %']=round(100*h.sum()/(un&(od[qi]>0)).sum());o['その再現 3/5/8mm']=[round(100*(d[h]<x).mean()) for x in(.003,.005,.008)]
        o['推測の正しさ 3/5/8mm']=[round(100*(dT<x).mean()) for x in(.003,.005,.008)];o['長さの比']=round(float(len(B)/max(1,(un&(od[qi]>0)).sum())),2)
    # 葉がどの主な枝につながるか
    Pt,ti=dens([b['P'] for b in SKT]);mt=np.array([main1(SKT,k) for k in range(len(SKT))]);E,ei=dens([b['P'] for b in TR]);me=np.array([main1(TR,k) for k in range(len(TR))]);
    # 推定の主な枝 → 正解の主な枝（近い方）
    mp={}
    for k in set(me):
        if TR[k]['pa']<0: mp[k]=0;continue
        q=resamp(TR[k]['P'],.0007);q=q[len(q)//4:];dd,j=KT(Pt).query(q);mp[k]=np.bincount(mt[ti[j]]).argmax() if np.median(dd)<.008 else -1
    c=LC.mean(1);gt=mt[ti[KT(Pt).query(c)[1]]];g=gt!=0;de,j=KT(E).query(c);pr=np.array([mp[m] for m in me[ei[j]]]);o['葉→主な枝 正しい%']=round(100*(pr==gt)[g].mean());o['葉から枝 mm 中央/9割']=[round(1e3*float(x),1) for x in np.percentile(de,[50,90])]
    if I: rr=np.concatenate([np.interp(np.linspace(0,1,len(resamp(b['P'],.0007))),np.linspace(0,1,len(b['r'])),b['r']) for b in I]);rt=np.concatenate([np.interp(np.linspace(0,1,(qi==k).sum()),np.linspace(0,1,len(b['r'])),b['r']) for k,b in enumerate(SKT)]);d,j=KT(P).query(B);o['太さの比']=round(float(np.median((rr/rt[j])[d<.003])),2)
    if see and I: F,_=see(B);o['空に出る%']=round(100*float((F>.1).mean()),1)
    print(name,o,flush=True);return o
if __name__=='__main__':
    DP=1 if 'deep' in sys.argv else 0;KW={x.split('=')[0]:float(x.split('=')[1]) for x in sys.argv if '=' in x};RND='rnd' in KW and KW.pop('rnd')
    for f in [x for x in sys.argv[1:] if '=' not in x and x!='deep']:
        z=pickle.load(open('sim_%s.pkl'%f,'rb'));a=[z[k] for k in('CLS','Z','R','t','K','YR2')];see=lambda X:look(np.asarray(X,float),*a[:5],.004);T0=z['TR'];orders(T0);print('==',f,'認識',len(T0));LC=z['LV'];ev(T0,T0,z['SKT'],LC,see,'推測なし')
        t0=time.time();TR,M,S=infer(T0,*a,np.random.default_rng(0),deep=1 if 'pine' in f or DP else 0,**KW);ev(TR,T0,z['SKT'],LC,see,'推測 %.0fs'%(time.time()-t0),z['nv'])
        if not RND: continue
        n=np.bincount([b['od'] for b in TR if b.get('inf')],minlength=9);T2,_,_=infer(T0,*a,np.random.default_rng(0),deep=1 if 'pine' in f or DP else 0,use_photo=False,use_leaf=False,fixn=n,verbose=lambda *a:0);ev(T2,T0,z['SKT'],LC,see,'学んだ形をでたらめに置く',z['nv'])

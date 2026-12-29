from ev2 import *;from sparse import *
import pickle
pn,rn=float(sys.argv[1])/1e3,float(sys.argv[2]);vw=views(pn,rn);use=range(len(vw.I));step=.002;S={};print('写真',len(vw.I),'撮影位置の誤差',pn*1e3,rn)
for i in(1,7): X,N=sample(T['B%d'%i],T['T%d'%i],step,np.random.default_rng(0));S[i]=(X+N*wobble(X,.002,i)[:,None],N,T['H%d'%i][KT(T['B%d'%i]).query(X)[1]])
scene=np.concatenate([S[i][0] for i in S]);R=((.006,.0012,.0015,.05),(.003,.0009,.0010,.08),(.0015,.0009,.0006,.15))
def show(k,Y,N,ex=''):
    e=err(Y,tr);a=up&(np.abs(H)>.0005);b=up&(np.abs(H)<1e-6);print('  %-26s 全体 平均 %.2f 中央 %.2f 9割 %.2f｜なめらかな所 中央 %.2f 9割 %.2f｜要素の所 中央 %.2f 9割 %.2f mm%s'%(k,e[up].mean(),np.median(e[up]),np.percentile(e[up],90),np.median(e[b]),np.percentile(e[b],90),np.median(e[a]),np.percentile(e[a],90),ex),flush=True)
def det(h): # 要素の見つけ方：正解の要素（つながった塊）のうち見つかった数、余計な塊
    nb,ok=knn(X0,N0);t,k=comps(np.abs(H)>.0005,nb,ok);f=np.abs(h)>.0005;hit=tot=0
    for q in range(k):
        m=(t==q)&up
        if m.sum()<4: continue
        tot+=1;hit+=(f&(np.sign(h)==np.sign(H)))[m].mean()>.3
    return '　要素 %d/%d 見つけた、余計な所 %.1f%%'%(hit,tot,100*(f&(np.abs(H)<1e-6)&up).sum()/(up&(np.abs(H)<1e-6)).sum())
for i in map(int,sys.argv[3].split(',')):
    X0,N0,H=S[i];tr=truth(i);N1=normals(X0,N0,24);up=(X0[:,1]>.004)&(volume(vw,X0,N1,scene,step,np.zeros(1),use,sp_=.0009)[2]>=3);print('==',NAME[i],'点',up.sum(),'要素の割合 %.0f%%'%(100*(np.abs(H[up])>.0005).mean()));show('初めの形',X0,N1);h=points(vw,X0,N1,scene,step,use)[1];show('点ごと（今の方式）',h[0],h[1])
    r=run2(vw,X0,N1,scene,step,use)[-1];show('面ごとに粗い・滑らか',r['X'],r['N'],'　面 %d'%(r['lab'].max()+1))
    b=base(vw,X0,N1,scene,step,use,R);show('土台だけ',b['X'],b['N'],'　面 %d'%(b['lab'].max()+1));skip=None
    for it in(1,2):
        h,l,k,K,G=elements(vw,b['X'],b['N'],scene,step,use);show('土台＋点在する要素 %d'%it,b['X']+h[:,None]*b['N'],b['N'],det(h)+'（候補 %d → 採用 %d）'%(K,k))
        if it==1: skip=np.abs(h)>0;b=base(vw,b['X'],b['N'],scene,step,use,R[1:],skip=skip);show('要素を除いて土台を決め直す',b['X'],b['N'],'　面 %d'%(b['lab'].max()+1))
    pickle.dump(dict(b=b,h=h,l=l,H=H,up=up,X0=X0,N1=N1,G=G),open('/home/claude/syn2/res_%d_%s.pkl'%(i,sys.argv[1]),'wb'))

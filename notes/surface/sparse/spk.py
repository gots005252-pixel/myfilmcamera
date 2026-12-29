import sys;sys.path.insert(0,'/home/claude/scr')
s=open('/home/claude/syn/real.py').read().replace("from hyb import *","from pick import *");sys.argv=['x','スピーカー','1','2.5'];exec(s[:s.index("for k,h in list(enumerate(run2")])
vw.lab=[cv2.cvtColor(o.img(i),cv2.COLOR_BGR2LAB).astype(np.float32) for i in range(len(o.f))];b=base(vw,X0,N0,X,step,tr,R);rep('土台だけ',b['X'],b['N'],'　面 %d'%(b['lab'].max()+1))
for it in(1,2):
    F,cn=looks(vw,b['X'],b['N'],X,step,tr,1.);el,K,z=anomalies(F,cn,b['X'],b['N'],step,1.);e,st=lift(vw,b['X'],b['N'],X,step,tr,el,K,1.);Y=b['X']+e[:,None]*b['N'];rep('土台＋要素 %d'%it,Y,b['N'],'　候補 %d、うち高さあり %d'%(K,(st==1).sum()))
    if it==1: b=base(vw,b['X'],b['N'],X,step,tr,R[1:],skip=el>=0)
Z,M,a=local(vw,Y,b['N'],X,step,tr,1.);rep('土台＋要素＋起伏',Z,M);Q,W,a=blend(vw,P_[0],P_[1],Z,M,X,step,tr,1.,z=-1.);rep('場所ごとに選ぶ',Q,W,'　土台＋要素 %.0f%%'%(100*a.mean()));np.savez('r3_spk.npz',XP=P_[0],XZ=Z,XQ=Q,N=M,g=g,el=el,st=st,e=e)
from lib import box
ax,pos=box('/home/claude/q6S')
for i,j,s in((1,1,'天板'),(0,0,'側面-'),(0,1,'側面+'),(2,0,'裏'),(2,1,'前')):
    n=ax[i]*(1 if j else -1);r=[]
    for k,Y in(('点ごと',P_[0]),('土台＋要素',Z),('場所ごと',Q)): d,m=tk.query(Y);q=(N[m]@n>.95)&(np.abs(X[m]@ax[i]-pos[i,j])<.003)&g;h=(Y[q]@ax[i]-pos[i,j])*(1 if j else -1)*1e3;r.append('%s %.2f(%+.2f)'%(k,np.median(np.abs(h)),np.median(h)))
    print('  ',s,r)

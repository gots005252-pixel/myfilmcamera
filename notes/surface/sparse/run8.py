import re
s=open('/home/claude/syn/run7.py').read();i=s.index("    r=run2(");j=s.index("    pickle.dump(");head=s[:i]+s[j:j]
exec(s[:s.index("for i in map(int")])
import glob
vw.lab=[cv2.cvtColor(cv2.imread(f),cv2.COLOR_BGR2LAB).astype(np.float32) for f in sorted(glob.glob('/home/claude/syn2/in/*.png'))]
for i in map(int,sys.argv[3].split(',')):
    X0,N0,H=S[i];tr=truth(i);N1=normals(X0,N0,24);up=(X0[:,1]>.004)&(volume(vw,X0,N1,scene,step,np.zeros(1),use,sp_=.0009)[2]>=3);print('==',NAME[i],'点',up.sum(),'要素の割合 %.0f%%'%(100*(np.abs(H[up])>.0005).mean()));show('初めの形',X0,N1);h=points(vw,X0,N1,scene,step,use)[1];show('点ごと（今の方式）',h[0],h[1]);pw=h
    r=run2(vw,X0,N1,scene,step,use)[-1];show('面ごとに粗い・滑らか',r['X'],r['N'],'　面 %d'%(r['lab'].max()+1))
    b=base(vw,X0,N1,scene,step,use,R);show('土台だけ',b['X'],b['N'],'　面 %d'%(b['lab'].max()+1))
    for it in(1,2):
        F,cn=looks(vw,b['X'],b['N'],scene,step,use);el,K,z=anomalies(F,cn,b['X'],b['N'],step);h,st=lift(vw,b['X'],b['N'],scene,step,use,el,K);show('土台＋模様で見つけた要素 %d'%it,b['X']+h[:,None]*b['N'],b['N'],det(h)+'（候補 %d、うち高さあり %d）'%(K,(st==1).sum()))
        if it==1: b=base(vw,b['X'],b['N'],scene,step,use,R[1:],skip=el>=0);show('要素を除いて土台を決め直す',b['X'],b['N'],'　面 %d'%(b['lab'].max()+1))
    pickle.dump(dict(b=b,h=h,el=el,st=st,H=H,up=up,X0=X0,N1=N1,z=z,F=F,pw=pw,r=r),open('/home/claude/syn2/res8_%d_%s.pkl'%(i,sys.argv[1]),'wb'))

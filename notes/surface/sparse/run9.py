import re
s=open('/home/claude/syn/run7.py').read();exec(s[:s.index("for i in map(int")])
for i in map(int,sys.argv[3].split(',')):
    q=pickle.load(open('/home/claude/syn2/res8_%d_%s.pkl'%(i,sys.argv[1]),'rb'));X0,N0,H=S[i];tr=truth(i);up=q['up'];b=q['b'];print('==',NAME[i]);Y=b['X']+q['h'][:,None]*b['N'];show('点ごと（今の方式）',q['pw'][0],q['pw'][1]);show('土台＋要素',Y,b['N']);Z,M,a=local(vw,Y,b['N'],scene,step,use);show('土台＋要素＋起伏',Z,M,'　起伏のある所 %.0f%%'%(100*a.mean()));np.savez('/home/claude/syn2/fin9_%d.npz'%i,X=Z,N=M,a=a)

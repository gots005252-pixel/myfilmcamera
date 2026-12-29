import sys
s=open('/home/claude/syn/run7.py').read();sys.argv=['x','0','0','7,1'];exec(s[:s.index("for i in map(int")])
from pick import blend
for i in(7,1):
    q=pickle.load(open('/home/claude/syn2/res8_%d_0.pkl'%i,'rb'));f=np.load('/home/claude/syn2/fin9_%d.npz'%i);X0,N0,H=S[i];tr=truth(i);up=q['up'];P=q['pw'];print('==',NAME[i]);show('点ごと',P[0],P[1]);show('土台＋要素＋起伏',f['X'],f['N'])
    for z in(0.,-1.,-2.): X,N,a=blend(vw,P[0],P[1],f['X'],f['N'],scene,step,use,1.,z=z);show('場所ごとに選ぶ z=%.0f'%z,X,N,'　土台＋要素 %.0f%%'%(100*a[up].mean()))

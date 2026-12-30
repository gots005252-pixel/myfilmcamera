import sys;sys.argv+=['1','0'];s=open('loop4.py').read();exec(s[:s.index("if __name__")])
q=np.load('/tmp/l4_i0_0.npz');vw=views(q['V'],q['F'].astype(np.int64));vt=views(VT,TF);A=[]
for i in np.nonzero(hold)[0]:
    c=CD[i];c=c[(vw[2][i]|obj[i])[c[:,1],c[:,0]]];r=[]
    for v in(vw,vt): D_,NN,nd=hints(i,c,v[0],v[1],False);r.append(stv(I,R,t,k4,i,NBS[i],c,D_,NN,5,CL[i],60.,v[0],True,.004,CL,10,.5))
    A.append(np.c_[r[0],r[1],vw[0][i][c[:,1],c[:,0]]-vt[0][i][c[:,1],c[:,0]],obj[i][c[:,1],c[:,0]]])
a=np.concatenate(A);e=np.abs(a[:,2]);ob=a[:,3]>0
for nm,m in(('正しい(1.5mm)',e<.0015),('1.5〜4mm',(e>=.0015)&(e<.004)),('物の上で 4mm超',(e>=.004)&ob),('すき間の膜',(e>=.004)&~ob)): print('%s：%.0f%%、一致 %.0f%%（正解の形なら %.0f%%）、正解の方がはっきり良い(+0.1) %.0f%%'%(nm,100*m.mean(),100*(a[m,0]>.76).mean(),100*(a[m,1]>.76).mean(),100*(a[m,1]>a[m,0]+.1).mean()))

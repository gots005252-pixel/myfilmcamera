# 記録ごとに、8 mm ずらした面が 10 % だけ合う所へしきい値を合わせたときの一致率
import sys;sys.argv+=['1','0'];s=open('loop4.py').read();exec(s[:s.index("if __name__")])
def sc(vw,dz,ref):
    r=[]
    for i in np.nonzero(hold)[0]: q=CD[i];q=q[ref[i][q[:,1],q[:,0]]];D_,NN,nd=hints(i,q,vw[0],vw[1],False);r.append(stv(I,R,t,k4,i,NBS[i],q,D_+dz,NN,5,CL[i],60.,vw[0],True,.004,CL,10,.5))
    return np.concatenate(r)
vo=views(V0,F0);ref=vo[2];th=np.quantile(np.r_[sc(vo,.008,ref),sc(vo,-.008,ref)],.9);q=np.load('/tmp/l4c_%s.npz'%os.path.basename(O)) if 0 else None
print(os.path.basename(O),'しきい値 %.2f、今の形の一致 %.0f%%'%(th,100*(sc(vo,0.,ref)>th).mean()))

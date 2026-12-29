exec(open('/home/claude/vec/dbg.py').read())
from ov import show;D=pickle.load(open('/home/claude/vec/log_P.pkl','rb'));material(vw,D['P'],[1,2,3,4,5])
p,h=fit(vw,o,o.p0,range(0,60,2),it=10,volume=volume,step=.004,extra=o.prior,tex=False,log=1);rp('輪郭（塗り分けの境目）だけ',p);show(vw,o,p,(4,18,32,50),None,'/home/claude/vec/ov.png');pickle.dump((o,p,X,N,fl,cp),open('/home/claude/vec/log3.pkl','wb'))

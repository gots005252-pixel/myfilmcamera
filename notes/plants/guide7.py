exec(open('guide6.py').read().split("if __name__=='__main__':")[0])
from scipy.ndimage import gaussian_filter
best=[]
for s_ in(1,0):
    Dm=np.load('g5_%d.npy'%s_);Ft=np.load('/tmp/sh_%d_24.npz'%s_)['Ft']
    for ts in(.0016,):
        A3=np.zeros(n,np.float32);Fr=A3.copy();shell(Dm,R,t,np.array(K[:4]),lo,n,vx,ts,.003,A3,Fr);np.savez('/tmp/sh_%d_%d.npz'%(s_,round(ts*1e4)),A=A3,Fr=Fr,Ft=Ft)
    for ts,al,th in((16,.3,.4),(16,.6,.4),(16,1.,.4),(24,.6,.5),(24,1.,.5),(24,1.5,.5)):
        q=np.load('/tmp/sh_%d_%d.npz'%(s_,ts));P_=gaussian_filter(q['A']/(q['A']+al*q['Fr']+1.),.5);v,f,_,_=marching_cubes(np.minimum(Ft*.5,th-P_),0.);f=clean(v,f);V_=lo+(v+.5)*vx;M=samp(V_,f,200000);rep('振分%d 幅%.1f α%.1f θ%.2f'%(s_,ts/10,al,th),M[M[:,1]>fl+.006]);print('     すき間を覆う %.0f%%・物の抜け %.0f%%'%gaps(V_,f),flush=True);np.savez('/tmp/g7_%d_%d_%d_%d.npz'%(s_,ts,al*10,th*100),V=V_,F=f)

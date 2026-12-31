exec(open('tree.py').read().split('#----')[0]);from scipy.ndimage import maximum_filter
VX=.001;P0=np.array([BC[0]-BS/2,fl+.006,BC[2]-BS/2]);n=np.array([int(BS/VX)+1,int(min(BS,.26)/VX),int(BS/VX)+1])
s=open('tree.py').read();a=s.index("E,A=vote(");exec(s[a:s.index("\n",a)]);M=maximum_filter(E,3)
z=np.load('/tmp/pts_%s.npz'%TAG);kt=KT(z['X'][z['S']>.1])
q=s[s.index("@nb.njit(fastmath=True)\ndef S3"):s.index("@nb.njit(parallel=True,fastmath=True)\ndef refine")].replace("def S3","def S5").replace("return ps/(sw+1.5*fr+.05*un+1.5),mv,ps","return ps,sw,fr,un");exec(q)
for k,b in enumerate(SKT):
    if b['od']>1: continue
    P=b['P'];g=np.gradient(P,axis=0);g/=np.linalg.norm(g,axis=1)[:,None];i=np.clip(np.round((P-P0)/VX).astype(int),0,n-1);c=np.mean([S5(p,d,r,R,t,k4,B0,BUF,OFF,ZS,FULL) for p,d,r in zip(P,g,b['r'])],0)
    print(k,b['od'],'長さ %.0f 太さ %.1f'%(1e3*np.linalg.norm(np.diff(P,axis=0),axis=1).sum(),1e3*np.median(b['r'])),'E',np.percentile(M[tuple(i.T)],[25,50,75]).round(2),'候補が 3 mm 以内 %.0f%%'%(100*(kt.query(P)[0]<.003).mean()),'ps sw fr un',c.round(1),'y',(P[[0,-1],1]*1e3-fl*1e3).round())

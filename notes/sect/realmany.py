import sys,os,pickle,time;sys.path[:0]=['/home/claude/bar','/home/claude/w','/home/claude/refl'];os.chdir('/home/claude')
from real import *;from sect import *
def rough(q,d,L): # 円柱を当てる前の形から、軸と太さ（範囲の切り出しだけ既知の場所を使う）
    G=load_glb('jF/model.glb');t=G[0][G[1]];c=t.mean(1);ar=np.linalg.norm(np.cross(t[:,1]-t[:,0],t[:,2]-t[:,0]),axis=1);d=np.array(d)/np.linalg.norm(d);u=c-np.array(q);s=u@d;R=np.linalg.norm(u-s[:,None]*d,axis=1);k=(np.abs(s)<.44*L)&(R<.04);p,a=c[k],ar[k];m=np.average(p,axis=0,weights=a);w,v=np.linalg.eigh(np.cov((p-m).T,aweights=a));ax=v[:,2];x=p-m;x=x-(x@ax)[:,None]*ax;return m,ax*np.sign(ax@d),np.average(np.linalg.norm(x,axis=1),weights=a)
RAIL={'手すり前':((-.048,.671,.271),(.97,-.01,.25),.0165,.163),'手すり横':((-.185,.678,-.036),(-.24,-.01,.97),.0159,.260)}
def data(o,c0,d0,R0,L,shuffle=None):
    g=gains(o);O=[];V=[];I=[];ph=[]
    for i in range(len(o.P)):
        v=c0-o.t[i];x=np.cross(d0,v);x/=np.linalg.norm(x);S,A=np.meshgrid(np.linspace(-.4*L,.4*L,14),np.linspace(-.78,.78,11)*R0);X=c0+S.reshape(-1,1)*d0+A.reshape(-1,1)*x;u,w,z=o.proj(X,i);ok=(z>.05)&(u>4)&(w>4)&(u<W_-5)&(w<H_-5);uu=np.where(ok,u,0).round().astype(int);ww=np.where(ok,w,0).round().astype(int);dz=o.depth(i)[ww,uu];ok&=(dz<=0)|(dz>z-.035)
        if ok.sum()<20: continue
        im=(cv2.GaussianBlur(o.img(i).astype(np.float32),(0,0),.8)[ww,uu][:,::-1]/255.)**2.2/g[i];ray=o.ray(uu.astype(float),ww.astype(float))@o.R[i].T;ray/=np.linalg.norm(ray,axis=1,keepdims=True);O.append(np.repeat(o.t[i][None],ok.sum(),0));V.append(ray[ok]);I.append(im[ok]);ph.append(np.full(ok.sum(),i))
    O,V,I,ph=map(np.concatenate,(O,V,I,ph))
    if shuffle is not None:
        r=np.random.default_rng(shuffle);I=I.copy()
        for v in np.unique(ph): k=np.nonzero(ph==v)[0];I[k]=I[r.permutation(k)]
    return O,V,I,ph
if __name__=='__main__':
    o=Rec('水飲み場');out={};n=sys.argv[1];q,d,r,L=RAIL[n];q=np.array(q);dd=np.array(d)/np.linalg.norm(d)
    for lv in(0,1,2):
        for sd in range(1 if lv==0 else 4):
            g=np.random.default_rng(1000*lv+sd);c0=q+g.normal(0,.002*lv,3);d0=dd+g.normal(0,.02*lv,3);d0/=np.linalg.norm(d0);R0=r*np.exp(g.normal(0,.08*lv));B=Bar(*data(o,c0,d0,R0,L),c0,d0,R0);F,G=judge(B);b=min(F,key=lambda a:F[a][0]);print(n,'粗さ%d'%lv,'  '.join('%s %.2f'%(NAME[a],F[a][0]) for a in F),'→',NAME[b],flush=True);out[lv,sd]=(F,G)
    pickle.dump(out,open('bar/real_%s.pkl'%n,'wb'))

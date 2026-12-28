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
    o=Rec('水飲み場');out={}
    for n,(q,d,r,L) in RAIL.items():
        c0,d0,R0=rough(q,d,L);dd=np.array(d)/np.linalg.norm(d);off=c0-np.array(q);off-=(off@dd)*dd;print('==',n,'粗い形：軸のずれ %.1f mm、向き %.1f°、太さ %.1f mm（正解 %.1f）'%(np.linalg.norm(off)*1e3,np.degrees(np.arccos(d0@dd)),R0*1e3,r*1e3))
        for sh in(None,0):
            t=time.time();c,e,R=c0,d0,R0
            for it in range(3): # 一番合う形の軸・太さで画素を取り直す
                B=Bar(*data(o,c,e,R,L,sh),c,e,R);F,G=judge(B);b=min(F,key=lambda a:F[a][0]);p=F[b][1];cn=B.c0+p[0]*1e-3*B.e+p[1]*1e-3*B.g;en=frame(B.d+np.radians(p[2])*B.e+np.radians(p[3])*B.g)[0];Rn=R*np.exp(p[4]);cc=cn-np.array(q);cc-=(cc@dd)*dd
                print('  対照' if sh is not None else '  %d回目'%(it+1),'  '.join('%s %.2f'%(NAME[a],F[a][0]) for a in F),'→',NAME[b],'｜軸のずれ %.1f mm 向き %.1f° 太さ %.1f mm %.0f秒'%(np.linalg.norm(cc)*1e3,np.degrees(np.arccos(min(1,abs(en@dd)))),Rn*1e3,time.time()-t),flush=True);c,e,R=cn,en,Rn
                if sh is not None: break
            out[n,sh]=(F,G)
    pickle.dump(out,open('bar/real.pkl','wb'))

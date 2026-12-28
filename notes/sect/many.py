import sys,os,pickle,time;sys.path[:0]=['/home/claude/bar','/home/claude/refl'];from sect import *;from rd import load;import cv2
D='/home/claude/bar/in/';BR=np.load('/home/claude/bar/bar.npy');sel=[int(a) for a in sys.argv[1].split(',')];P=np.load(D+'pose.npz');f=float(P['f']);R,T=P['R'],P['t'];W,H=960,540;EX=1.4;rng=np.random.default_rng(5)
Tn=T+rng.normal(0,.0005,T.shape);im=[];
for i in range(len(R)):
    a=load(i,D);l=np.clip(cv2.GaussianBlur(a['I'].astype(np.float32),(0,0),.6)*EX,0,1)**(1/2.2)*255+rng.normal(0,1.5,a['I'].shape);_,b=cv2.imencode('.jpg',l.clip(0,255).astype(np.uint8)[...,::-1],[1,93]);im.append((cv2.GaussianBlur((cv2.imdecode(b,1)[...,::-1]/255.).astype(np.float32)**2.2,(0,0),.8),a['id']))
out={}
for k,lv,sd in [(k,lv,sd) for lv in (1,2) for sd in range(4) for k in sel]:
    m,c,d=int(BR[k][0]),BR[k][1:4],BR[k][4:7];r=np.random.default_rng(1000*lv+10*sd+k);c0=c+r.normal(0,.002*lv,3);d0=d+r.normal(0,.02*lv,3);d0/=np.linalg.norm(d0);R0=.0165*np.exp(r.normal(0,.08*lv));e=None;O=[];V=[];I=[];ph=[]
    for i in range(len(R)):
        v=c0-Tn[i];x=np.cross(d0,v);x/=np.linalg.norm(x);S,A=np.meshgrid(np.linspace(-.07,.07,12),np.linspace(-.78,.78,11)*R0);X=c0+S.reshape(-1,1)*d0+A.reshape(-1,1)*x;q=(X-Tn[i])@R[i];u=f*q[:,0]/q[:,2]+W/2-.5;w=f*q[:,1]/q[:,2]+H/2-.5;ok=(u>4)&(w>4)&(u<W-5)&(w<H-5);uu=u.round().astype(int).clip(0,W-1);ww=w.round().astype(int).clip(0,H-1);idm=im[i][1][ww,uu];ok&=(idm==k+1)|(idm==6)|(idm==0) # ほかの棒に隠れた画素だけ除く
        if ok.sum()<20: continue
        ray=np.c_[(uu-W/2+.5)/f,(ww-H/2+.5)/f,np.ones(len(uu))]@R[i].T;ray/=np.linalg.norm(ray,axis=1,keepdims=True);O.append(np.repeat(Tn[i][None],ok.sum(),0));V.append(ray[ok]);I.append(im[i][0][ww,uu][ok]);ph.append(np.full(ok.sum(),i))
    t=time.time();B=Bar(*map(np.concatenate,(O,V,I,ph)),c0,d0,R0,1.6);F,G=judge(B);b=min(F,key=lambda a:F[a][0]);g=lambda a:np.array(a);print('粗さ%d 正解 %s：'%(lv,NAME[m]),'  '.join('%s %.2f'%(NAME[a],F[a][0]) for a in F),'→ 判定 %s'%NAME[b],'○' if b==m else '×','%d画素 %.0f秒 太さ倍率 %.2f（正解 %.2f）'%(len(B.I),time.time()-t,np.exp(F[b][1][4]),.0165/R0),flush=True);out[k,lv,sd]=(m,F,G)
pickle.dump(out,open('bar/many_%s.pkl'%sys.argv[1],'wb'))

# 松葉の房を見分ける小さな網：写真の小片 → 房の根元らしさ・葉か・根元への向きと距離・軸（カメラから見た立体の向き）・長さ。net.py <出力.pt> <分> <場面>…
import numpy as np,torch,sys,time,cv2,torch.nn as nn,torch.nn.functional as Fn
torch.set_num_threads(2);ST=4
def cb(a,b,s=1,g=1): return nn.Sequential(nn.Conv2d(a,b,3,s,1,groups=g,bias=False),nn.BatchNorm2d(b),nn.ReLU(True))
class Net(nn.Module): # 出力は 1/4 の解像度、8 枚：根元 1・葉 1・ずれ 2・軸 3・長さ 1
    def __init__(s,c=(16,32,48,64,96)):
        super().__init__();s.a=nn.Sequential(cb(3,c[0],2),cb(c[0],c[0]));s.b=nn.Sequential(cb(c[0],c[1],2),cb(c[1],c[1]),cb(c[1],c[1]));s.c=nn.Sequential(cb(c[1],c[2],2),cb(c[2],c[2]),cb(c[2],c[2]));s.d=nn.Sequential(cb(c[2],c[3],2),cb(c[3],c[3]),cb(c[3],c[3]));s.e=nn.Sequential(cb(c[3],c[4],2),cb(c[4],c[4]))
        s.u3=cb(c[4]+c[3],c[3]);s.u2=cb(c[3]+c[2],c[2]);s.u1=nn.Sequential(cb(c[2]+c[1],c[2]),cb(c[2],c[2]));s.o=nn.Conv2d(c[2],8,1);nn.init.constant_(s.o.bias,0);s.o.bias.data[0]=-3.
    def forward(s,x):
        b=s.b(s.a(x));c=s.c(b);d=s.d(c);e=s.e(d);up=lambda a:Fn.interpolate(a,scale_factor=2,mode='nearest')
        return s.o(s.u1(torch.cat([up(s.u2(torch.cat([up(s.u3(torch.cat([up(e),d],1))),c],1))),b],1)))
def norm(im): # 明るさをそろえる：葉は暗いので対数に近い形
    a=im.astype(np.float32)/255;return (np.log(a+.03)+1.9).transpose(2,0,1)
VT=.045   # 見える割合がこれ以上の房を教える（1 回目は .10 で 50 分予定→約 40 分、2 回目は .045 で 28 分）
class Data:
    def __init__(s,ds):
        s.S=[]
        for D in ds:
            z=np.load(D+'/lab.npz',allow_pickle=True);z={k:z[k] for k in z.files}
            for i in range(len(z['X'])):
                R,t,k=z['R'][i],z['t'][i],z['K'][i];p=(z['T']-t)@R;u=np.c_[k[0]*p[:,0]/p[:,2]+k[2],k[1]*p[:,1]/p[:,2]+k[3]]/ST-.5+.5/ST;s.S.append((z['X'][i],z['Y'][i].astype(int),u,z['A']@R,z['L'],z['Vf'][i],np.argwhere(z['Y'][i]>=0)))
    def item(s,r,n=256):
        X,Y,u,A,L,vf,lf=s.S[r.integers(len(s.S))];m=n//ST;h,w=Y.shape
        if r.random()<.88: y,x=lf[r.integers(len(lf))]-r.integers(m//6,m-m//6,2)
        else: y,x=r.integers(0,h-m+1),r.integers(0,w-m+1)
        y,x=int(np.clip(y,0,h-m)),int(np.clip(x,0,w-m));im=X[y*ST:(y+m)*ST,x*ST:(x+m)*ST];id_=Y[y:y+m,x:x+m];c=u-[x,y];yy,xx=np.mgrid[:m,:m].astype(np.float32)
        ht=np.zeros((m,m),np.float32);wt=np.ones((m,m),np.float32);g=(c>-5).all(1)&(c<m+5).all(1)
        for q in np.nonzero(g&(vf>.01))[0]:
            e=np.exp(-((xx-c[q,0])**2+(yy-c[q,1])**2)/(2*1.1**2))
            if vf[q]>=VT: ht=np.maximum(ht,e)
            else: wt=np.minimum(wt,1-.9*e)
        wt=np.where(ht>.3,1,wt);l=id_>=0;j=np.maximum(id_,0);off=np.where(l,np.stack([c[j,0]-xx,c[j,1]-yy])/12,0);ax=np.where(l,A[j].transpose(2,0,1),0);t=np.concatenate([ht[None],l[None],off,ax,(l*L[j]*80)[None],wt[None]]).astype(np.float32)
        x_=norm(im)
        if r.random()<.5: x_=x_[:,:,::-1];t=t[:,:,::-1].copy();t[2]*=-1;t[4]*=-1
        k=r.integers(4) if r.random()<.5 else 0
        for _ in range(k): # 90 度回す：(x,y)→(y,-x)
            x_=np.rot90(x_,1,(1,2));t=np.rot90(t,1,(1,2)).copy();t[2],t[3]=t[3].copy(),-t[2];t[4],t[5]=t[5].copy(),-t[4]
        x_=x_*r.uniform(.8,1.25)+r.normal(0,.25)+r.normal(0,.10,(3,1,1))
        if r.random()<.4: x_=cv2.GaussianBlur(x_.transpose(1,2,0),(0,0),r.uniform(.4,1.3)).transpose(2,0,1)
        x_=x_+r.normal(0,r.uniform(0,.08),x_.shape);return x_.astype(np.float32).copy(),t
    def batch(s,r,b): a=[s.item(r) for _ in range(b)];return torch.from_numpy(np.stack([q[0] for q in a])),torch.from_numpy(np.stack([q[1] for q in a]))
def loss(o,t):
    h,l,w=t[:,0],t[:,1],t[:,8];p=torch.sigmoid(o[:,0]).clamp(1e-4,1-1e-4);pos=(h>.9).float();f=-(h*torch.log(p)*(1-p)**1.5*3+(1-h)**3*torch.log(1-p)*p**1.5)*w;n=l.sum()+1
    lh=f.sum()/(pos.sum()+1);ll=Fn.binary_cross_entropy_with_logits(o[:,1],l);m=lambda a,b:(Fn.smooth_l1_loss(a,b,reduction='none',beta=.2).sum(1)*l).sum()/n
    return lh*.25+ll+m(o[:,2:4],t[:,2:4])+.5*m(o[:,4:7],t[:,4:7])+.3*m(o[:,7:8],t[:,7:8]),(lh.item(),ll.item(),m(o[:,2:4],t[:,2:4]).item(),m(o[:,4:7],t[:,4:7]).item())
if __name__=='__main__':
    from concurrent.futures import ThreadPoolExecutor
    out,mn=sys.argv[1],float(sys.argv[2]);va=Data(['t100']);tr=Data(sys.argv[3:]);torch.manual_seed(0);net=Net().to(memory_format=torch.channels_last);import os
    if os.path.exists(out): net.load_state_dict(torch.load(out))
    print('変数の数',sum(p.numel() for p in net.parameters()),'写真',len(tr.S));op=torch.optim.AdamW(net.parameters(),2e-3,weight_decay=1e-3);r=np.random.default_rng(int(time.time()));vb=[va.batch(np.random.default_rng(i),12) for i in range(4)];t0=time.time();it=0;ac=[];ex=ThreadPoolExecutor(1);fu=ex.submit(tr.batch,r,12)
    while True:
        f=(time.time()-t0)/60/mn
        if f>=1: break
        for g in op.param_groups: g['lr']=3e-3*min(1,it/100+.05)*(.5*(1+np.cos(np.pi*f))+.01)
        x,t=fu.result();fu=ex.submit(tr.batch,r,12);net.train();l,c=loss(net(x.to(memory_format=torch.channels_last)),t);op.zero_grad();l.backward();nn.utils.clip_grad_norm_(net.parameters(),5.);op.step();ac.append(c);it+=1
        if it%150==0:
            net.eval()
            with torch.no_grad(): v=np.mean([loss(net(a),b)[1] for a,b in vb],0)
            print('%5.0f s %d 学習 %s 検証 %s'%(time.time()-t0,it,np.mean(ac[-150:],0).round(3),v.round(3)),flush=True);torch.save(net.state_dict(),out)
    torch.save(net.state_dict(),out)

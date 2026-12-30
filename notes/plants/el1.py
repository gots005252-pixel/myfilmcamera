# くり返し要素 1) 写真ごとの切り分け（種類は教えない）：素材の色で分け、色の境目とくびれで割る
exec(open('core.py').read())
from skimage.segmentation import watershed
from skimage.morphology import h_maxima
from skimage.measure import label
import pickle,scipy.sparse as S_
q=np.load('/tmp/l4_i0_0.npz');VS,FS=q['V'],q['F'].astype(np.int64);ZS=zr(VS,FS)
FI=np.full(len(TF),-1);fo=np.cumsum([0]+[len(T[c+'|T']) for c in cl]);NI=0;KI=[]   # 三角形→正解の 1 枚の番号
for c in('葉','花びら'):
    k=cl.index(c);F=T[c+'|T'];nv=len(TV[k]);g=S_.coo_matrix((np.ones(len(F)*2),(np.r_[F[:,0],F[:,1]],np.r_[F[:,1],F[:,2]])),(nv,nv));m_,l=S_.csgraph.connected_components(g,False);FI[fo[k]:fo[k+1]]=l[F[:,0]]+NI;NI+=m_;KI+=[c]*m_
KI=np.array(KI)
def tid(i): d=rast((VT-t[i])@R[i],TF.astype(np.int64),*K[:4],W,H)[1];return np.where(d>=0,FI[np.maximum(d,0)],-1)
def full_area(i): # 隠れが無い場合の画素数
    o=np.zeros(NI)
    for k in range(NI): f=TF[FI==k].astype(np.int64);u,inv=np.unique(f,return_inverse=True);o[k]=(rast((VT[u]-t[i])@R[i],inv.reshape(-1,3),*K[:4],W,H)[1]>=0).sum()
    return o
def den(i): return cv2.fastNlMeansDenoisingColored(G[i],None,7,7,5,15)
def lab_(i): return cv2.cvtColor(den(i).astype(np.float32)/255,cv2.COLOR_BGR2LAB)
def feat(d): return np.stack([d[...,0]*.1,60*d[...,1]/(d[...,0]+8),60*d[...,2]/(d[...,0]+8)],-1).astype(np.float32)
def centers(ds,KN):
    s=np.concatenate([feat(d)[ZS[i]>0][::20] for i,d in ds.items() if i in list(tr_[::6])]);cv2.setRNGSeed(0);return cv2.kmeans(s,KN,None,(3,60,.05),3,cv2.KMEANS_PP_CENTERS)[2]
def seg(i,d,ce,gt=.12,hh=.75,mn=25):
    on=cv2.dilate((ZS[i]>0).astype(np.uint8),np.ones((7,7)))>0;f=feat(d);m=np.stack([((f-c)**2).sum(-1) for c in ce],-1).argmin(-1);out=np.zeros((H,W),np.int32);n0=0
    s=cv2.GaussianBlur(d,(0,0),.8);gr=np.sqrt(sum(cv2.Sobel(s[...,b],cv2.CV_32F,a,1-a,ksize=3)**2 for b in range(3) for a in(0,1)))/8/(s[...,0]+6)   # 明るさに対する比
    for c in range(len(ce)):
        k=cv2.morphologyEx(((m==c)&on).astype(np.uint8),cv2.MORPH_OPEN,np.ones((2,2))).astype(bool)
        if k.sum()<200: continue
        dt=cv2.distanceTransform((k&(gr<gt)).astype(np.uint8),2,5);mk=label(h_maxima(cv2.GaussianBlur(dt,(0,0),.8),hh));w=watershed(-dt+20*gr,mk,mask=k);cnt=np.bincount(w.ravel());w[cnt[w]<mn]=0;w[w>0]+=n0;out=np.maximum(out,w);n0=out.max()
    return out
def iou(s,td,fa,vmin=.7): # 7 割以上見えている正解 1 枚ごとの、いちばん合う切り分け
    r=[]
    for k in range(NI):
        m=td==k;a=m.sum()
        if a<60 or a<vmin*fa[k]: continue
        j=s[m];c=np.bincount(j,minlength=1);c[0]=0
        if c.max()==0: r.append((k,0,0));continue
        j=c.argmax();r.append((k,c[j]/(a+(s==j).sum()-c[j]),j))
    return r
if __name__=='__main__':
    vi=[int(x) for x in tr_[::9]];ds={i:lab_(i) for i in sorted(set(vi)|set(tr_[::6].tolist()))};td={i:tid(i) for i in vi};fa={i:full_area(i) for i in vi}
    for KN in(4,5):
        ce=centers(ds,KN)
        for gt in(.05,.08,.12,.2):
            for hh in(.5,1.):
                a=[(KI[k],q) for i in vi for k,q,_ in iou(seg(i,ds[i],ce,gt,hh),td[i],fa[i])];o=' '.join('%s %d 枚中 IoU>0.6 %.0f%%'%(c,sum(x==c for x,_ in a),100*np.mean([q>.6 for x,q in a if x==c])) for c in('葉','花びら'));print(KN,gt,hh,o,flush=True)

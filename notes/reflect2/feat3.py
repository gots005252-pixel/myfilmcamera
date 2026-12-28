exec(open('/home/claude/refl/feat2.py').read().rsplit("\nif __name__=='__main__':",1)[0])
X,N,S0,_,_,_,px=pickle.load(open('refl/f_スピーカー上面.pkl','rb'))
def prep(S,ext=0):
    D={};Wt={};cnt=0
    for k,s in enumerate(S):
        I=s['I']
        if ext: r=s['res'];q=.5*np.sqrt(max(ext**2-r**2,0))/1e3/px;M0=s['M'].astype(np.float32);w=cv2.GaussianBlur(M0,(0,0),q)+1e-6;I=cv2.GaussianBlur(I*M0,(0,0),q)/w;nz=np.random.default_rng(k).normal(0,1,(int(I.shape[0]*px*1e3/ext)+2,int(I.shape[1]*px*1e3/ext)+2)).astype(np.float32);I=I+cv2.resize(nz,I.shape[::-1],interpolation=cv2.INTER_CUBIC)*s['nz']
        L,H=split(I,s['M'],px,fine=.0004 if ext else .00025);M=cv2.erode(s['M'],np.ones((9,9)))>0;d=norm(H/(L+.004),M,.004/px);D[k]=np.clip(np.where(M,d,0),-4,4).astype(np.float32);Wt[k]=(M/s['res']**2).astype(np.float32);cnt=cnt+M
    m=cnt>=6;m[:,:int(.012/px)]=False;return D,Wt,m
S=[s for s in S0 if s['res']<1.35*np.median([s['res'] for s in S0])]
for s in S: # 写真の雑音：1画素ごとの細かいざらつき（撮影の解像度より細かい差）
    d=s['I'][:,2:]-s['I'][:,:-2];s['nz']=float(1.48*np.median(np.abs(d[(s['M'][:,2:]>0)]))/1.41)*.6
D,Wt,m=prep(S);ix=list(range(len(S)));Da,Wa,sh=align(D,Wt,ix,px);w=m.shape[1];A=[];B=[]
for k in ix: # 左右の半分から、別々にその写真のずれを出す
    rest=[q for q in ix if q!=k];a,wa=avgmap(Da,Wa,rest);r=[]
    for h in(0,1): mk=np.zeros(m.shape,np.float32);mk[:,(int(.012/px),int(.062/px))[h]:(int(.056/px),w)[h]]=1;x,y,z=best_shift(D[k]*mk,Wt[k]*mk,a,wa,px);r.append((x*px*1e3,y*px*1e3,z))
    if r[0][2]>0 and r[1][2]>0: A.append(r[0][:2]);B.append(r[1][:2])
A,B=np.array(A),np.array(B);A-=np.median(A,0);B-=np.median(B,0);print('左右の半分から別々に求めたずれ：写真 %d 枚、相関 %.2f、差の中央 %.2f mm（ずれの大きさ 中央 %.2f mm）'%(len(A),np.corrcoef(A.ravel(),B.ravel())[0,1],np.median(np.linalg.norm(A-B,axis=1)),np.median(np.linalg.norm(A,axis=1))))
def count(D,Wt,m,bs,r):
    Da,Wa,sh=align(D,Wt,ix,px);am,ww=avgmap(Da,Wa,ix);a=norm(am,m,.004/px);pt,_=dets(blob([a],px,bs),m,px,250);o=np.zeros((2,len(pt),len(ix)),bool)
    for k in ix:
        rw=ww-Wa[k];T_=patches([norm((am*ww-Wa[k]*Da[k])/np.maximum(rw,1e-9),m&(rw>1e-6),.004/px)],pt,px,r)[:,0];vis=Wa[k][pt[:,1].astype(int),pt[:,0].astype(int)]>0
        for f in(0,1):
            src=Da[k] if not f else np.roll(Da[k],(int(.013/px),int(.017/px)),(0,1));b=np.full(len(pt),-1.);ps=np.zeros((len(pt),2));R=int(.0015/px)
            for dy in range(-R,R+1):
                for dx in range(-R,R+1): c=(patches([src],pt+np.array([dx,dy]),px,r)[:,0]*T_).sum(1);u=c>b;b[u]=c[u];ps[u]=(dx,dy)
            o[f,:,k]=vis&(b>.6)&(np.linalg.norm(ps,axis=1)*px<.0006)
    g=o.sum(2)>=3;return g[0].sum(),g[1].sum(),o[0][g[0]].sum(),sum(np.linalg.norm(q)>0 for q in sh.values())
ar=m.sum()*px*px*1e4
for e,bs,r in((0,.0005,.0025),(.7,.00055,.0028),(1.1,.0008,.0035)):
    d,w_,mm=(D,Wt,m) if not e else prep(S,e);c=count(d,w_,mm,bs,r);print('天板を 1画素 %.2f mm 相当で見た場合：3枚以上の点 %d（でたらめ %d）＝ 10cm2 あたり %.0f、観測 %d、合わせ直せた写真 %d/40'%(e or .45,c[0],c[1],10*c[0]/ar,c[2],c[3]));sys.stdout.flush()
# 図
from PIL import Image,ImageDraw,ImageFont
F=ImageFont.truetype('/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc',24)
def pan(n,sc,rot=False):
    h=pickle.load(open('refl/h_%s.pkl'%n,'rb'));px=h['px'];g=lambda q,m:(np.clip(.5+q/7,0,1)*255*m+128*(~m)).astype(np.uint8);raw=h['raw']**.45;M=h['rawM']>0;lo,hi=np.percentile(raw[M],[1,99]);a=[(np.clip((raw-lo)/(hi-lo),0,1)*255*M+128*(~M)).astype(np.uint8),g(h['one'],M),g(h['a'],h['m']),g(h['a'],h['m'])];a=[cv2.cvtColor(cv2.resize(q,None,fx=sc,fy=sc,interpolation=cv2.INTER_CUBIC),cv2.COLOR_GRAY2RGB) for q in a]
    for (x,y),k in zip(h['pt'],h['good']):
        if k: cv2.circle(a[3],(int((x+.5)*sc),int((y+.5)*sc)),int(6*sc/1.5),(255,140,0),2,cv2.LINE_AA)
    if len(h['old']): 
        from scipy.spatial import cKDTree as KT
        d,j=KT(h['X'].reshape(-1,3)).query(h['old']);[cv2.drawMarker(a[3],(int(q%h['X'].shape[1]*sc),int(q//h['X'].shape[1]*sc)),(0,120,255),cv2.MARKER_TILTED_CROSS,18,4) for q in j]
    ys=np.nonzero(h['m'].any(1))[0];c=slice(int(ys.min()*sc),int((ys.max()+1)*sc)) if n[0]=='手' else slice(None);return [q[c] for q in a]
t=pan('スピーカー上面',1.32);r=pan('手すり横',1.76);W2=t[0].shape[1]*4;top=np.hstack(t);r=[cv2.resize(q,(W2//2,int(q.shape[0]*(W2//2)/q.shape[1]))) for q in(r[0],r[3])];im=np.vstack([top,np.hstack(r)]);im=Image.fromarray(im);d=ImageDraw.Draw(im);w4=t[0].shape[1];yy=top.shape[0]
for x,y,s in((8,6,'天板：1枚の写真（明暗を強調）'),(w4+8,6,'1枚から映り込みを除く'),(2*w4+8,6,'40枚を合わせた傷と汚れの地図'),(3*w4+8,6,'特徴点（橙＝今回、青×＝今の方式）'),(8,yy+6,'手すり（横）：1枚の写真'),(W2//2+8,yy+6,'傷と汚れの地図と特徴点')): b=d.textbbox((x,y),s,font=F);d.rectangle((b[0]-5,b[1]-3,b[2]+5,b[3]+3),fill='white');d.text((x,y),s,font=F,fill='black')
im.save('傷と汚れの特徴点.jpg',quality=88);print(im.size)

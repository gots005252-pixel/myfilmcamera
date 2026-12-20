import sys; sys.path.insert(0,'/home/claude/an3')
from ana import *
side=sys.argv[1]
def pan(M,title,D):
    lo,hi=(-40,30)
    v=np.nan_to_num(np.clip((M-lo)/(hi-lo),0,1)); im=cv2.applyColorMap((v*255).astype(np.uint8),cv2.COLORMAP_JET); im[~np.isfinite(M)]=(40,40,40)
    im=cv2.resize(im,(420,int(420*M.shape[0]/M.shape[1])),interpolation=cv2.INTER_NEAREST)
    s=420/M.shape[1]
    for k,rg in regions(side).items():
        if rg[0]=='c':
            for r in (rg[3],rg[4]):
                if r>0: cv2.circle(im,(int((rg[1]-D['x0'])/D['res']*s),int((D['y1']-rg[2])/D['res']*s)),int(r/D['res']*s),(255,255,255),1)
        elif rg[0]=='r':
            cv2.rectangle(im,(int((rg[1]-D['x0'])/D['res']*s),int((D['y1']-rg[4])/D['res']*s)),(int((rg[2]-D['x0'])/D['res']*s),int((D['y1']-rg[3])/D['res']*s)),(255,255,255),1)
    pad=np.full((28,420,3),255,np.uint8); cv2.putText(pad,title,(4,19),cv2.FONT_HERSHEY_SIMPLEX,.5,(0,0,0),1)
    return np.vstack([pad,im])
ps=[]
D=pickle.load(open(f'sgbm_{side}.pkl','rb'))
for M,(a,b,B,r,dp) in zip(D['maps'],D['sel']): ps.append(pan(M,f'SGBM {a[-8:-4]}-{b[-8:-4]} B={B*100:.1f}cm',D))
for t in 'ABC':
    try: D=pickle.load(open(f'sweep_{side}{t}.pkl','rb'))
    except: continue
    ps.append(pan(D['maps'][0],f'Plane sweep {t} (ZNCC 7x7)',D))
h=max(p.shape[0] for p in ps); ps=[np.vstack([p,np.full((h-p.shape[0],420,3),255,np.uint8)]) for p in ps]
while len(ps)%3: ps.append(np.full((h,420,3),255,np.uint8))
rows=[np.hstack(ps[i:i+3]) for i in range(0,len(ps),3)]
bar=np.tile(np.linspace(0,255,1260).astype(np.uint8),(24,1)); bar=cv2.applyColorMap(bar,cv2.COLORMAP_JET)
cv2.putText(bar,'-40mm',(4,16),cv2.FONT_HERSHEY_SIMPLEX,.5,(255,255,255),1); cv2.putText(bar,'+30mm (front)',(1050,16),cv2.FONT_HERSHEY_SIMPLEX,.5,(255,255,255),1); cv2.putText(bar,'gray=missing',(560,16),cv2.FONT_HERSHEY_SIMPLEX,.5,(255,255,255),1)
cv2.imwrite(f'height_{side}.png',np.vstack(rows+[bar]))

import cv2,sys,glob,numpy as np
# sheet.py out n prefix... : 写真|模型 を縦に並べる（物のまわりだけ切り抜き）
out,n=sys.argv[1],int(sys.argv[2]);R=[]
for d in sys.argv[3:]:
    fs=sorted(glob.glob(d+'/backtest/0*.jpg'));fs=[fs[int(i)] for i in np.linspace(1,len(fs)-2,n)]
    row=[]
    for f in fs:
        im=cv2.imread(f);w=im.shape[1]//3;m=im[:,w:2*w].max(2)>8;ys,xs=np.where(m);x0,x1=np.percentile(xs,[.5,99.5]).astype(int);y0,y1=np.percentile(ys,[.5,99.5]).astype(int);s=int(max(x1-x0,y1-y0)*.56);cx,cy=(x0+x1)//2,(y0+y1)//2
        def cut(a):
            q=cv2.copyMakeBorder(a,s,s,s,s,cv2.BORDER_CONSTANT);return cv2.resize(q[cy:cy+2*s,cx:cx+2*s],(420,420),interpolation=cv2.INTER_AREA)
        row.append(np.vstack([cut(im[:,:w]),cut(im[:,w:2*w])]))
    R.append(np.hstack(row))
cv2.imwrite(out,np.vstack(R),[1,88])

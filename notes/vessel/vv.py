import sys,numpy as np,cv2;sys.path.insert(0,'/home/claude/myfilmcamera/tools/scan3d')
from backtest import load_glb,render
import inspect;D=sys.argv[1];ims=[]
L=[l.split() for l in open(sys.argv[2]+'/poses.txt') if not l.startswith('K')];K=[float(x) for x in open(sys.argv[2]+'/intr.txt').read().split()[:6]];W,H=1280,720
for i in (5,30,55):
    row=[cv2.imread(D+'/'+L[i][0])]
    for O in sys.argv[2:-1]:
        p=[l.split() for l in open(O+'/poses.txt')][i];g=load_glb(O+'/textured.glb');im=render(*g,np.array(p[1:10],float).reshape(3,3),np.array(p[10:13],float),[*K[:4],0,0],W,H)[0];im=np.asarray(im);row.append(np.clip(im*(255 if im.max()<=1.01 else 1),0,255).astype(np.uint8))
    ims.append(np.hstack([a[180:620,340:940] for a in row]))
cv2.imwrite(sys.argv[-1],np.vstack(ims))

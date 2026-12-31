# 枝の手がかり 1：机の面の絵を引く（写り込み・てかりはゆるやかな差として除く）
exec(open('load.py').read())
def lab(a): return cv2.cvtColor(cv2.GaussianBlur(a,(0,0),.8).astype(np.float32)/255,cv2.COLOR_BGR2LAB)
def smp(L,u):
    n=len(u);u=np.pad(u,((0,-n%1000),(0,0))).reshape(-1,1000,2).astype(np.float32);r=cv2.remap(L,u[...,0],u[...,1],cv2.INTER_LINEAR);return r.reshape(-1,*r.shape[2:])[:n]
_c='/tmp/ev_%s_%d.pkl'%(TAG,NU)
if os.path.exists(_c): TB,BX,FA=pickle.load(open(_c,'rb'))
else:
  exec(open('ev_floor.py').read());pickle.dump((TB,BX,FA),open(_c,'wb'))
log('机の面を引いた')

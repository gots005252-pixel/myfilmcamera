import sys;sys.path[:0]=['/home/claude/w','/home/claude/refl'];import os;os.chdir('/home/claude')
from core import *;import pickle,cv2
sr=lambda a:np.clip(a,0,1)**(1/2.2)
def panel(n,wd=900,k=3):
    d=pickle.load(open('refl/%s.pkl'%n,'rb'));sh=d['sh'];cnt=(d['W']>0).mean(1);v=np.argsort(-cnt)[:max(1,int((cnt>.35*cnt.max()).sum()))];br=np.array([np.median(d['I'][i][d['W'][i]>0]) for i in v]);v=v[np.argsort(br)][np.linspace(0,len(v)-1,k).astype(int)];gn=.8/np.quantile(sr(d['med'][d['good']]),.98) if True else 1
    im=lambda a,m=None:(np.where((np.ones(sh,bool) if m is None else m.reshape(sh))[...,None],sr(a.reshape(*sh,3).astype(np.float32))*gn,.5).clip(0,1)*255).astype(np.uint8)
    r=[im(d['I'][i],d['W'][i]>0) for i in v]
    if d['metal']: D=d['D']*np.median(d['med'])/np.median(d['D']);S=[im(d['Lk'][i],d['W'][i]>0) for i in v]
    else: D=d['D'];S=[im(d['F'][i][:,None].astype(np.float32)*d['Lk'][i],d['W'][i]>0) for i in v]
    f=lambda a:cv2.resize(a,(wd//k,int(wd//k*sh[0]/sh[1])),interpolation=cv2.INTER_AREA);return np.vstack([np.hstack([f(a) for a in r]),np.hstack([f(a) for a in S]),np.hstack([f(im(d['med'],d['good'])),f(im(D,d['good'])),np.zeros_like(f(r[0]))])])[...,::-1]
if __name__=='__main__':
    A=[panel(n,1500) for n in sys.argv[1:]];cv2.imwrite('refl/v.jpg',np.vstack(A))

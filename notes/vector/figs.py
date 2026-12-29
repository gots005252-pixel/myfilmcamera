import sys;sys.path.insert(0,'/home/claude/vec');from common import *;from rend import *;k=sys.argv[1];K=k;parts=pickle.load(open('/home/claude/vec/%sout.pkl'%k,'rb'))['parts'];ks=eval(sys.argv[2]);sp=setup(k);vw=sp.vw;from backtest import load_glb
import glob;print(glob.glob('/home/claude/bark/a_%s/*.glb'%K));app=load_glb('/home/claude/bark/a_%s/model.glb'%K);rows=[]
al=np.concatenate([p[1] for p in parts]);A=app[0].astype(float)
for q in ks:
    u,v,_=vw.proj(al,q);x0,x1,y0,y1=max(int(u.min())-25,0),min(int(u.max())+25,1280),max(int(v.min())-25,0),min(int(v.max())+25,720)
    cx,cy=(x0+x1)/2,(y0+y1)/2;w=max(x1-x0,(y1-y0)*4/3);h=w*3/4;h=min(h,720);w=min(h*4/3,1280);x0=int(np.clip(cx-w/2,0,1280-w));y0=int(np.clip(cy-h/2,0,720-h));s=np.s_[y0:y0+int(h),x0:x0+int(w)]
    ph=cv2.cvtColor(vw.lab[q].astype(np.uint8),cv2.COLOR_LAB2BGR);rows.append([ph[s],draw(vw,q,[('',A,app[1],None,(.55,.55,.57))],edge=False)[s],draw(vw,q,parts)[s]])
pickle.dump(rows,open('/home/claude/vec/rows_%s.pkl'%k,'wb'));sheet(rows,['写真','今のアプリ（三角形の網）','今回（式の部品）'],['']*len(rows),'/home/claude/vec/fig_%s.jpg'%k)

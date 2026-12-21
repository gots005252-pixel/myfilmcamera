import sys,json,numpy as np,cv2;sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__))
from pfit import circle,rrect,poly,sympoly,ellpair
R=json.load(open('all_fit.json'));m=cv2.imread('front.png');g=cv2.cvtColor(m,cv2.COLOR_BGR2GRAY)
o=cv2.cvtColor(cv2.createCLAHE(2,(8,8)).apply(g),cv2.COLOR_GRAY2BGR);MM=0.25
sh={'枠':lambda p:poly(sympoly(p[1:],p[0])),'網の縁の外周':circle,'網の縁の内周':circle,'センターキャップ':circle,'ボス':circle,'ホーン外形':lambda p:poly(sympoly(p[1:],p[0])),'ホーンの口':lambda p:poly(sympoly(p[1:],p[0])),'お椀':ellpair}
for r in R:
    f=[v for k,v in sh.items() if r['name'].startswith(k)][0];xy=f(np.array(r['p']))/MM
    col=(0,255,0) if r['cost']<0.55 else (0,128,255)
    if r['name'].startswith('お椀'):
        h=len(xy)//2;[cv2.polylines(o,[q.astype(np.int32)],True,col,2) for q in (xy[:h],xy[h:])]
    else:cv2.polylines(o,[xy.astype(np.int32)],True,col,2)
cv2.imwrite('overlay.jpg',cv2.resize(o,None,fx=0.6,fy=0.6))

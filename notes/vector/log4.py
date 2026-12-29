exec(open('/home/claude/vec/dbg.py').read())
from raster import *;from ov import show;D=pickle.load(open('/home/claude/vec/log_P.pkl','rb'));m=D['means'];print(m.round(1))
# 小さく中途半端な素材（境目の混ざり）は近い素材へ。0 背景 1 樹皮 2 苔 3 切り口
mg=np.array([0]+[2 if a[0]<118 and a[1]>144 else (3 if a[2]*4>115 else 1) for a in m],np.uint8);print(mg);S=snap_edges(vw,D['P'],9,mg);pickle.dump(S,open('/home/claude/vec/log_S.pkl','wb'));material_s(vw,S,[1,2,3])
pal=np.array([[60,60,60],[40,90,170],[60,190,60],[200,200,120]],np.uint8);k=18;im=cv2.cvtColor(vw.lab[k].astype(np.uint8),cv2.COLOR_LAB2BGR)
for a in range(1,4): cv2.drawContours(im,[c*2 for c in cv2.findContours((S[k]==a).astype(np.uint8),cv2.RETR_LIST,cv2.CHAIN_APPROX_NONE)[0]],-1,pal[a].tolist(),2)
cv2.imwrite('/home/claude/vec/seg.png',im[150:600,300:1100])
p,h=fit(vw,o,o.p0,range(0,60,2),it=10,volume=volume,step=.004,extra=o.prior,tex=False,log=1);rp('輪郭だけ',p)
p,h=fit(vw,o,p,range(0,60),it=8,volume=volume,step=.004,extra=o.prior,tex=True,log=1,rng=(12,10),hs=.006,sp_px=.0012);rp('輪郭＋模様',p);show(vw,o,p,(4,18,32,50),None,'/home/claude/vec/ov.png');pickle.dump((o,p,X,N,fl,cp),open('/home/claude/vec/log4.pkl','wb'))

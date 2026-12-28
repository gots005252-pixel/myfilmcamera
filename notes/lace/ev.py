import sys;sys.path.insert(0,'/home/claude/lace');from io_ import rd;import numpy as np,cv2,pickle,os;os.chdir('/home/claude/lace')
D=pickle.load(open('out.pkl','rb'));g=1/.72;BT=np.clip(rd('gt/B_16.exr')*g,0,2);TB=rd('gt/TB_16.exr')*g;FULL=rd('in/16.exr')*g;tT=np.clip((TB.sum(2)/np.maximum(BT.sum(2),1e-3)),0,1);tT=np.where(BT.sum(2)>.12,tT,np.nan);LT=np.clip(cv2.GaussianBlur(FULL-TB,(0,0),.7),0,2);sr=lambda a:np.clip(a,0,1)**(1/2.2);e=D['edge'];m=np.zeros(BT.shape[:2],bool);m[20:-20,20:e-15]=True;b=lambda a:cv2.GaussianBlur(a,(0,0),.7)
psnr=lambda a,c,k:-10*np.log10(np.mean((sr(a)-sr(c))[k]**2));hp=lambda a:(lambda l:cv2.GaussianBlur(l,(0,0),1.3)-cv2.GaussianBlur(l,(0,0),14))(sr(a).mean(2));cor=lambda a,c,k:np.corrcoef(a[k],c[k])[0,1]
I,B=D['I'],D['B'];y=np.arange(BT.shape[0])[:,None]*np.ones((1,BT.shape[1]));sky=m&(BT[...,2]>BT[...,0]*.98)&(BT.mean(2)>.35)&(y<330);frm=m&(BT.mean(2)<.03);out=m&~sky&~frm
for n,k in(('全体',m),('空',sky),('木・家・庭',out),('窓枠',frm)): print('外景の層 %-6s（%.0f%%）：PSNR 写真 %.1f → 分離 %.1f dB、模様の相関 %.2f → %.2f、明るさの偏り %+.3f → %+.3f'%(n,100*k.sum()/m.sum(),psnr(I,BT,k),psnr(B,BT,k),cor(hp(I),hp(BT),k),cor(hp(B),hp(BT),k),(sr(I)-sr(BT))[k].mean(),(sr(B)-sr(BT))[k].mean()))
k=m&np.isfinite(tT);t=np.where(k,b(np.nan_to_num(tT)),0)
for n,q in(('空の前',k&sky),('木・家・庭の前',k&out)): print('レースの透過率 %s：誤差 中央 %.3f、相関 %.2f'%(n,np.median(np.abs(D['tau']-t)[q]),cor(D['tau'],t,q)))
for n,q in(('全体',m),('空の前',sky),('木・家・庭の前',out),('窓枠の前',frm)): print('レースの絵 %s：PSNR 写真 %.1f → 分離 %.1f dB、模様の相関 %.2f → %.2f'%(n,psnr(I,LT,q),psnr(D['L'],LT,q),cor(hp(I),hp(LT),q),cor(hp(D['L']),hp(LT),q)))
iou=lambda a,b:(a&b).sum()/(a|b).sum();print('窓枠の層：形の一致 %.0f%%'%(100*iou(D['fm']&m,frm)));z=np.isfinite(D['Db']);v=lambda a:(sr(a)[...,::-1]*255).astype(np.uint8);d=lambda a:cv2.applyColorMap(np.clip(255*(1/a-1/150)/(1/1.1-1/150)*1.0,0,255).astype(np.uint8),cv2.COLORMAP_TURBO)
cv2.imwrite('o.jpg',cv2.resize(np.vstack([np.hstack([v(I),v(B),v(D['L'])]),np.hstack([d(D['Db']**1.),v(BT),v(LT)])]),None,fx=.6,fy=.6,interpolation=cv2.INTER_AREA),[1,90])
print('--- 窓枠の縁 25 画素を除いた採点')
fz=cv2.dilate((BT.mean(2)<.03).astype(np.uint8),np.ones((51,51)))>0;sill=cv2.dilate((np.abs(cv2.GaussianBlur(BT.mean(2),(0,0),2)-cv2.medianBlur(BT.mean(2).astype(np.float32),5))>.2).astype(np.uint8),np.ones((3,3)))>0;kk=m&~fz;M_=np.load('gt/lace.npy');
fl=np.nan_to_num(tT);fl=(cv2.GaussianBlur(np.where(np.isfinite(tT),tT,.65),(0,0),2)<.3)&kk
for n,q in(('全体',kk),('空',kk&sky),('家・木・柵・庭',kk&out)):
    f_=q&fl;nf=q&cv2.dilate(fl.astype(np.uint8),np.ones((25,25))).astype(bool)&~cv2.dilate(fl.astype(np.uint8),np.ones((7,7))).astype(bool);dv=lambda a:((sr(a)-sr(BT)).mean(2)[f_].mean()-(sr(a)-sr(BT)).mean(2)[nf].mean())
    print('%s：PSNR %.1f → %.1f dB、模様の相関 %.2f → %.2f、色の誤差(8bit) %.0f → %.0f、花柄の写り込み(8bit) %.0f → %.1f'%(n,psnr(I,BT,q),psnr(B,BT,q),cor(hp(I),hp(BT),q),cor(hp(B),hp(BT),q),255*np.abs(sr(I)-sr(BT))[q].mean(),255*np.abs(sr(B)-sr(BT))[q].mean(),255*dv(I),255*dv(B)))
rf=BT-np.clip(rd('gt/O_16.exr')*g,0,2)*np.array([.95,.97,.96]);print('ガラスの反射：外景の明るさに対して 中央 %.1f%% 9割 %.1f%%'%tuple(100*np.percentile((np.abs(rf).sum(2)/np.maximum(BT.sum(2),.05))[kk],[50,90])))
s_=np.array([cor(hp(np.roll(np.roll(B,a,0),b_,1)),hp(BT),kk&out) for a in(-2,-1,0,1,2) for b_ in(-2,-1,0,1,2)]).reshape(5,5);print('位置ずれの確認（最大の位置が中央ならずれ無し）',np.unravel_index(s_.argmax(),(5,5)),s_.max().round(2))
de=1/D['Db'];

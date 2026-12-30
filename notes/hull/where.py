# 誤差の大きい所はどこか： where.py scan out（底・横・上、世界座標）
import sys;sys.argv=['x',sys.argv[1],sys.argv[2],sys.argv[2],'1'];from sp import *
Y=f(mesh(O0+'/model.glb')[0]);h=KT(Y).query(TX[vis])[0]*1e3;P=TX[vis];N=TN[vis]
print('見える正解→模型');[print('  高さ %3d〜%3d mm  点 %6d 中央 %.2f 9割 %.2f 5mm超 %.0f%%'%(a,a+15,m.sum(),np.median(h[m]),np.percentile(h[m],90),100*(h[m]>5).mean())) for a in range(0,135,15) if (m:=(P[:,1]*1e3>=a)&(P[:,1]*1e3<a+15)).sum()>99]
d=tt.query(Y)[0]*1e3;print('模型→正解');[print('  高さ %3d〜%3d mm  中央 %.2f 9割 %.2f'%(a,a+15,np.median(d[m]),np.percentile(d[m],90))) for a in range(0,135,15) if (m:=(Y[:,1]*1e3>=a)&(Y[:,1]*1e3<a+15)).sum()>99]

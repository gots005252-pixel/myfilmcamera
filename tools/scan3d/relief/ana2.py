import pickle,json,numpy as np,cv2,sys
from scipy.spatial.transform import Rotation as Rt
from scipy import stats
D=pickle.load(open('/home/claude/ana/pairs_front.pkl','rb')); Ps=D['pairs']
fx=938.52*960/1280
S=json.load(open('/home/claude/data/Scan_20261220_091358/scan.json'))
F=S['frames']; T=np.array([f['timeNs'] for f in F])/1e9; RR=[np.array(f['R']).reshape(3,3) for f in F]
ph={p['file']:p for p in S['photos']}
def omega(k):
    tp=ph[k]['timeNs']/1e9; i=min(max(np.searchsorted(T,tp),1),len(T)-1)
    return Rt.from_matrix(RR[i-1].T@RR[i]).as_rotvec()/(T[i]-T[i-1])
Hs=np.stack([p['H'] for p in Ps]); cnt=np.isfinite(Hs).sum(0)
SH=np.array([p['dt']<5 for p in Ps]); C=np.nanmedian(Hs[SH],0); C[np.isfinite(Hs[SH]).sum(0)<4]=np.nan; cnt=np.where(np.isfinite(C),9,0)
dom=(cnt>=6).astype(np.uint8); dom=cv2.erode(dom,np.ones((21,21),np.uint8))>0   # 縁 10 mm を除く
def nsmooth(a,s):
    m=np.isfinite(a); z=np.where(m,a,0).astype(np.float32)
    num=cv2.GaussianBlur(z,(0,0),s); den=cv2.GaussianBlur(m.astype(np.float32),(0,0),s)
    return np.where(den>.05,num/np.maximum(den,1e-6),np.nan)
Cs=nsmooth(C,3)
flat=dom&(np.abs(Cs)<2.5)
# 平らな所の近く 3 mm にドームなどの段差が無い
gy,gx=np.gradient(np.nan_to_num(Cs)); flat&=np.hypot(gx,gy)<0.3
print('前面: 測れた升 %d, 平らな所 %d (%.0f%%)'%(dom.sum(),flat.sum(),100*flat.sum()/max(dom.sum(),1)))
print('総意(全組の中央値)の平らな所：中央値 %.2f mm, ばらつき(MAD) %.2f mm'%(np.nanmedian(C[flat]),1.4826*np.nanmedian(np.abs(C[flat]-np.nanmedian(C[flat])))))
yy,xx=np.indices(C.shape)
rows=[]; allE=[]
for p in Ps:
    e=p['H']-C; m=flat&np.isfinite(e)
    if m.sum()<500: continue
    A=np.c_[np.ones(m.sum()),xx[m]/100.,yy[m]/100.]   # mm / 100 mm
    co,_,_,_=np.linalg.lstsq(A,e[m],rcond=None)
    E=np.full(e.shape,np.nan); E[m]=e[m]
    low=nsmooth(E,15); hi=E-low
    rob=lambda v:1.4826*np.nanmedian(np.abs(v-np.nanmedian(v)))
    sh=rob(hi[m]); sl=np.sqrt(np.nanmean((low[m]-np.nanmean(low[m]))**2))
    wa,wb=omega(p['a']),omega(p['b'])
    sens=fx*p['B']/(p['Z']**2)*1e-3   # px / mm
    rows.append(dict(id=p['a'][-8:-4]+'-'+p['b'][-8:-4],B=p['B']*100,ang=p['ang'],dt=p['dt'],off=co[0],tilt=np.hypot(co[1],co[2]),sl=sl,sh=sh,
        out=np.mean(np.abs(e[m])>5),pxh=sh*sens,pxl=sl*sens,dw=np.degrees(np.linalg.norm(wa-wb)),blur=max(ph[p['a']]['blurPx'],ph[p['b']]['blurPx']),sens=sens))
    allE.append((e,m,p,low,hi))
print('\n組ごと（平らな所の誤差 = 組の地図 − 総意）')
print('組          基線cm 角度 間隔s  ずれmm 傾きmm/100mm 波mm  細mm  >5mm  細px  波px  Δω°/s')
for r in rows:
    print('%-11s %5.1f %4.0f %5.1f %6.2f %8.2f %8.2f %5.2f %4.0f%% %5.2f %5.2f %5.1f'%(r['id'],r['B'],r['ang'],r['dt'],r['off'],r['tilt'],r['sl'],r['sh'],100*r['out'],r['pxh'],r['pxl'],r['dw']))
g=lambda k:np.array([r[k] for r in rows])
def corr(a,b,name):
    rho,pv=stats.spearmanr(g(a),g(b)); print('  %-34s 順位相関 %.2f (p=%.2f)'%(name,rho,pv))
print('\n相関')
corr('sh','B','細かい誤差[mm] と 基線')
corr('pxh','B','細かい誤差[px] と 基線')
corr('sl','dt','大きな波[mm] と 撮影の時間差')
corr('pxl','dw','大きな波[px] と 角速度の差(RS)')
corr('pxl','dt','大きな波[px] と 撮影の時間差')
corr('sh','blur','細かい誤差 と ぶれ')
print('  中央値：細かい誤差 %.2f mm = %.2f px、大きな波 %.2f mm = %.2f px、ずれ|中央値| %.2f mm'%(np.median(g('sh')),np.median(g('pxh')),np.median(g('sl')),np.median(g('pxl')),np.median(np.abs(g('off')))))
# 画素ごとの要因（全組をまとめる）
ae=[];br=[];df=[];tx=[];rad=[];lw=[];cf=[]
for e,m,p,low,hi in [x for x in allE if x[2]['dt']<5]:
    Ia=p['Ia'].astype(float);Ib=p['Ib'].astype(float)
    gn=np.median(Ia[m])/max(np.median(Ib[m]),1)
    k=np.isfinite(hi[m]); ae.append(np.where(k,np.abs(hi[m]),np.nan));br.append(np.maximum(Ia,Ib*gn)[m]);df.append(np.abs(Ia-Ib*gn)[m]);tx.append(p['tex'].astype(float)[m])
    cf.append(p['cf'].astype(float)[m])
    u=p['ua'].astype(float)-480;v=p['va'].astype(float)-270; rad.append(np.hypot(u,v)[m]/480); lw.append(low[m])
ae,br,df,tx,rad,lw,cf=map(np.concatenate,(ae,br,df,tx,rad,lw,cf))
def bins(x,y,name,q=(0,20,40,60,80,95,100),fn=np.nanmedian):
    ed=np.percentile(x,q); s=[]
    for i in range(len(ed)-1):
        k=(x>=ed[i])&(x<=ed[i+1]); s.append('%.0f〜%.0f:%.2f'%(ed[i],ed[i+1],fn(y[k])))
    print('  %-26s '%name+'  '.join(s))
print('\n画素ごと（細かい誤差 |mm| の中央値、横軸の5分位）')
bins(tx,ae,'模様の強さ(輝度の標準偏差)')
bins(br,ae,'明るさ(反射)')
bins(df,ae,'2枚の明るさの差(見る向きで変わる反射)')
bins(cf,ae,'照合の一致度 ZNCC',fn=np.median)
print('\n大きな波（mm、符号つき平均）と 画像の中心からの距離（0=中心 1=左右の端）')
ed=[0,.2,.4,.6,.8,1.2]
print('  '+'  '.join('%.1f〜%.1f:%+.2f(%d)'%(ed[i],ed[i+1],np.nanmean(lw[(rad>=ed[i])&(rad<ed[i+1])]),((rad>=ed[i])&(rad<ed[i+1])).sum()) for i in range(len(ed)-1)))
pickle.dump(dict(C=C,flat=flat,dom=dom,rows=rows),open('/home/claude/ana/res.pkl','wb'))

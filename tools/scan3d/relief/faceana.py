import pickle,numpy as np,cv2,sys
fx=938.52*960/1280
rob=lambda v:1.4826*np.median(np.abs(v-np.median(v)))
for face in ['front','back','left','right','top']:
    D=pickle.load(open(f'/home/claude/ana/face_{face}.pkl','rb'))['pairs']
    if not D: print(face,'組なし'); continue
    sh0=D[0]['H'].shape; inner=np.zeros(sh0,bool); inner[10:-10,10:-10]=True
    print('\n== %s：組 %d（同じ周 %d）'%(face,len(D),sum(p['dt']<5 for p in D)))
    print('  組          基線cm 角度 測れた  中央値mm ばらつきmm  |h|>3mm  ばらつきpx')
    A={'s':[],'l':[]}; pix=[]
    for p in D:
        H=p['H']; m=inner&np.isfinite(H); frac=m.sum()/inner.sum()
        tag='s' if p['dt']<5 else 'l'
        if m.sum()<200:
            print('  %s-%s %5.1f %4.0f  %4.0f%%   （少なすぎ）'%(p['a'][-8:-4],p['b'][-8:-4],p['B']*100,p['ang'],100*frac)); A[tag].append((frac,np.nan,np.nan,np.nan,np.nan)); continue
        h=H[m]; sens=fx*p['B']/p['Z']**2*1e-3; s=rob(h)
        A[tag].append((frac,np.median(h),s,np.mean(np.abs(h)>3),s*sens))
        print('  %s-%s %5.1f %4.0f  %4.0f%%  %+7.2f  %8.2f   %5.0f%%   %6.2f  %s'%(p['a'][-8:-4],p['b'][-8:-4],p['B']*100,p['ang'],100*frac,np.median(h),s,100*np.mean(np.abs(h)>3),s*sens,'同じ周' if tag=='s' else '周またぎ'))
        Ia=p['Ia'].astype(float);Ib=p['Ib'].astype(float); gn=np.median(Ia[m])/max(np.median(Ib[m]),1)
        pix.append(np.c_[np.abs(h-np.median(h)),np.abs(Ia-Ib*gn)[m],p['tex'].astype(float)[m]])
    for t,nm in (('s','同じ周'),('l','周またぎ')):
        a=np.array(A[t],float)
        if len(a): print('  %s：測れた %.0f%%、ばらつき中央値 %.2f mm (%.2f px)、|h|>3mm %.0f%%'%(nm,100*np.nanmedian(a[:,0]),np.nanmedian(a[:,2]),np.nanmedian(a[:,4]),100*np.nanmedian(a[:,3])))
    if pix:
        X=np.concatenate(pix)
        for j,nm in ((1,'2枚の明るさの差'),(2,'模様の強さ')):
            ed=np.percentile(X[:,j],[0,50,80,95,100]); print('  誤差|mm| 中央値 × %s：'%nm+'  '.join('%.0f〜%.0f:%.2f'%(ed[i],ed[i+1],np.median(X[(X[:,j]>=ed[i])&(X[:,j]<=ed[i+1]),0])) for i in range(4)))

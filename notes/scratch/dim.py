from loo import *
print('実物 幅136 奥行114.5 高さ189。今のアプリ',np.round((pos[:,1]-pos[:,0])*1e3,1))
for w in(1,3):
    r,e,es,(c,p,P)=run(list(F),w);R1,t1,K1=r[:3];n=len(X);y={}
    for s in F:
        o,C,_=SCR[s];m=np.array([sum(q[1]==b for q in o) for b in range(len(C))]);Q=P[n:n+len(C)][m>=3];n+=len(C);k=[q for q in FS if q[2]==s][0];d=Q@ax[k[0]]*1e3;y[s]=(np.median(d) if len(d) else np.nan,np.std(d) if len(d) else 0,len(d),pos[k[0],k[1]]*1e3)
        print('重み',w,s,'傷の点 %d 面の位置 %.2f（ばらつき %.2f）　今の外形 %.2f mm'%(y[s][2],y[s][0],y[s][1],y[s][3]))
    a=score('天板',R1,t1,K1);print('  幅 %.2f 奥行 %.2f 高さ（床 %.2f から）%.2f mm　天板の相関 %.2f→%.2f　写真の動き 中央 %.2f 9割 %.2f mm'%(y['側面+'][0]-y['側面-'][0],y['前後+'][0]-y['前後-'][0],pos[1,0]*1e3,y['天板'][0]-pos[1,0]*1e3,split_corr(*SCR['天板'][2][:2]),a[3],*np.percentile(np.linalg.norm(t1-r0t,axis=1)*1e3,[50,90]) ) if 0 else '  幅 %.2f 奥行 %.2f 高さ %.2f mm　天板の相関 →%.2f'%(y['側面+'][0]-y['側面-'][0],y['前後+'][0]-y['前後-'][0],y['天板'][0]-pos[1,0]*1e3,a[3]))
    b=run([],1)[0];d=np.linalg.norm(t1-b[1],axis=1)*1e3;see=set(c);print('  傷を入れたことによる写真の動き：傷の見える写真 %d 枚 中央 %.2f 9割 %.2f mm'%(len(see),*np.percentile(d[list(see)],[50,90])),flush=True)

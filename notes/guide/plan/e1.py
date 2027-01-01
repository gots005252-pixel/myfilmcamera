import json,numpy as np,cv2
D='/home/claude/scan-data/'; R=dict(S='Scan_20261225_222515',R='Scan_20261226_101404',A='Scan_20261227_173243',M='Scan_20261223_225450',F='Scan_20261223_123932')
for n,d in R.items():
    j=json.load(open(D+d+'/scan.json')); K=j['colorIntrinsics']; c=np.array(j['box']['center']); h=j['box']['size']/2
    try: st={s['photo']:s for s in json.load(open(D+d+'/stills.json'))['stills']}
    except FileNotFoundError: st={}
    def reg(img,p,f=1.):  # 箱の写る範囲（f=.5 で中央の半分）
        R_=np.array(p['R']).reshape(3,3); t=np.array(p['t']); X=np.array([[a,b,e] for a in(-h,h) for b in(-h,h) for e in(-h,h)])+c; q=(X-t)@R_
        if (q[:,2]<.05).any(): return None
        s=img.shape[1]/K['width']; u=(K['fx']*q[:,0]/q[:,2]+K['cx'])*s; v=(K['fy']*q[:,1]/q[:,2]+K['cy'])*s
        mx,my=(u.min()+u.max())/2,(v.min()+v.max())/2; du,dv=(u.max()-u.min())/2*f,(v.max()-v.min())/2*f
        x0,x1=np.clip([mx-du,mx+du],0,img.shape[1]).astype(int); y0,y1=np.clip([my-dv,my+dv],0,img.shape[0]).astype(int)
        return img[y0:y1,x0:x1] if x1-x0>4 and y1-y0>4 else None
    rows=[]
    for p in j['photos']:
        k=int(p['file'][7:11]); r=[k]
        for base in ([p['file']]+(['stills/%04d.jpg'%k] if k in st else [])):
            im=cv2.imread(D+d+'/'+base,cv2.IMREAD_REDUCED_GRAYSCALE_8 if 'still' in base else cv2.IMREAD_REDUCED_GRAYSCALE_4)
            a=reg(im,p,.5); b=reg(im,p)
            r+=[np.median(a),(b>=250).mean()*100,(b<=16).mean()*100] if a is not None and b is not None else [np.nan]*3
        r+= [np.nan]*(7-len(r)); s=st.get(k); r+=[p['exposureS'],s['exposureS']*s['iso'] if s else np.nan,s['exposureS'] if s else np.nan,s['iso'] if s else np.nan]; rows.append(r)
    a=np.array(rows,float); q=lambda v:'中央 %6.1f  10-90%% %6.1f〜%6.1f'%(np.nanmedian(v),*np.nanpercentile(v,[10,90]))
    print('==',n,len(a)); print(' プレビュー 明るさ',q(a[:,1]),'| 白とび%',q(a[:,2]),'| 黒つぶれ%',q(a[:,3]),'| 露出ms',q(a[:,7]*1e3))
    if st:
        print(' 静止画     明るさ',q(a[:,4]),'| 白とび%',q(a[:,5]),'| 黒つぶれ%',q(a[:,6]))
        ev=np.log2(a[:,8]); print('  露出量 EV の幅 10-90%% %.2f 段  全 %.2f 段 SD %.2f'%(np.nanpercentile(ev,90)-np.nanpercentile(ev,10),np.nanmax(ev)-np.nanmin(ev),np.nanstd(ev)),'ISO',q(a[:,10]),'シャッターms',q(a[:,9]*1e3))
        dv=np.abs(np.diff(ev)); print('  続く 2 枚の差 中央 %.2f 90%% %.2f 段'%(np.nanmedian(dv),np.nanpercentile(dv,90)))
    np.save('e1_%s.npy'%n,a)

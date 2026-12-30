exec(open('lay.py').read());vt=views(VT,TF);hs=np.nonzero(hold)[0][::2]
QS={}
for i in hs:
    q=CD[i];q=q[obj[i][q[:,1],q[:,0]]];q=q[(q[:,0]>14)&(q[:,0]<W-15)&(q[:,1]>14)&(q[:,1]<H-15)];zz=np.stack([vt[0][i][q[:,1]+b,q[:,0]+a] for a in(-3,0,3) for b in(-3,0,3)],1);QS[i]=(q,np.ptp(zz,1)>.008)
print('誤って一致する割合を 10 % にそろえたときの、正しい奥行きの一致率（全体／手前と奥が混ざる所／混ざらない所）')
NB12={}
for i in hs: d=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None];an=np.degrees(np.arccos(np.clip(d@d[i],-1,1)));l=np.linalg.norm(t-C0,axis=1);c=np.abs(an-10)+20*np.abs(np.log(l/l[i]));NB12[i]=np.array([j for j in np.argsort(c) if 3<an[j]<50 and not hold[j]][:14])
for cu,h,nj,st,ck in((False,3,8,0,0.),(True,5,8,0,0.),(True,5,8,1,0.),(True,5,14,1,0.),(True,5,8,1,.5),(True,5,14,1,.5),(True,5,14,1,1.),(True,3,14,1,.5),(True,7,14,1,.5),(False,5,14,1,.5)):
    tr=[];fa=[];mx=[];sg=60. if cu else 25.
    for i in hs:
        q,m=QS[i];D_,NN,nd=hints(i,q,vt[0],vt[1],False);f=lambda dz:lsr(I,R,t,k4,i,NB12[i][:nj],q,D_+dz,NN,nd,0.,STEP,h,CL[i],sg,vt[0],cu,.2,.004,CL,st,np.array([ck]))[0];tr.append(f(0.));fa.append(np.c_[f(.008),f(-.008)]);mx.append(m)
    tr=np.concatenate(tr);fa=np.concatenate(fa);mx=np.concatenate(mx);th=np.quantile(fa,.9);print('層分け%s 窓%2d 相手%2d 集計%d 色%.1f：%.0f%% / %.0f%% / %.0f%%（しきい値 %.2f） 正しい奥行きが ±8 mm の両方に勝つ %.0f%%'%('あり' if cu else 'なし',2*h+1,nj,st,ck,100*(tr>th).mean(),100*(tr[mx]>th).mean(),100*(tr[~mx]>th).mean(),th,100*(tr>fa.max(1)).mean()),flush=True)

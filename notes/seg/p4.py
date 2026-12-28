# 実写：1枚の模様の細かさ・つぶれ方から距離と傾きが分かるか（床・机と物の上）
from com import *
for name in REC:
    o=Rec(name);floor=float(open(o.O+'/floor.txt').read().split()[0]);Q={'床':[],'物':[]}
    for i in np.linspace(0,len(o.P)-1,10).astype(int):
        im=o.img(i);g=cv2.cvtColor(im,cv2.COLOR_BGR2GRAY).astype(np.float32);z=o.depth(i);M=z>0;ry=o.ray(xx.astype(float),yy.astype(float))@o.R[i].T;zf=np.where(ry[...,1]<-.05,(floor-o.t[i][1])/ry[...,1],0);k=o.ob[:,0]==i;fl=k&(np.abs(o.ob[:,4]-floor)<.012);cnt=np.zeros((H,W),np.float32);cnt[(o.ob[fl,2]*s).astype(int).clip(0,H-1),(o.ob[fl,1]*s).astype(int).clip(0,W-1)]=1;cnt=cv2.boxFilter(cnt,-1,(49,49),normalize=False)
        gx=cv2.Sobel(g,5,1,0)/8;gy=cv2.Sobel(g,5,0,1)/8;b=lambda a:cv2.boxFilter(a,-1,(49,49));Jx,Jy,Jz=b(gx*gx),b(gy*gy),b(gx*gy);va=b(g*g)-b(g)**2
        for y in range(30,H-30,32):
            for x in range(30,W-30,32):
                mm=M[y-24:y+25,x-24:x+25]
                if mm.all():
                    P=np.stack([ry[a,b_]*z[a,b_] for a,b_ in((y-16,x),(y+16,x),(y,x-16),(y,x+16))]);n=np.cross(P[1]-P[0],P[3]-P[2]);k_='物';zz=z[y,x]
                elif not mm.any() and zf[y,x]>.05 and zf[y,x]<3 and cnt[y,x]>=2: n=np.array([0,1.,0]);k_='床';zz=zf[y,x]
                else: continue
                if va[y,x]<16: continue
                n=n/np.linalg.norm(n);v=-ry[y,x]/np.linalg.norm(ry[y,x]);n=n if n@v>0 else -n;c=n@v
                if c<.2: continue
                nc=n@o.R[i];T=np.arctan2(nc[1],nc[0]);E=np.linalg.eigvalsh([[Jx[y,x],Jz[y,x]],[Jz[y,x],Jy[y,x]]]);an=.5*np.arctan2(2*Jz[y,x],Jx[y,x]-Jy[y,x]);Q[k_].append((np.log(zz),.5*np.log((Jx[y,x]+Jy[y,x])/va[y,x]),np.degrees(np.arccos(c)),np.degrees(np.arccos(np.sqrt(np.clip(E[0]/E[1],0,1)))),abs((np.degrees(T-an)+90)%180-90)))
    for k,q in Q.items():
        q=np.array(q)
        if len(q)<60: print(name,k,'区画が少ない',len(q));continue
        a=q[:,2]>35;p=np.polyfit(q[:,1],q[:,0],1);r=np.std(q[:,0]-np.polyval(p,q[:,1]));print('%s %s 区画%d：距離と細かさの相関 %.2f（距離のばらつき %.0f%%→当てた残り %.0f%%）、傾きの相関 %.2f 誤差 %.0f度（平均で答えた場合 %.0f度）、傾く向きの誤差 %.0f度（でたらめ=45）'%(name,k,len(q),np.corrcoef(q[:,0],q[:,1])[0,1],100*q[:,0].std(),100*r,np.corrcoef(q[:,2],q[:,3])[0,1],np.median(np.abs(q[:,2]-q[:,3])),np.median(np.abs(q[:,2]-np.median(q[:,2]))),np.median(q[a,4]) if a.sum()>20 else np.nan))
    sys.stdout.flush()

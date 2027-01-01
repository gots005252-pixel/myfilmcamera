exec(open('loop.py').read().split("if __name__=='__main__':\n    g=load")[0])
print('---')
vt=views(V,TF);print('正解の形そのもの：確かめ用の写真で一致 %.0f%%'%agree(*vt),flush=True)
# 融合の上限：正解の奥行きを入れる
def fus(Dm,al=.3,th=.4,ts=.0016,thin=True):
    ts=max(ts,1.33*vx);tau=max(.003,2.5*vx)   # 大きい物は升が粗い：厚みを升に合わせる（1.2 mm の升では変わらない）
    Ft=np.ones(n,np.float32);Wt=np.zeros(n,np.float32);fuse(Dm,R,t,k4,lo,n,vx,tau,Ft,Wt);Ft[Wt<3]=1;A3=np.zeros(n,np.float32);Fr=A3.copy();shell(Dm,R,t,k4,lo,n,vx,ts,tau,A3,Fr);P_=gaussian_filter(A3/(A3+al*Fr+1.),.5);v,f,_,_=marching_cubes(np.minimum(Ft*.5,th-P_) if thin else Ft,0.);return lo+(v+.5)*vx,clean(v,f)
Dt=vt[0].copy();Dt[hold]=0
for a in (dict(),dict(al=1.),dict(thin=False)): v_,f_=fus(Dt,**a);M=samp(v_,f_,200000);rep('正解の奥行き→面 %s'%a,M[M[:,1]>fl+.006]);print('     すき間 %.0f 抜け %.0f'%gaps(v_,f_),flush=True)
q=np.load('/tmp/loop_3.npz');ZR,NR,SF=views(q['V'],q['F']);tot=[]
for i in np.nonzero(hold)[0][::2]:
    c=CD[i];m=SF[i]|obj[i];m=cv2.dilate(m.astype(np.uint8),np.ones((9,9)))>0;c=c[m[c[:,1],c[:,0]]]
    r=[]
    for vw in(vt,(ZR,NR,SF)):
        D,NN,nd=hints(i,c,vw[0],vw[1],False);s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,NB[i],c,D,NN,nd,0.,STEP,3,CL[i],25.);r.append((s,tx))
    e=np.abs(ZR[i][c[:,1],c[:,0]]-vt[0][i][c[:,1],c[:,0]]);tot.append(np.c_[r[0][0],r[1][0],r[0][1],e,obj[i][c[:,1],c[:,0]]])
a=np.concatenate(tot);np.save('/tmp/diag.npy',a);k=a[:,2]>1
for tn in(1,2,4,8):
    k=a[:,2]>tn
    for nm,o in(('物',a[:,4]>0),('すき間・まわり',a[:,4]==0)):
        w=k&o;g=w&(a[:,3]<.0015);b=w&(a[:,3]>.004);print('模様>%d %s 点%d 面が正しい %.0f%% 誤り %.0f%% ｜一致>.75：正解の奥行きで %.0f%%、面が正しい所 %.0f%%、誤りの所 %.0f%%（同じ所を正解で %.0f%%） ｜誤りのうち正解の方が一致する %.0f%%'%(tn,nm,w.sum(),100*g.sum()/w.sum(),100*b.sum()/w.sum(),100*(a[w,0]>.75).mean(),100*(a[g,1]>.75).mean(),100*(a[b,1]>.75).mean(),100*(a[b,0]>.75).mean(),100*(a[b,0]>a[b,1]+.05).mean()))

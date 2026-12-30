exec(open('stk.py').read());w=open('win.py').read();exec(w[w.index("vt=views"):w.index("print('誤って")])
NB12={};bright={}
for i in hs:
    d=(t-C0)/np.linalg.norm(t-C0,axis=1)[:,None];an=np.degrees(np.arccos(np.clip(d@d[i],-1,1)));l=np.linalg.norm(t-C0,axis=1);c=np.abs(an-10)+20*np.abs(np.log(l/l[i]));NB12[i]=np.array([j for j in np.argsort(c) if 3<an[j]<50 and not hold[j]][:14])
def show(nm,f):
    tr=[];fa=[];mx=[];dk=[]
    for i in hs: q,m=QS[i];D_,NN,nd=hints(i,q,vt[0],vt[1],False);tr.append(f(i,q,D_,NN));fa.append(np.c_[f(i,q,D_+.008,NN),f(i,q,D_-.008,NN)]);mx.append(m);dk.append(cv2.GaussianBlur(cv2.cvtColor(G[i],cv2.COLOR_BGR2GRAY),(0,0),2)[q[:,1],q[:,0]]<50)
    tr,fa,mx,dk=map(np.concatenate,(tr,fa,mx,dk));th=np.quantile(fa,.9);thd=np.quantile(fa[dk],.9);w=tr>fa.max(1);print('%s：誤り 10%% で全体 %.0f%%・暗い所 %.0f%%・層の混ざる所 %.0f%%（しきい値 %.2f）｜±8 mm に勝つ 全体 %.0f%% 暗い %.0f%%'%(nm,100*(tr>th).mean(),100*(tr[dk]>thd).mean(),100*(tr[mx]>th).mean(),th,100*w.mean(),100*w[dk].mean()),flush=True)
show('1 枚ずつ（今）窓 7',lambda i,q,D,NN:lsr(I,R,t,k4,i,NB12[i][:8],q,D,NN,np.ones(len(q),np.int64),0.,STEP,3,CL[i],25.,vt[0],False,.2,.004,CL,0,CK)[0])
show('1 枚ずつ 層分け 窓 11',lambda i,q,D,NN:lsr(I,R,t,k4,i,NB12[i][:8],q,D,NN,np.ones(len(q),np.int64),0.,STEP,5,CL[i],60.,vt[0],True,.2,.004,CL,0,CK)[0])
for h,nj,nt,ck in((5,8,6,0.),(5,14,10,0.),(5,14,6,0.),(5,14,10,.5),(3,14,10,.5),(7,14,10,.5)): show('重ねる 窓%2d 相手 %d→%d 色 %.1f'%(2*h+1,nj,nt,ck),lambda i,q,D,NN:stv(I,R,t,k4,i,NB12[i][:nj],q,D,NN,h,CL[i],60.,vt[0],True,.004,CL,nt,ck))

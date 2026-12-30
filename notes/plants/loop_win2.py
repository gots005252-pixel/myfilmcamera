w=open('win.py').read();exec(w[:w.index("print('誤って")])
R0,t0_=R.copy(),t.copy();Rt=np.stack([Q_.T@tp['R'][k] for k in ix]);tt_=(tp['t'][ix]-mb)@Q_/sc_+ma
f0=float(open(D+'/scan.json').read().split('"fx": ')[1].split(',')[0]);I0=I
def run(nm,k4_):
    tr=[];fa=[];mx=[]
    for i in hs:
        q,m=QS[i];D_,NN,nd=hints(i,q,vt[0],vt[1],False);f=lambda dz:lsr(I,R,t,k4_,i,NB8[i],q,D_+dz,NN,nd,0.,STEP,5,CL[i],60.,vt[0],True,.2,.004,CL,0,CK)[0];tr.append(f(0.));fa.append(np.c_[f(.008),f(-.008)]);mx.append(m)
    tr=np.concatenate(tr);fa=np.concatenate(fa);mx=np.concatenate(mx);th=np.quantile(fa,.9);print('%s：誤り 10%% で %.0f%%（混ざる所 %.0f）、0.75 超 %.0f%%、±8 mm に勝つ %.0f%%'%(nm,100*(tr>th).mean(),100*(tr[mx]>th).mean(),100*(tr>.75).mean(),100*(tr>fa.max(1)).mean()),flush=True)
run('アプリの撮影位置',k4)
# 画素のずれ：正解の点を両方の位置で写す
S_1=P[::200];e=[]
for i in tr_:
    a=(S_1-t0_[i])@R0[i];b=(S_1-tt_[i])@Rt[i];e.append(np.median(np.hypot(K[0]*a[:,0]/a[:,2]+K[2]-f0*b[:,0]/b[:,2]-639.5,K[1]*a[:,1]/a[:,2]+K[3]-f0*b[:,1]/b[:,2]-359.5)))
print('撮影位置の誤差による画素のずれ 中央 %.2f 9割 %.2f 最大 %.1f 画素'%tuple(np.percentile(e,[50,90,100])))
G0=np.stack([cv2.imread(D+'/'+p[0]) for p in L]);I=np.stack([cv2.GaussianBlur(cv2.cvtColor(a,cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),.6) for a in G0]);CL=np.stack([cv2.cvtColor(cv2.GaussianBlur(a,(0,0),.7).astype(np.float32)/255,cv2.COLOR_BGR2LAB) for a in G0]);R=Rt;t=tt_;K=[f0,f0,639.5,359.5,0,0];k4=np.array(K[:4]);vt=views(VT,TF);obj=np.stack([np.isfinite(rast((VT-t[i])@R[i],TF.astype(np.int64),*K[:4],W,H)[0]) for i in range(N)]);run('正解の撮影位置',k4)
I=np.stack([cv2.bilateralFilter(a,9,14,2.) for a in I]);run('正解の撮影位置＋雑音とり',k4)

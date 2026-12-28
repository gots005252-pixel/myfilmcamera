exec(open('w/sp1.py').read().split("use=[i for _,i in cand]")[0].replace("print(","(lambda *a,**k:0)("))
from skimage.restoration import unwrap_phase
hp=lambda a:(lambda l:cv2.GaussianBlur(l,(0,0),.00015/px)-cv2.GaussianBlur(l,(0,0),.0013/px))(np.log(a.mean(2)+.003))
D1=pickle.load(open('w/sp1.pkl','rb'));sh,c,avg=D1['sh'],D1['c'],D1['avg'];use=[i for i in D1['use'] if c[i]>.45];hold=[use[k] for k in(3,9)];use=[i for i in use if i not in hold];LP=lambda a,mm:cv2.GaussianBlur(a.astype(np.float32),(0,0),mm*1e-3/px);cor=lambda a,b:np.corrcoef(a,b)[0,1]
print('計算に使う写真',len(use),'検査用に取り置く写真',len(hold))
fl=(rad>.047)&(rad<.0515)
A={i:samp(Pf,i,sh[i]) for i in use+hold};B={i:samp(Pb,i,sh[i]) for i in use+hold};ref=np.median(np.stack([A[i][fl] for i in use]),0);gain={i:np.median(A[i][fl].mean(1)/ref.mean(1)) for i in A}
for i in A: A[i]=A[i]/gain[i];B[i]=B[i]/gain[i]
def hit(P0,Ht,i): # 写真 i の視線で P0 の点を通り、高さ場 Ht の面に当たる所の画素
    c_=(o.t[i]-C)@np.stack([ex,ey,n],1);p=np.stack([X,Y,P0],-1);d=p-c_;h=Ht.copy()
    for _ in range(6): s_=(h-c_[2])/d[...,2];x=c_[0]+s_*d[...,0];y=c_[1]+s_*d[...,1];u=((x+half)/px-.5).astype(np.float32);v=((half-y)/px-.5).astype(np.float32);h=cv2.remap(Ht.astype(np.float32),u,v,1,borderMode=cv2.BORDER_REPLICATE)
    return u,v
f2b={i:hit(Hf,Hb,i) for i in A};b2f={i:hit(Hb,Hf,i) for i in A};rm=lambda a,m:cv2.remap(a.astype(np.float32),*m,1,borderMode=cv2.BORDER_REPLICATE)
U=np.median(np.stack([B[i] for i in use]),0).astype(np.float32);dsk=rad<.0445
# 網の周期：2方向の波の位相（明暗の反転に強い2倍角）
F_=np.abs(np.fft.fftshift(np.fft.fft2(avg*dsk)));k_=np.fft.fftshift(np.fft.fftfreq(S,px*1e3));KX,KY=np.meshgrid(k_,k_);R_=np.hypot(KX,KY);F_[(R_<.25)|(R_>.75)|(KX<0)]=0;pk=[]
for _ in range(2): j=np.unravel_index(F_.argmax(),F_.shape);pk.append((KX[j],KY[j]));F_[np.hypot(KX-KX[j],KY-KY[j])<.12]=0
print('網の波（周期 mm・向き）',[(round(1/np.hypot(*p),2),round(np.degrees(np.arctan2(p[1],p[0])))) for p in pk]);gx,gy=np.meshgrid(np.arange(S)*px*1e3,np.arange(S)*px*1e3);phi=[]
# 位相：外周（奥が暗く、網の線が必ず明るい）だけで決め、4次の滑らかな式で中央へ延ばす
ring=(rad>.022)&(rad<.0425);nx_,ny_=X/half,Y/half;mon=[(p_,q_) for p_ in range(5) for q_ in range(5-p_)];st=6;sl=(slice(None,None,st),)*2;V=np.stack([nx_[sl]**p_*ny_[sl]**q_ for p_,q_ in mon],-1)
src=np.mean([hp(A[i])/hp(A[i])[ring].std() for i in use],0)
for a,b in pk:
    ca=np.exp(-2j*np.pi*(a*gx+b*gy));z=src*ring*ca;z=LP(z.real,1.6)+1j*LP(z.imag,1.6);z=z[sl];w=np.abs(z)*ring[sl];th=np.zeros(len(mon))
    # 粗い範囲から：外周を角度で少しずつ広げながら最小二乗
    P_=np.angle(z);sel=[k for k,(p_,q_) in enumerate(mon) if p_+q_<=1];un=unwrap_phase(np.ma.array(P_,mask=~ring[sl]));m_=ring[sl];ww=(w[m_])**.5;fitd=lambda K:np.linalg.lstsq(V[m_][:,K]*ww[:,None],np.asarray(un[m_])*ww,rcond=None)[0];th[:]=0;K=[k for k,(p_,q_) in enumerate(mon) if p_+q_<=4];th[K]=fitd(K)
    for _ in range(15): rs=np.angle(z*np.exp(-1j*(V@th)));g_=np.linalg.lstsq(np.r_[V[m_]*ww[:,None],np.eye(len(mon))*1e-2],np.r_[rs[m_]*ww,np.zeros(len(mon))],rcond=None)[0];th=th+g_
    rs=np.angle(z*np.exp(-1j*(V@th)));print('格子の式：外周での位相の残り 中央 %.2f rad（周期の %.0f%%）'%(np.median(np.abs(rs[m_])),100*np.median(np.abs(rs[m_]))/6.283))
    phi.append(2*np.pi*(a*gx+b*gy)+sum(t_*nx_**p_*ny_**q_ for t_,(p_,q_) in zip(th,mon)))
dist=np.minimum(*[np.abs(np.angle(np.exp(1j*p)))/(2*np.pi)*2.5 for p in phi])   # いちばん近い網の線の中心までの距離 mm
# 写真ごとの補正：格子との位相のずれ → 面の上のずれ(mm)。外周＝撮影位置の誤差（1次式）、中央＝網の高さの誤差
K2=2*np.pi*np.array([[pk[0][0],pk[0][1]],[pk[1][0],pk[1][1]]]);bright=np.quantile(U.mean(2)[rad<.012],.5)
def phase(a,w,sg,mm):
    out=[];l=hp(a)*sg*w
    for p in phi[-2:]: z=l*np.exp(-1j*p);out.append(LP(z.real,mm)+1j*LP(z.imag,mm))
    return out
ad={};
for i in A:
    pz=phase(A[i],ring,1.,2.5);pts=ring&(np.arange(S)[:,None]%24==0)&(np.arange(S)[None]%24==0);d_=np.linalg.solve(K2,np.stack([np.angle(z[pts]) for z in pz])).T;w=np.sqrt(np.minimum(np.abs(pz[0][pts]),np.abs(pz[1][pts])));G_=np.c_[np.ones(pts.sum()),nx_[pts],ny_[pts]]
    for _ in range(3): co=np.linalg.lstsq(G_*w[:,None],d_*w[:,None],rcond=None)[0];w=w/(1+(np.linalg.norm(d_-G_@co,axis=1)/.25)**2)
    ad[i]=co;df=lambda c_:(c_[0,0]+c_[1,0]*nx_+c_[2,0]*ny_,c_[0,1]+c_[1,1]*nx_+c_[2,1]*ny_)
    fx_,fy_=df(co);m_=((np.arange(S)[None]-fx_/(px*1e3)).astype(np.float32)*np.ones((S,1),np.float32),(np.arange(S)[:,None]-fy_/(px*1e3)).astype(np.float32)*np.ones((1,S),np.float32));A[i]=cv2.remap(A[i],*m_,cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE).clip(1e-5,None);B[i]=cv2.remap(B[i],*m_,cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE).clip(1e-5,None)
U=np.median(np.stack([B[i] for i in use]),0).astype(np.float32);dsk=rad<.0435;Uc=(U.mean(2)>.45*bright)&(rad<.0145);Mi={};fld={};chk=[]
def netd(dx,dy,t): # 格子を (dx,dy) mm ずらした網
    q=[np.abs(np.angle(np.exp(1j*(p+k[0]*dx+k[1]*dy))))/(2*np.pi)*2.5 for p,k in zip(phi[-2:],K2)];return LP(1/(1+np.exp((np.minimum(*q)-t)/.04)),.10).astype(np.float32)
for i in A:   # キャップの前：網は暗い線。そこの位相から、その写真だけの格子のずれ
    cap=cv2.erode((rm(Uc.astype(np.float32),f2b[i])>.5).astype(np.uint8),np.ones((13,13)))>0;l=hp(A[i]);half_=(np.arange(S)[:,None]//40+np.arange(S)[None]//40)%2==0;f_=lambda m:np.linalg.solve(K2,np.angle([(l*-1*m*np.exp(-1j*p)).sum() for p in phi[-2:]]))
    e_=f_(cap);ea=f_(cap&half_);h_=-netd(*ea,.25);k=cap&~half_;chk.append(cor(h_[k],l[k]));w=LP(cap.astype(np.float32),2.5);w=np.clip(w*2.2,0,1);fld[i]=(e_[0]*w,e_[1]*w)
print('検算：キャップの前の半分の升目で決めた格子と、残り半分の升目の明暗との相関 中央 %.2f'%np.median(chk),np.round(chk,2))
def run(t,its):
    global U
    U=np.median(np.stack([B[i] for i in use]),0).astype(np.float32);M={i:netd(*fld[i],t) for i in A};mb={i:rm(M[i],b2f[i]) for i in A};G={i:np.ones((S,S,1),np.float32) for i in A}
    for k in range(its):
        Ff={};n_=d_=0;Un=0
        for i in A:
            Ui=rm(U*G[i],f2b[i]);w=np.clip((M[i]-.45)/.5,0,1)**2;lp=lambda a:LP(a,1.8);Ff[i]=np.stack([lp((A[i]-(1-M[i])[...,None]*Ui)[...,q_]*w)/np.maximum(lp(w*M[i]),1e-3) for q_ in range(3)],-1).clip(5e-4,1)
            capz=rm(Uc.astype(np.float32),f2b[i])>.2;ff=Ff[i];md=np.median(ff[dsk&~capz],0);ff=np.where(capz[...,None],np.minimum(ff,md*1.5),ff);Ff[i]=ff
            m=mb[i];v_=np.clip((.5-m)/.4,0,1)**2;H_=(B[i]-m[...,None]*rm(ff,b2f[i]))/np.maximum(1-m,.4)[...,None];g_=LP(v_*H_.mean(2).clip(0),1.6)/np.maximum(LP(v_*U.mean(2),1.6),1e-5);G[i]=np.clip(g_,.2,5)[...,None].astype(np.float32)
            if i in use: H2=H_/G[i];e=np.abs(H2-U).mean(2)/(.01+.25*U.mean(2));w2=(v_/(1+e*e)+1e-4)[...,None];n_=n_+w2*H2;d_=d_+w2
        q=n_/d_;sm=np.stack([LP(q[...,q_]*d_[...,0],.3)/LP(d_[...,0],.3) for q_ in range(3)],-1);a=np.clip(d_/1.5,0,1);U=(a*q+(1-a)*sm).clip(1e-5,1).astype(np.float32)
        gg=LP(np.median(np.stack([G[i][...,0] for i in use]),0),1.6)[...,None];U=(U*gg).astype(np.float32);G={i:G[i]/gg for i in G}
    er=np.median([np.median((np.abs(A[i]-M[i][...,None]*Ff[i]-(1-M[i])[...,None]*rm(U*G[i],f2b[i])).mean(2)/A[i].mean(2))[dsk]) for i in use]);return M,Ff,G,er
U0=np.median(np.stack([B[i] for i in use]),0);res=[(run(t,2)[3],t) for t in(.15,.22,.3,.38)];print('網の線の半分の太さ mm と誤差',[(t,round(float(e),3)) for e,t in res]);t=min(res)[1];M_,Ff,G_,er=run(t,7);print('採用 線の太さ %.2f mm、網の面積の割合 %.2f'%(2*t,np.mean([M_[i][dsk].mean() for i in use])))
lines=lambda a,m,i,sg=1:(lambda l:np.median([abs((l*m*np.exp(-1j*(p))).sum())/max(1,m.sum()) for p in[phi[-2]+K2[0,0]*fld[i][0]+K2[0,1]*fld[i][1],phi[-1]+K2[1,0]*fld[i][0]+K2[1,1]*fld[i][1]]]))(hp(a))
A1=[];A2=[];R1=[];R2=[]
for i in use:
    capz=cv2.erode((rm(Uc.astype(np.float32),f2b[i])>.5).astype(np.uint8),np.ones((13,13)))>0;un=rm(U*G_[i],f2b[i]);A1.append(lines(A[i],capz,i));A2.append(lines(un,capz,i));R1.append(lines(A[i],ring,i));R2.append(lines(un,ring,i))
print('網の線の強さ：キャップの前 写真 %.3f → ユニットの層 %.3f、外周 写真 %.3f → ユニットの層 %.3f'%tuple(np.median(q) for q in(A1,A2,R1,R2)))
one=np.median(np.stack([A[i] for i in use]),0)
for i in hold:
    lg=lambda a:np.log(a.mean(2)+.002);z=lambda a:lg(a)-LP(lg(a),4);two=M_[i][...,None]*Ff[i]+(1-M_[i])[...,None]*rm(U*G_[i],f2b[i]);capz=rm(Uc.astype(np.float32),f2b[i])>.3;print('取り置き写真 %d（ユニットの層を作るのに使っていない）模様の相関：全体 1層 %.2f → 2層 %.2f、キャップの前 1層 %.2f → 2層 %.2f'%(i,cor(z(one)[dsk],z(A[i])[dsk]),cor(z(two)[dsk],z(A[i])[dsk]),cor(z(one)[capz],z(A[i])[capz]),cor(z(two)[capz],z(A[i])[capz])))
pickle.dump(dict(M=M_,U=U,U0=U0,F=Ff,G=G_,use=use,hold=hold,t=t),open('w/sp5.pkl','wb'));wh=np.quantile(one,.998);v=lambda a:(np.clip(a/wh,0,1)**(1/2.2)*255).astype(np.uint8)
def show(i): un=rm(U*G_[i],f2b[i]);un=np.where((rad<.0445)[...,None],un,A[i]);nt=M_[i][...,None]*Ff[i];nt=np.where((rad<.0445)[...,None],nt,0);return np.hstack([v(A[i]),v(nt*1.6),v(un)])
b_=sorted(use,key=lambda i:-c[i])[:1]+[hold[1]];cv2.imwrite('w/sp5.jpg',np.vstack([show(i) for i in b_]),[1,90]);cv2.imwrite('w/sp5b.jpg',np.hstack([v(U0),v(U)]),[1,90])

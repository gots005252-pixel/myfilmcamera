def dn(PTS,i,rad,sc=12.,cut=4.):
    uv,z=PTS[i];b=[int(q) for q in box(i)];g=np.stack(np.meshgrid(np.arange(b[0],b[1]),np.arange(b[2],b[3])),-1);d,j=KT(uv).query(g,16,distance_upper_bound=rad,workers=2);o=np.zeros(g.shape[:2],np.float32);fill(j,np.where(np.isfinite(d),d,0),z,CL[i][uv[:,1],uv[:,0]],CL[i][b[2]:b[3],b[0]:b[1]],o,sc);M=np.zeros((H,W),np.float32);M[b[2]:b[3],b[0]:b[1]]=o;return M
def dq(DM,nm):
    r=[]
    for i in list(DM):
        D=DM[i];o=obj[i];e=D-np.where(o,Z[i],0);h=o&(D>0);ring=(cv2.dilate(o.astype(np.uint8),np.ones((31,31)))>0)&~o;tb=table(i);w=ring&(D>0);bad=w&((tb==0)|(D<tb-.01));r.append((h.sum()/o.sum(),(np.abs(e[h])<.0015).mean(),(e[h]<-.0015).mean(),(e[h]>.0015).mean(),np.median(e[h])*1e3,bad.sum()/o.sum()))
    print('%-22s 物で奥行きあり %.0f%% うち正しい %.0f%% 手前 %.0f%% 奥 %.0f%% 中央 %.2f mm ／ 物の外のはみ出し（物の画素比）%.0f%%'%(nm,*[100*x for x in np.nanmean(r,0)[:4]],np.nanmean(r,0)[4],100*np.nanmean(r,0)[5]),flush=True)
P0={i:(PT[i][0],PT[i][1]) for i in tr_};vv=tr_[::6]
r=[];print([(int(i),int(obj[i][P0[i][0][:,1],P0[i][0][:,0]].sum())) for i in tr_])
for i in vv:
    uv,z=P0[i];o=obj[i][uv[:,1],uv[:,0]];e=(z-Z[i][uv[:,1],uv[:,0]])[o]*1e3;len(e) and r.append(np.percentile(e,[5,25,50,75,95]))
print('点の奥行きの誤差 mm',np.nanmean(r,0).round(2))
for rad,sc,cut in((14,12.,4),(8,12.,4),(6,12.,4),(8,5.,4),(6,5.,4)): dq({i:dn(P0,i,rad,sc) for i in vv},'半径%d 色%.0f'%(rad,sc))
print([(int(i),int(obj[i][P0[i][0][:,1],P0[i][0][:,0]].sum()),round(float(np.linalg.norm(inv(tp['t'][ix])[i]-t[i])*1e3),1)) for i in range(N) if i in P0 and (obj[i][P0[i][0][:,1],P0[i][0][:,0]].sum()<900 or np.linalg.norm(inv(tp['t'][ix])[i]-t[i])>.002)])

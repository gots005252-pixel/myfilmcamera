from feat import *
from scipy.optimize import least_squares
from scipy.spatial.transform import Rotation as Rot
o,ua,ub,n=frame('w1')
def det(roi,rmin,rmax,p2,blur):
    V=views('w1');out={};x0,y0,x1,y1=[int(v/MM) for v in roi]
    for i,im in V.items():
        g=cv2.medianBlur(cv2.cvtColor(im,cv2.COLOR_BGR2GRAY),blur)[y0:y1,x0:x1]
        c=cv2.HoughCircles(g,cv2.HOUGH_GRADIENT,1,1000,param1=60,param2=p2,minRadius=int(rmin/MM),maxRadius=int(rmax/MM))
        if c is not None:
            x,y,_=c[0,0];P=o+ua*(x+x0)*MM/1000+ub*(y+y0)*MM/1000
            out[i]=proj(photos[i],P[None])[0][0]   # half-res pixel
    return out
feats={'cap':det((55,50,82,78),8,15,20,5)}
for nm,(a,bb) in {'TL':(25,17),'TR':(104,17),'BL':(25,96),'BR':(104,96)}.items():
    feats[nm]=det((a-9,bb-9,a+9,bb+9),2.5,6,12,5)
ids=sorted(set().union(*[set(v) for v in feats.values()]))
obs=[(f,i,uv) for f,d in feats.items() for i,uv in d.items()]
print('views',len(ids),'obs',len(obs))
def cam(i,dp):
    R,t=pose(photos[i]);r=Rot.from_rotvec(dp[:3]).as_matrix();return R@r,t+dp[3:]
def projX(i,dp,X):
    R,t=cam(i,dp);Xc=(X-t)@R;uv=Xc@Km.T;return uv[:2]/uv[2]
def model_pts(q,constrained):
    if constrained:
        a,b,dc,sx,sy,db,th=q
        c,s=np.cos(th),np.sin(th);P={'cap':(a,b,dc)}
        for nm,(px,py) in {'TL':(-1,-1),'TR':(1,-1),'BL':(-1,1),'BR':(1,1)}.items():
            P[nm]=(a+c*px*sx-s*py*sy,b+s*px*sx+c*py*sy,db)
    else:
        P={nm:tuple(q[3*k:3*k+3]) for k,nm in enumerate(['cap','TL','TR','BL','BR'])}
    return {k:o+ua*v[0]/1000+ub*v[1]/1000+n*v[2]/1000 for k,v in P.items()}
SIG_R,SIG_T,SIG_PX=np.radians(0.3),0.002,1.0
def resid(x,constrained,nq,fixpose=False):
    q=x[:nq];dps={i:(np.zeros(6) if fixpose else x[nq+6*k:nq+6*k+6]) for k,i in enumerate(ids)}
    P=model_pts(q,constrained);r=[]
    for f,i,uv in obs:r+=list((projX(i,dps[i],P[f])-uv)/SIG_PX)
    if not fixpose:
        for i in ids:r+=list(dps[i][:3]/SIG_R)+list(dps[i][3:]/SIG_T)
    return np.array(r)
def solve(constrained,fixpose):
    q0=[68,62,-5,40,39,1,0] if constrained else [68.5,63.8,-5.4,25.1,19.3,2.6,103.3,18.6,0.6,25.1,96.7,-0.5,105.1,97.3,3.6]
    nq=len(q0);x0=np.r_[q0,np.zeros(0 if fixpose else 6*len(ids))]
    s=least_squares(resid,x0,args=(constrained,nq,fixpose),loss='huber',f_scale=3.0)
    rr=resid(s.x,constrained,nq,fixpose)[:2*len(obs)]
    return s.x[:nq],rr,nq
for cons in (False,True):
  for fp in (True,False):
    q,rr,nq=solve(cons,fp);rpx=np.sqrt((rr.reshape(-1,2)**2).sum(1))
    k=nq+(0 if fp else 6*len(ids));N=len(rr)
    print(('constrained' if cons else 'free'),('poses fixed' if fp else 'poses adjusted'),'k',nq,'median px %.2f p90 %.2f'%(np.median(rpx),np.percentile(rpx,90)),'AIC-ish %.0f'%(np.sum(np.minimum(rr**2,9))+2*nq))
    print('   ',np.round(q,2).tolist())
print('--- uncertainty (constrained, poses adjusted)')
q0=[68,62,-5,40,39,1,0];nq=7;x0=np.r_[q0,np.zeros(6*len(ids))]
s=least_squares(resid,x0,args=(True,nq,False),loss='huber',f_scale=3.0)
J=s.jac;cov=np.linalg.pinv(J.T@J)
for nm,v,sd in zip(['a','b','cap_depth','sx','sy','boss_depth','theta'],s.x[:7],np.sqrt(np.diag(cov))[:7]):print(nm,round(v,2),'±',round(sd,2))
# leave-view-cluster-out: views 61-67 vs 120-127
for name,grp in [('only 61-67',lambda i:i<100),('only 120-127',lambda i:i>100)]:
    keep=[k for k,(f,i,uv) in enumerate(obs) if grp(i)];ob=obs[:]
    obs[:]=[ob[k] for k in keep];ids_b=ids[:];ids[:]=[i for i in ids if grp(i)]
    x0=np.r_[q0,np.zeros(6*len(ids))];s2=least_squares(resid,x0,args=(True,nq,False),loss='huber',f_scale=3.0)
    print(name,np.round(s2.x[:7],2).tolist());obs[:]=ob;ids[:]=ids_b

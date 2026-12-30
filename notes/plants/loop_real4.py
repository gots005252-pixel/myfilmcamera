import sys;sys.argv+=['2','0'];s=open('loop4.py').read();exec(s[:s.index("if __name__")])
r_=open('real.py').read();exec(r_[r_.index("def shade("):r_.index("v0_=views")])
V_,F_=V0,F0;vw=views(V_,F_);ref=vw[2].copy();print('今 %.1f%%'%agS(vw,ref),'8 mm ずらすと %.1f%%'%agS(vw,ref,.008),flush=True);mem={}
for r in range(2): V_,F_,PTS,ex=rnd3(V_,F_,vw,mem);vw=views(V_,F_);print('回 %d %.1f%%'%(r+1,agS(vw,ref)),ex,flush=True)
g_=open('gate.py').read().replace("lsr(","lsr(") 
# 採否も重ね合わせの一致で
g_=g_.replace("s,z,su,ma_,tx,co,_=srch(I,R,t,k4,i,NB2[i],q,D_,NN,nd,0.,STEP,3,CL[i],25.)","s=stv(I,R,t,k4,i,NBS[i],q,D_,NN,5,CL[i],60.,v[0],True,.004,CL,10,.5);tx=np.full(len(q),9.)")
exec(g_);vo=views(V0,F0);V5,F5,w=merge_(V0,F0,vo,PTS,vw,V_,F_);print('採否のあと %.1f%%'%agS(views(V5,F5),ref))
hs=np.nonzero(hold)[0];row=[]
for i in hs[[1,len(hs)//2]]:
    b=[int(x) for x in box(i)];c=np.s_[b[2]:b[3],b[0]:b[1]];row.append(np.hstack([cv2.resize(a[c],(440,440)) for a in(G[i],shade(V0,F0,i),shade(V_,F_,i),shade(V5,F5,i))]))
cv2.imwrite('/tmp/r4_%s.jpg'%os.path.basename(O),np.vstack(row))

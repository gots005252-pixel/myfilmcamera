s=open('/home/claude/team/notes/plants/ele_scene2.py').read()
def rep(a,b,n=1):
    global s
    assert s.count(a)>=1,a; s=s.replace(a,b,n)
rep("objs={}","objs={};SK=[]   # 正解の骨組み：(親, 親の点の番号, 段, 点, 太さ)")
# もみじ：乱数の順は変えず、骨組みだけ記録
rep("    tube(T,Q,R,16,.07)\n","    tube(T,Q,R,16,.07);SK.append((-1,-1,0,np.array(Q),np.array(R)))\n")
rep("def branch(p,d,L,r,lv):","def branch(p,d,L,r,lv,pa=0,pk=0):")
rep("tube(T,pts,np.linspace(r,r*.45,n+1),7,.05)","tube(T,pts,np.linspace(r,r*.45,n+1),7,.05);me=len(SK);SK.append((pa,pk,2-lv,np.array(pts),np.linspace(r,r*.45,n+1)))")
rep("r*.45,lv-1)","r*.45,lv-1,me,i)")
rep(".0036-.0003*i,1)",".0036-.0003*i,1,0,10+i*3+2)")
pine='''elif kind=='pine':
    A=Acc();lathe(A,[(.052,0),(.060,.010),(.068,.034),(.072,.037),(.072,.041),(.064,.041),(.062,.033)],64,1.2,.82,5);mesh('鉢',A.V,A.F,mat('pot',(.10,.035,.02),(.2,.08,.045),60,.4),False)
    G=Acc();n=60;g=np.linspace(-1,1,n);V=[(.073*x,.033+.012*(1-x*x)*(1-z*z)+.0015*random.uniform(-1,1),.049*z) for x in g for z in g];G.add(V,[(i*n+j,i*n+j+1,(i+1)*n+j+1,(i+1)*n+j) for i in range(n-1) for j in range(n-1)]);mesh('こけ',G.V,G.F,mat('moss',(.03,.05,.012),(.13,.15,.05),220,.9))
    T=Acc();Jn=Acc();Lf=Acc();tips=[];rs=np.random.default_rng(11)
    def sm(P,m): # なめらかな曲線（Catmull-Rom）
        P=np.array(P,float);P=np.vstack([2*P[0]-P[1],P,2*P[-1]-P[-2]]);o=[]
        for i in range(1,len(P)-2):
            for k in range(m): u=k/m;a,b,c,d=P[i-1:i+3];o.append(.5*((2*b)+(c-a)*u+(2*a-5*b+4*c-d)*u*u+(3*b-a-3*c+d)*u**3))
        return np.array(o+[P[-2]])
    # 幹：模様木。根元は太く、左右前後に曲がり、曲がりの外から枝を出す
    TP=[(-.004,.036,0),(-.012,.060,.006),(.004,.082,.012),(.024,.102,.002),(.022,.122,-.012),(.002,.140,-.012),(-.012,.157,0),(-.004,.174,.010),(.008,.188,.006),(.010,.202,-.003)]
    Q=sm(TP,6);u=np.linspace(0,1,len(Q));R=.0125*(1-u)**.8+.0018+.006*np.exp(-u*14);tube(T,Q,R,18,.09);SK.append((-1,-1,0,Q,R))
    for a in np.arange(6)*1.05+.3: # 根張り
        d=np.array([math.cos(a),0,math.sin(a)]);p0=Q[1]+d*.006;tube(T,sm([p0,p0+d*.010+[0,-.007,0],p0+d*.020+[0,-.013,0]],4),np.linspace(.0045,.0015,9),8,.08)
    def tuft(p,d): # 二葉の松葉。枝先から上向きに開く
        for _ in range(26):
            v=nv(d*.55+np.array([0,.45,0])+rs.normal(0,.55,3));L=rs.uniform(.010,.015);q=p-d*rs.uniform(0,.005)
            for s in(-1,1): w=nv(v+rs.normal(0,.07,3));a,b,_=frame(w);h=.00032;c=q+w*L*.5+np.array([0,.0006,0]);e=q+w*L;Lf.add([q+a*h,q-a*h*.5+b*h*.87,q-a*h*.5-b*h*.87,c+a*h,c-a*h*.5+b*h*.87,c-a*h*.5-b*h*.87,e],[(0,1,4,3),(1,2,5,4),(2,0,3,5),(3,4,6),(4,5,6),(5,3,6)])
    def grow(p,d,L,r,o,pa,pk,flat): # 節ごとに折れ曲がり、枝先は棚になって水平から少し上へ
        n={1:7,2:5,3:3}[o];K_=[np.array(p,float)];d=nv(np.array(d,float));side=np.sign(rs.normal())
        for i in range(n):
            s=np.cross(d,[0,1.,0]);d=nv(d+side*s*rs.uniform(.15,.5)+np.array([0,(-.10 if o==1 and i<n*.6 else .10)+rs.normal(0,.10),0]));d[1]*=flat;d=nv(d);side=-side;K_.append(K_[-1]+d*L/n*rs.uniform(.8,1.2))
        P=sm(K_,4);rr=r*np.linspace(1,.42,len(P));tube(T,P,rr,{1:10,2:8,3:6}[o],.07);me=len(SK);SK.append((pa,pk,o,P,rr))
        if o==3: tips.append((P[-1],nv(P[-1]-P[-3])));tips.append((P[len(P)//2],nv(P[-1]-P[-3])));return
        sg=1
        for i in range(2 if o==1 else 1,n+1): # 節から左右交互。先は二またに分かれる
            k=min(i*4,len(P)-1);dd=nv(P[min(k+1,len(P)-1)]-P[k-1]);s=np.cross(dd,[0,1.,0])
            for g_ in ((sg,-sg) if i==n else (sg,)):
                if i<n and rs.random()<.12: continue
                f=1-.45*i/n;grow(P[k],nv(dd*rs.uniform(.5,.9)+s*g_*rs.uniform(.6,1.1)+np.array([0,rs.uniform(0,.3),0])),L*rs.uniform(.42,.58)*(f+.25),rr[k]*rs.uniform(.5,.66),o+1,me,k,flat)
            sg=-sg
    for k,az,L,r in [(14,200,.082,.0046),(19,15,.088,.0044),(22,95,.055,.0036),(28,330,.062,.0036),(32,170,.066,.0033),(36,250,.046,.0028),(41,40,.044,.0026),(45,190,.036,.0023),(49,300,.030,.0020),(53,90,.022,.0016)]:
        a=math.radians(az);grow(Q[k],(math.cos(a),.05,math.sin(a)),L,r,1,0,k,.75)
    # 神（白く枯れた枝）：葉のない短い枝
    a=math.radians(130);d=np.array([math.cos(a),.35,math.sin(a)]);J=sm([Q[17],Q[17]+d*.014,Q[17]+d*.026+[.004,.004,0],Q[17]+d*.036+[.002,.012,.003]],4);jr=np.linspace(.0036,.0007,len(J));tube(Jn,J,jr,9,.08);SK.append((0,17,1,J,jr))
    for p,d in tips: tuft(p,d)
    print('枝',[sum(b[2]==o for b in SK) for o in range(4)],'枝先',len(tips),'松葉',len(tips)*52,flush=True)
    mesh('幹と枝',T.V,T.F,mat('bark',(.045,.03,.022),(.24,.17,.12),190,.95));mesh('神',Jn.V,Jn.F,mat('jin',(.38,.34,.28),(.62,.58,.5),200,.8));mesh('葉',Lf.V,Lf.F,mat('needle',(.02,.07,.015),(.10,.20,.05),60,.5),False);H0,size=.12,.27
else:
'''
i=s.index("else:\n    A=Acc();lathe(A,[(.045,0)");s=s[:i]+pine+s[i+6:]
rep("kind=='bonsai' else 1.)+ar","kind in('bonsai','pine') else 1.)+ar")
rep("H0=H0,size=size)","H0=H0,size=size)\nif SK: np.savez(out+'/skel.npz',P=np.concatenate([b[3] for b in SK]),r=np.concatenate([b[4] for b in SK]),n=[len(b[3]) for b in SK],pa=[b[0] for b in SK],pk=[b[1] for b in SK],od=[b[2] for b in SK])")
open('scene3.py','w').write(s)
s=open('scene3.py').read()
a="R_.filepath='/tmp/%s_%s.png'%(kind,light);bpy.ops.render.render(write_still=True);im=cv2.imread(R_.filepath).astype(np.float32);"
assert a in s
s=s.replace(a,"""fp='/tmp/%s_%s.png'%(kind,light);R_.filepath=fp;R_.use_border=False;R_.resolution_percentage=50;bpy.ops.render.render(write_still=True);im=cv2.resize(cv2.imread(fp),(RW,RH),interpolation=cv2.INTER_CUBIC).astype(np.float32)
    # 物のまわりだけ元の解像度で描き直す（机と背景は半分の解像度。時間の節約）
    p=(np.concatenate([a_ for v in objs.values() for a_,_ in v])[::7]-t)@R;u=fx*p[:,0]/p[:,2]+RW/2;v_=fx*p[:,1]/p[:,2]+RH/2;x0,x1,y0,y1=[int(np.clip(q,0,m)) for q,m in((u.min()-20,RW),(u.max()+20,RW),(v_.min()-20,RH),(v_.max()+20,RH))]
    R_.resolution_percentage=100;R_.use_border=True;R_.use_crop_to_border=False;R_.border_min_x,R_.border_max_x,R_.border_min_y,R_.border_max_y=x0/RW,x1/RW,1-y1/RH,1-y0/RH;bpy.ops.render.render(write_still=True);c2=cv2.imread(fp);im[y0+2:y1-2,x0+2:x1-2]=c2[y0+2:y1-2,x0+2:x1-2]
    """)
open('scene3.py','w').write(s)

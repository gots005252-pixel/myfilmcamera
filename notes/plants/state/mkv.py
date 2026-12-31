# 房ごとに状態の違う松の場面を作る：scene3.py（../tree/mk.py の出力）→ scene4.py。正解の松葉は needles.npz（根元・中・先など 5 点の曲線、房の番号）
s=open('scene3.py').read()
def rep(a,b):
    global s
    assert s.count(a)==1,(s.count(a),a); s=s.replace(a,b)
i=s.index("    def tuft(p,d):");j=s.index("    def grow(p,d,L,r,o,pa,pk,flat)")
s=s[:i]+'''    NP=[];NI=[];NK=[];LC4=[]   # 松葉の曲線、房の番号、房の状態、頂点の色
    def tuft(p,d,bs): # 二葉の松葉。軸に沿って葉の束が並び、房ごとに 長さ・開き・反り・垂れ・本数・色 が違う
        ti=len(NK);kind_=rs.choice(5,p=[.42,.16,.16,.14,.12])   # 0 成葉 1 芽（短く閉じる、明るい）2 垂れ（長く開いて下がる）3 透かし（少ない）4 片側だけ
        L0=bs*{0:.0125,1:.0080,2:.0155,3:.0130,4:.0120}[kind_]*rs.uniform(.85,1.15);n={0:26,1:20,2:28,3:11,4:15}[kind_];n=int(n*rs.uniform(.8,1.2));ax_=nv(d*.6+np.array([0,.45,0])+rs.normal(0,.25,3));al=rs.uniform(.004,.007)*(1.3 if kind_ in(0,2) else .9)
        op=math.radians({0:50,1:20,2:70,3:55,4:50}[kind_]*rs.uniform(.85,1.15));g={0:.10,1:.0,2:.38,3:.12,4:.12}[kind_]*rs.uniform(.6,1.4);cur=rs.uniform(-.10,.18)
        col=np.array({0:(1.,1,1),1:(1.9,1.45,1.3),2:(.75,.72,.85),3:(1.25,1.05,.9),4:(1.1,1,1)}[kind_])*rs.uniform(.85,1.15);yel=rs.uniform(0,.5) if rs.random()<.3 else 0.;a,b,_=frame(ax_);side=rs.uniform(0,6.283);NK.append((kind_,L0,n,op,g,cur,al,yel,*ax_,*p))
        for q in range(n):
            u=(q+.5)/n;ph=side+(rs.uniform(-1.1,1.1) if kind_==4 else q*2.39996);th=op*(1.35-.85*u)*rs.uniform(.8,1.2);o=p-ax_*al*(1-u);rd=math.cos(ph)*a+math.sin(ph)*b;v=nv(ax_*math.cos(th)+rd*math.sin(th));L=L0*(1.05-.25*u)*rs.uniform(.88,1.1);tp=rs.uniform(.04,.16);tw=nv(np.cross(v,rs.normal(size=3)));cu=cur+rs.normal(0,.05)
            for sg in(-1,1):
                w=nv(v+sg*tp*tw);nrm=nv(rd-w*(rd@w)+1e-6);t_=np.linspace(0,1,5)[:,None];C_=o+w*L*t_+(nrm*cu*.5-np.array([0,g*.5,0]))*L*t_**2;C_=o+(C_-o)*L/np.linalg.norm(np.diff(C_,axis=0),axis=1).sum()
                NP.append(C_);NI.append(ti);V=[]
                for k in range(4):
                    x,y,_=frame(C_[min(k+1,4)]-C_[max(k-1,0)]);h=.00032*(1,1,.92,.72)[k];V+=[C_[k]+x*h,C_[k]-x*h*.5+y*h*.87,C_[k]-x*h*.5-y*h*.87]
                F=[f for k in range(3) for m in range(3) for f in [(3*k+m,3*k+(m+1)%3,3*k+3+(m+1)%3,3*k+3+m)]]+[(9,10,12),(10,11,12),(11,9,12)];Lf.add(V+[C_[4]],F)
                for k in range(5): c=col*(1+yel*np.array([1.9,.7,-.2])*(k/4)**2)*(np.array([1.5,1.1,1.]) if k==0 else 1);LC4.extend([(*np.clip(c,0,4)/4,1.)]*(3 if k<4 else 1))
'''+s[j:]
rep("if o==3: tips.append((P[-1],nv(P[-1]-P[-3])));tips.append((P[len(P)//2],nv(P[-1]-P[-3])));return","if o==3: tips.append((P[-1],nv(P[-1]-P[-3]),BSC[0]));tips.append((P[len(P)//2],nv(P[-1]-P[-3]),BSC[0]));return")
rep("        a=math.radians(az);grow(Q[k],(math.cos(a),.05,math.sin(a)),L,r,1,0,k,.75)","        BSC=[rs.uniform(.8,1.2)];a=math.radians(az);grow(Q[k],(math.cos(a),.05,math.sin(a)),L,r,1,0,k,.75)")
rep("for p,d in tips: tuft(p,d)","for p,d,bs in tips: tuft(p,d,bs)\n    np.savez(out+'/needles.npz',P=np.array(NP),I=np.array(NI),K=np.array(NK))")
rep("np.random.default_rng(11)","np.random.default_rng(int(os.environ.get('SD','11')))")
rep("mesh('葉',Lf.V,Lf.F,mat('needle',(.02,.07,.015),(.10,.20,.05),60,.5),False);H0,size=.12,.27",'''mm=mat('needle',(.02,.07,.015),(.10,.20,.05),60,.5);N_=mm.node_tree.nodes;L_=mm.node_tree.links;b_=N_['Principled BSDF'];src=b_.inputs['Base Color'].links[0].from_socket;at=N_.new('ShaderNodeAttribute');at.attribute_name='nc';mx=N_.new('ShaderNodeVectorMath');mx.operation='MULTIPLY';m4=N_.new('ShaderNodeVectorMath');m4.operation='SCALE';m4.inputs['Scale'].default_value=4.;L_.new(at.outputs['Color'],m4.inputs[0]);L_.new(src,mx.inputs[0]);L_.new(m4.outputs[0],mx.inputs[1]);L_.new(mx.outputs[0],b_.inputs['Base Color'])
    lo_=mesh('葉',Lf.V,Lf.F,mm,False);ca=lo_.data.color_attributes.new('nc','FLOAT_COLOR','POINT');ca.data.foreach_set('color',np.array(LC4,np.float32).ravel());H0,size=.12,.27''')
s=s.replace("len(tips)*52","len(NI)").replace("/tmp/%s_%s.png'%(kind,light)","/tmp/%s_%s.png'%(kind,os.path.basename(out))")
open('scene4.py','w').write(s)

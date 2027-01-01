# 学習用の松：幹の曲がり・枝の向き・葉の色・光・撮影位置を種ごとに変える（scene4.py → scene5.py）
s=open('scene4.py').read()
def rep(a,b):
    global s
    assert s.count(a)==1,(s.count(a),a); s=s.replace(a,b)
rep("    Q=sm(TP,6);","    rx=np.random.default_rng(1000+int(os.environ['SD']));TP=[np.array(p)*[rx.uniform(.3,1.7),1,rx.uniform(.3,1.7)]+np.array([rx.normal(0,.004),0,rx.normal(0,.004)])*(i>1) for i,p in enumerate(TP)];TP=[p*[1,rx.uniform(.99,1.01),1] for p in TP]\n    Q=sm(TP,6);")
rep("BSC=[rs.uniform(.8,1.2)];a=math.radians(az)","BSC=[rs.uniform(.8,1.2)];az=az+rx.uniform(-60,60);L=L*rx.uniform(.75,1.25);a=math.radians(az)")
rep("mm=mat('needle',(.02,.07,.015),(.10,.20,.05),60,.5)","cm=rx.uniform(.7,1.4,3)*rx.uniform(.7,1.3);mm=mat('needle',tuple(cm*[.02,.07,.015]),tuple(cm*[.10,.20,.05]),60,rx.uniform(.35,.65))")
rep("lo.location=B((1.25,.75,-.35))","lx=np.random.default_rng(2000+int(os.environ['SD']));la.energy*=lx.uniform(.5,2.5);az_=lx.uniform(0,6.28);lo.location=B((1.25*math.cos(az_),lx.uniform(.5,1.1),1.25*math.sin(az_)));W.node_tree.nodes['Background'].inputs[1].default_value=lx.uniform(.35,1.1)")
rep("sel=np.linspace(0,len(ph)-1,NV).astype(int)","sel=np.linspace(0,len(ph)-1,NV+1)[:-1].astype(int)+int(os.environ['SD'])*7%(len(ph)//(NV+1))")
open('scene5.py','w').write(s)

# 盆栽・生け花の正解つき場面を作り、暗い場所の写真として描く： python3 scene.py <bonsai|ikebana> <出力> <枚数> <明るさ dim|bright> [試し描き]
import bpy,sys,math,random,json,re,os,numpy as np
kind,out,NV,light=sys.argv[1],sys.argv[2],int(sys.argv[3]),sys.argv[4];test=len(sys.argv)>5
random.seed(5);np.random.seed(5);bpy.ops.wm.read_factory_settings(use_empty=True);S=bpy.context.scene;os.makedirs(out+'/photos',exist_ok=True)
objs={}
def B(p): return (p[0],-p[2],p[1])   # 世界(y 上)→ Blender(z 上)
def mat(name,c1,c2,scale,rough=.6,trans=0,det=8,stretch=None,coord='Object'):
    m=bpy.data.materials.new(name);m.use_nodes=True;N=m.node_tree.nodes;L=m.node_tree.links;b=N['Principled BSDF'];n=N.new('ShaderNodeTexNoise');n.inputs['Scale'].default_value=scale;n.inputs['Detail'].default_value=det;r=N.new('ShaderNodeValToRGB');r.color_ramp.elements[0].color=(*c1,1);r.color_ramp.elements[1].color=(*c2,1);r.color_ramp.elements[0].position=.36;r.color_ramp.elements[1].position=.64
    t=N.new('ShaderNodeTexCoord');mp=N.new('ShaderNodeMapping');mp.inputs['Scale'].default_value=stretch or (1,1,1);L.new(t.outputs[coord],mp.inputs[0]);L.new(mp.outputs[0],n.inputs['Vector']);L.new(n.outputs[0],r.inputs[0]);L.new(r.outputs[0],b.inputs['Base Color']);b.inputs['Roughness'].default_value=rough
    if trans: b.inputs['Transmission Weight'].default_value=0;b.inputs['Subsurface Weight'].default_value=0
    return m
def mesh(cls,V,F,m,smooth=True):
    me=bpy.data.meshes.new(cls);me.from_pydata([B(v) for v in V],[],F);me.update();o=bpy.data.objects.new(cls,me);S.collection.objects.link(o);me.materials.append(m)
    if smooth: me.polygons.foreach_set('use_smooth',[True]*len(me.polygons))
    if cls: objs.setdefault(cls,[]).append((np.array(V,float),F))
    return o
class Acc:
    def __init__(s): s.V=[];s.F=[]
    def add(s,V,F): k=len(s.V);s.V+=[tuple(v) for v in V];s.F+=[tuple(i+k for i in f) for f in F]
nv=lambda a:a/np.linalg.norm(a)
def frame(d,up=(0,1,0)): d=nv(np.array(d,float));u=np.array(up,float);u=u if abs(d@u)<.95 else np.array([1.,0,0]);a=nv(np.cross(u,d));return a,np.cross(d,a),d
def tube(A,P,R,n=10,bump=0):
    P=np.array(P);V=[];F=[]
    for i,p in enumerate(P):
        d=P[min(i+1,len(P)-1)]-P[max(i-1,0)];a,b,_=frame(d)
        for k in range(n): t=2*math.pi*k/n;r=R[i]*(1+bump*random.uniform(-1,1));V.append(p+r*(math.cos(t)*a+math.sin(t)*b))
    for i in range(len(P)-1):
        for k in range(n): F.append((i*n+k,i*n+(k+1)%n,(i+1)*n+(k+1)%n,(i+1)*n+k))
    F.append(tuple(range(n))[::-1]);F.append(tuple((len(P)-1)*n+k for k in range(n)));A.add(V,F)
def sheet(A,o,d,up,L,Wd,prof,cup,bend,th=.0003,nu=8,nv_=6):
    # 薄い曲面（花びら・葉）。表と裏を th だけ離して閉じる
    a,b,d=frame(d,up);V=[]
    for s in(0,1):
        for i in range(nu+1):
            u=i/nu
            for j in range(nv_+1):
                w=(j/nv_*2-1);x=w*Wd/2*prof(u);h=cup*(w*w-.3)*Wd*prof(u)+bend*L*u*u;V.append(np.array(o)+d*(u*L*(1-.15*abs(bend)*u))+a*x+b*(h-s*th))
    m=(nu+1)*(nv_+1);F=[]
    for i in range(nu):
        for j in range(nv_): q=i*(nv_+1)+j;f=(q,q+1,q+nv_+2,q+nv_+1);F.append(f);F.append(tuple(x+m for x in f[::-1]))
    ring=[j for j in range(nv_+1)]+[i*(nv_+1)+nv_ for i in range(1,nu+1)]+[nu*(nv_+1)+j for j in range(nv_-1,-1,-1)]+[i*(nv_+1) for i in range(nu-1,0,-1)]
    for i in range(len(ring)): p,q=ring[i],ring[(i+1)%len(ring)];F.append((q,p,p+m,q+m))
    A.add(V,F)
def maple(A,o,d,up,s,th=.0003):
    a,b,d=frame(d,up);pts=[]
    for k in range(-2,3):
        t=k*.75;r=(1,.92,.62)[abs(k)];pts.append((math.sin(t)*r,math.cos(t)*r))
        if k<2: t2=t+.375;pts.append((math.sin(t2)*.38,math.cos(t2)*.38))
    pts=[(0,-.05)]+pts;V=[];f=random.uniform(.1,.35)
    for z in(0,1): V+=[np.array(o)+s*(a*x+d*y+b*(f*abs(x)-.25*y*y))-b*z*th for x,y in pts]
    n=len(pts);F=[(0,i,i+1) for i in range(1,n-1)]+[(n,n+i+1,n+i) for i in range(1,n-1)]+[((i+1)%n,i,i+n,(i+1)%n+n) for i in range(n)];A.add(V,F)
def lathe(A,prof,n=48,sx=1,sz=1,sq=2):
    V=[];F=[]
    for r,y in prof:
        for k in range(n): t=2*math.pi*k/n;c,s=math.cos(t),math.sin(t);g=(abs(c)**sq+abs(s)**sq)**(-1/sq);V.append((r*c*g*sx,y,r*s*g*sz))
    for i in range(len(prof)-1):
        for k in range(n): F.append((i*n+k,(i+1)*n+k,(i+1)*n+(k+1)%n,i*n+(k+1)%n))
    F.append(tuple(range(n)));F.append(tuple((len(prof)-1)*n+k for k in range(n))[::-1]);A.add(V,F)
if kind=='bonsai':
    A=Acc();lathe(A,[(.055,0),(.062,.012),(.07,.045),(.074,.048),(.074,.052),(.066,.052),(.064,.042)],64,1.15,.8,5);mesh('鉢',A.V,A.F,mat('pot',(.03,.035,.06),(.09,.1,.14),60,.3),False)
    G=Acc();n=60;g=np.linspace(-1,1,n);V=[(.073*x,.042+.012*(1-x*x)*(1-z*z)+.0015*random.uniform(-1,1),.050*z) for x in g for z in g];G.add(V,[(i*n+j,i*n+j+1,(i+1)*n+j+1,(i+1)*n+j) for i in range(n-1) for j in range(n-1)]);mesh('こけ',G.V,G.F,mat('moss',(.02,.05,.01),(.1,.17,.04),220,.9))
    T=Acc();Lf=Acc();ends=[]
    P=[np.array([0,.045,0]),np.array([.012,.07,.004]),np.array([.026,.095,-.004]),np.array([.02,.12,-.012]),np.array([0,.142,-.006]),np.array([-.012,.165,.006]),np.array([-.004,.19,.01]),np.array([.006,.212,.004])]
    Q=[];R=[]
    for i in range(len(P)-1):
        for k in range(5): t=k/5;Q.append(P[i]*(1-t)+P[i+1]*t);R.append(.0115*(1-(i+t)/8.2)+.0012)
    tube(T,Q,R,16,.07)
    def branch(p,d,L,r,lv):
        pts=[p];d=nv(d);n=7
        for i in range(n): d=nv(d+np.random.normal(0,.16,3)+np.array([0,.03,0]));pts.append(pts[-1]+d*L/n)
        tube(T,pts,np.linspace(r,r*.45,n+1),7,.05)
        if lv==0: ends.extend([(q,d) for q in pts[3:]]);return
        for i in range(2,n+1):
            for sgn in(-1,1): 
                if random.random()<.8: s=np.cross(d,[0,1.,0])*sgn;branch(pts[i],nv(d*.6+s*random.uniform(.6,1.1)+np.array([0,random.uniform(-.05,.35),0])),L*random.uniform(.35,.55),r*.45,lv-1)
    for i,(az,L) in enumerate([(20,.075),(170,.08),(275,.06),(75,.055),(210,.055),(330,.05),(120,.04)]): a=math.radians(az);branch(Q[10+i*3+2],np.array([math.cos(a),.12,math.sin(a)]),L,.0036-.0003*i,1)
    for p,d in ends:
        for _ in range(2): v=nv(np.array([random.gauss(0,1),random.gauss(-.1,.35),random.gauss(0,1)]));maple(Lf,p+v*.004,v,np.array([random.gauss(0,.35),1,random.gauss(0,.35)]),random.uniform(.007,.0115))
    mesh('幹と枝',T.V,T.F,mat('bark',(.05,.035,.025),(.2,.15,.11),160,.9));mesh('葉',Lf.V,Lf.F,mat('leaf',(.035,.10,.015),(.22,.33,.06),90,.55),False);H0,size=.125,.27
else:
    A=Acc();lathe(A,[(.045,0),(.05,.01),(.06,.035),(.064,.05),(.060,.05),(.054,.032),(.001,.028)],64);mesh('器',A.V,A.F,mat('vase',(.05,.06,.07),(.16,.17,.17),45,.35))
    T=Acc();Pt=Acc();Lf=Acc();Ce=Acc()
    def stem(p,q,b,r0,r1,n=14):
        p,q,b=map(np.array,(p,q,b));P=[(1-t)**2*p+2*t*(1-t)*b+t*t*q for t in np.linspace(0,1,n)];tube(T,P,np.linspace(r0,r1,n),8,.04);return P
    fl=[((.0,.03,.0),(-.015,.215,.02),(-.05,.13,0),.019),((.005,.03,.0),(.075,.165,.03),(.02,.12,.03),.022),((0,.03,.005),(-.075,.125,.045),(-.02,.1,.03),.021),((0,.03,-.005),(.03,.13,-.065),(.01,.09,-.03),.020),((0,.03,.005),(.012,.105,.075),(0,.08,.03),.023)]
    pf=lambda u:max(.12,math.sin(math.pi*min(1,.12+u*.80))**.7)
    for p,q,b,L in fl:
        P=stem(p,q,b,.0022,.0014);d=nv(P[-1]-P[-3]+np.array([0,.02*0+.004,0])+.012*nv(np.array([q[0],0,q[2]])));a,c,d=frame(d);o=P[-1]
        for ring,(n,op,s) in enumerate([(7,1.25,1.),(6,.85,.85),(5,.45,.62)]):
            for k in range(n): t=2*math.pi*(k+.5*ring)/n+random.uniform(-.08,.08);rd=math.cos(t)*a+math.sin(t)*c;sheet(Pt,o+rd*.0025,nv(rd*math.sin(op)+d*math.cos(op)),d,L*s*random.uniform(.93,1.07),L*.72*s,pf,.22,.22+.1*ring,.0003)
        V=[];lathe_=Acc();lathe(lathe_,[(.0001,0),(.003,.001),(.0034,.004),(.001,.006)],14);Ce.add([o+a*x+c*z+d*y for x,y,z in lathe_.V],lathe_.F)
    for q,b in(((.105,.245,-.02),(.02,.16,0)),((-.11,.19,-.045),(-.03,.13,-.02))):
        P=stem((0,.03,0),q,b,.0026,.0009,20)
        for i in range(5,20):
            for sg in(-1,1): dd=nv(P[i]-P[i-1]);s=np.cross(dd,[0,1.,0])*sg;sheet(Lf,P[i],nv(dd*.6+s+np.array([0,.15,0])),(0,1,0),random.uniform(.016,.026),.009,lambda u:max(.08,math.sin(math.pi*min(1,.05+u*.92))),.12,-.15,.0003,6,4)
    for az in(200,250,310): a=math.radians(az);sheet(Lf,(.01*math.cos(a),.035,.01*math.sin(a)),(math.cos(a)*.45,1,math.sin(a)*.45),(-math.cos(a),0,-math.sin(a)),.15,.013,lambda u:max(.05,(1-u)**.6),.15,-.35,.0004,16,4)
    mesh('枝と茎',T.V,T.F,mat('stem',(.05,.06,.02),(.17,.15,.07),150,.8));mesh('花びら',Pt.V,Pt.F,mat('petal',(.62,.25,.33),(.85,.60,.64),70,.6,stretch=(1,1,1)));mesh('葉',Lf.V,Lf.F,mat('leaf',(.03,.10,.02),(.16,.28,.07),110,.5));mesh('花のしん',Ce.V,Ce.F,mat('cen',(.5,.3,.02),(.8,.6,.1),500));H0,size=.12,.28
# 机・壁・まわりの物
def quad(p,m): return mesh('',p,[(0,1,2,3)],m,False)
quad([(-.7,0,-.5),(-.7,0,.7),(.7,0,.7),(.7,0,-.5)],mat('wood',(.10,.05,.025),(.32,.18,.09),14,.5,stretch=(1,14,1)))
quad([(-2,-.7,-1.1),(2,-.7,-1.1),(2,2,-1.1),(-2,2,-1.1)],mat('wall',(.28,.26,.22),(.42,.4,.35),9,.9));quad([(-1.6,-.7,2.5),(-1.6,-.7,-1.2),(-1.6,2,-1.2),(-1.6,2,2.5)],mat('wall2',(.16,.2,.17),(.3,.33,.28),12,.9));quad([(-2.5,-.7,-2),(-2.5,-.7,3),(2.5,-.7,3),(2.5,-.7,-2)],mat('floor',(.1,.09,.07),(.25,.2,.15),12,.8))
for i in range(16):
    x=random.uniform(-1.3,1.3);z=random.choice([random.uniform(-1.05,-.75),random.uniform(1.0,1.8)]);w,h,d=random.uniform(.06,.25),random.uniform(.2,1.2),random.uniform(.06,.2);c=np.array([random.uniform(.03,.35) for _ in range(3)]);y=-.7
    V=[(x+a*w,y+b*h,z+e*d) for a in(0,1) for b in(0,1) for e in(0,1)];mesh('',V,[(0,1,3,2),(4,6,7,5),(0,4,5,1),(2,3,7,6),(0,2,6,4),(1,5,7,3)],mat('b%d'%i,tuple(c*.5),tuple(c*1.3),random.uniform(8,40)),False)
# 光：横の窓と弱い回り込み（影が濃い）／明るい場合は回り込みを強く
W=bpy.data.worlds.new('w');S.world=W;W.use_nodes=True;W.node_tree.nodes['Background'].inputs[1].default_value=.05 if light=='dim' else 1.0;W.node_tree.nodes['Background'].inputs[0].default_value=(.8,.9,1,1)
la=bpy.data.lights.new('win','AREA');la.energy=14 if light=='dim' else 8;la.shape='RECTANGLE';la.size=.5;la.size_y=.7;lo=bpy.data.objects.new('win',la);lo.location=B((1.25,.75,-.35));S.collection.objects.link(lo)
from mathutils import Vector,Matrix
lo.rotation_euler=(Vector(B((0,.1,0)))-lo.location).to_track_quat('-Z','Y').to_euler()
# 撮影位置：リンゴの実際の撮影の動き。物の高さの分だけ上げる
js=json.load(open('/home/claude/S5/Scan_20261227_173243/scan.json'));ph=js['photos'];sel=np.linspace(0,len(ph)-1,NV).astype(int);cam=bpy.data.cameras.new('c');co=bpy.data.objects.new('c',cam);S.collection.objects.link(co);S.camera=co
RW=int(os.environ.get('RW','1280'));RH=RW*9//16;fx=js['colorIntrinsics']['fx']*RW/1920;cam.sensor_width=36;cam.lens=fx*36/RW;cam.clip_start=.02;R_=S.render;R_.resolution_x,R_.resolution_y=RW,RH;R_.engine='CYCLES';S.cycles.samples=8;S.cycles.use_denoising=True;S.cycles.max_bounces=1;S.cycles.diffuse_bounces=1;S.cycles.use_adaptive_sampling=True;R_.use_persistent_data=True;R_.threads_mode='FIXED';R_.threads=int(os.environ.get('TH','2'));R_.image_settings.file_format='PNG';S.view_settings.view_transform='Standard';S.view_settings.exposure=.6 if light=='dim' else 0
np.savez(out+'/truth.npz',**{k+'|V':np.concatenate([a for a,_ in v]) for k,v in objs.items()},**{k+'|T':np.concatenate([np.array([(f[0],f[i],f[i+1]) for f in F for i in range(1,len(f)-1)])+o for (V,F),o in zip(v,np.cumsum([0]+[len(a) for a,_ in v[:-1]]))]) for k,v in objs.items()},H0=H0,size=size)
import cv2
c=[];rng=np.random.default_rng(3);dr=np.cumsum(rng.normal(0,1,(NV,6)),0);dr-=dr.mean(0);dr/=dr.std(0)
recs=[];true=[]
from numpy import array as ar
for i,k in enumerate(sel):
    R=ar(ph[k]['R']).reshape(3,3);t=ar(ph[k]['t'])*(.88 if kind=='bonsai' else 1.)+ar([0,H0-.045,0]);true.append((R,t))
    M=np.eye(4);A3=ar([[1,0,0],[0,0,-1],[0,1,0]]);M[:3,:3]=A3@R@np.diag([1,-1,-1]);M[:3,3]=A3@t;co.matrix_world=Matrix(M)
    f='photos/%04d.jpg'%i
    w=dr[i,:3]*math.radians(.35);dt=dr[i,3:]*.0025;K=ar([[0,-w[2],w[1]],[w[2],0,-w[0]],[-w[1],w[0],0]]);U,_,Vt=np.linalg.svd((np.eye(3)+K)@R);R2=U@Vt;t2=t+dt
    recs.append('    {"file": "%s", "timeNs": %d, "R": [%s], "t": [%s], "exposureS": 0.0333, "blurPx": 0.8, "focusD": 1.6, "segment": 0}'%(f,i*400000000,', '.join('%.7f'%x for x in R2.ravel()),', '.join('%.7f'%x for x in t2)))
    if test and i not in(0,NV//3,NV//2,NV*3//4): continue
    if not test and os.path.exists(out+'/'+f): continue
    R_.filepath='/tmp/%s_%s.png'%(kind,light);bpy.ops.render.render(write_still=True);im=cv2.imread(R_.filepath).astype(np.float32);im=cv2.GaussianBlur(im,(0,0),.6)
    s=(5.5 if light=='dim' else 2.);nz=cv2.GaussianBlur(np.random.normal(0,1,im.shape).astype(np.float32),(0,0),.6)*2.0;im=im+nz*s*np.sqrt(np.clip(im,8,255)/90);cv2.imwrite(out+'/'+f,np.clip(im,0,255).astype(np.uint8),[1,93])
np.savez(out+'/true_pose.npz',R=ar([a for a,_ in true]),t=ar([b for _,b in true]))
open(out+'/scan.json','w').write('{\n  "format": "myfilmcamera-scan-1",\n  "app": "syn",\n  "target": "OBJECT",\n  "box": {"center": [0.0, %.4f, 0.0], "size": %.3f},\n  "voxel": 0.003,\n  "colorIntrinsics": {"fx": %.4f, "fy": %.4f, "cx": %.1f, "cy": %.1f, "width": %d, "height": %d, "centerOffset": 0.0},\n  "photos": [\n%s\n  ]\n}\n'%(H0,size,fx,fx,RW/2-.5,RH/2-.5,RW,RH,',\n'.join(recs)))
print({k:sum(len(F) for _,F in v) for k,v in objs.items()})

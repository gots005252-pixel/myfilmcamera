# 盆栽・生け花の正解つき場面を作り、暗い場所の写真として描く： python3 scene.py <bonsai|ikebana> <出力> <枚数> <明るさ dim|bright> [試し描き]
import bpy,sys,math,random,json,re,os,numpy as np
from mathutils import Vector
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

from mathutils import noise as mn,Vector as VV
N3=lambda x,y,z:mn.noise(VV((x,y,z)))
def ridged(u,v,sd): # 樹皮の割れ目：縦長の板が並ぶ。0（溝の底）〜1（板の表）
    a=mn.voronoi(VV((u+.35*N3(u*.9,v*.5,sd),v+.35*N3(u*.7,v*.6,sd+7),sd)))[0];return min(1.,max(0.,(a[1]-a[0])/.32))
def smooth01(x): x=min(1.,max(0.,x));return x*x*(3-2*x)
def split(V,F,lab,names,mats): # 面ごとの種類で分けて置く
    V=np.array(V);F=np.array(F);lab=np.array(lab)
    for k,(n,m) in enumerate(zip(names,mats)):
        f=F[lab==k]
        if len(f)==0: continue
        u,inv=np.unique(f,return_inverse=True);mesh(n,V[u],[tuple(int(a) for a in q) for q in inv.reshape(f.shape)],m)
MB=lambda:mat('bark2',(.035,.022,.014),(.27,.19,.12),130,.95,stretch=(.35,1,1) if kind=='log' else (1,1,.35));MM=lambda:mat('moss2',(.018,.045,.008),(.16,.26,.045),330,.95);MH=lambda:mat('hollow',(.012,.007,.004),(.10,.06,.035),150,.95)
if kind=='log':
    Ln,R0,cy=.34,.066,.066;nu,nw=340,430;V=[];kindv=[];hol=[(-.075,math.radians(62),.020,.032),(.060,math.radians(118),.026,.036),(.115,math.radians(40),.012,.022),(-.02,math.radians(-15),.015,.026)]
    for i in range(nu+1):
        x=(i/nu-.5)*Ln
        for k in range(nw):
            t=2*math.pi*k/nw;c,sn=math.cos(t),math.sin(t);arc=t*R0;R=R0*(1+.07*N3(x*7,c*1.2,sn*1.2)+.03*N3(x*18,c*2.6,sn*2.6+5))
            p=ridged(x/.030,0+(math.atan2(sn,c)*R0)/.0115 if abs(t-math.pi)>.0 else 0,1.5);bk=.0055*p+.0011*N3(x*300,c*20,sn*20)+.0006*N3(x*700,c*46,sn*46);kd=0
            m=N3(x*14+3,c*1.6,sn*1.6+2)+.55*sn-.30;mo=smooth01(m/.22)
            if mo>0: bk=bk*(1-.75*mo)+mo*(.0045+.0030*N3(x*70,c*4.6,sn*4.6)+.0016*N3(x*210,c*14,sn*14)+.0008*N3(x*600,c*40,sn*40))
            if mo>.45: kd=1
            for hx,ht,hr,hd in hol:
                da=(t-ht+math.pi)%(2*math.pi)-math.pi;d=math.hypot((x-hx)/1.25,da*R0)*(1+.22*N3(math.atan2(da*R0,x-hx)*1.3,hx*50,3.));e=d/hr
                if e<1.0: w=smooth01((1-e)/.28);bk=bk*(1-w)-hd*w*(.82+.18*(1-e))+.002*w*N3(x*160,c*11,sn*11);kd=2 if e<.93 else kd
                elif e<1.55: bk+=.0050*math.sin(math.pi*(e-1)/.55)
            r=R+bk;V.append((x,cy+r*sn,r*c));kindv.append(kd)
    F=[];lab=[]
    for i in range(nu):
        for k in range(nw): q=(i*nw+k,i*nw+(k+1)%nw,(i+1)*nw+(k+1)%nw,(i+1)*nw+k);F.append(q);lab.append(max(kindv[a] for a in q) if 2 in [kindv[a] for a in q] else kindv[q[0]])
    split(V,F,lab,('樹皮','苔','ウロの中'),(MB(),MM(),MH()))
    for i,sg in((0,-1),(nu,1)):
        ring=[np.array(V[i*nw+k]) for k in range(nw)];c0=np.array([ring[0][0],cy,0.]);E=[];nr=24
        for a in range(nr+1):
            for k in range(0,nw,2): p=c0+(ring[k]-c0)*(a/nr);p[0]+=sg*(.0012*N3(p[1]*90,p[2]*90,1.)*(1-a/nr));E.append(p)
        nk=nw//2;G=[(a*nk+k,(a+1)*nk+k,(a+1)*nk+(k+1)%nk,a*nk+(k+1)%nk) for a in range(nr) for k in range(nk)];mesh('切り口',E,[g if sg<0 else g[::-1] for g in G],mat('cut%d'%i,(.20,.12,.06),(.50,.36,.21),120,.8))
    H0,size,camk=.07,.38,1.32
elif kind=='smooth': # 無地でなめらかな陶器の置物：箱・回転体・円柱のどれでもない曲面
    V,F=[],[];na,nb=160,90
    for j in range(nb+1):
        e=-math.pi/2+math.pi*j/nb
        for i in range(na):
            a=2*math.pi*i/na;d=np.array([math.cos(e)*math.cos(a),math.sin(e),math.cos(e)*math.sin(a)]);g=lambda q,k:math.exp(k*(float(d@nv(np.array(q,float)))-1))
            r=.060+.045*g((.7,.75,.1),7)+.040*g((-1,.15,.25),6)-.012*g((.1,.9,.6),5)+.016*g((.2,-.1,-1),4);p=d*r*np.array([1.05,1.,.8]);p[1]=.048+max(p[1],-.048);V.append(p)
    for j in range(nb):
        for i in range(na): F.append((j*na+i,(j+1)*na+i,(j+1)*na+(i+1)%na,j*na+(i+1)%na))
    mesh('置物',V,F,mat('glaze',(.33,.40,.42),(.40,.47,.48),22,.35));H0,size,camk=.07,.26,.88
elif kind=='mix': # 起伏 4 段 × 模様の有無 2。16 の区画（同じ条件が向かい合わせに 2 つ）
    from mathutils import noise as mn
    na,nb=704,220;AMP=(0,.15,.4,1.0);V=np.zeros((nb+1,na,3));rr=np.zeros((nb+1,na))
    for j in range(nb+1):
        e=math.radians(-20+108*j/nb)
        for i in range(na):
            a=2*math.pi*i/na;d=np.array([math.cos(e)*math.cos(a),math.sin(e),math.cos(e)*math.sin(a)]);p=d*.075;q=mn.fractal(Vector(p*230),1.,2.,3,noise_basis='PERLIN_ORIGINAL');rr[j,i]=q;V[j,i]=d
    rr/=rr.std();lbl=(np.arange(na)*16//na)
    for i in range(na):
        x=(i*16/na)%1;ed=min(1,min(x,1-x)/.06);rr[:,i]*=AMP[(lbl[i]%8)//2]*1e-3*ed
    P=V*(.075+rr)[...,None];P[...,1]+=.026
    for c in range(8):
        F=[(j*na+i,(j+1)*na+i,(j+1)*na+(i+1)%na,j*na+(i+1)%na) for j in range(nb) for i in range(na) if lbl[i]%8==c]
        mesh('%s%s'%(('無','模')[c%2],AMP[c//2]),P.reshape(-1,3),F,mat('a%d'%c,(.45,.44,.42),(.45,.44,.42),20,.6) if c%2==0 else mat('b%d'%c,(.10,.13,.20),(.70,.62,.45),130,.6))
    H0,size,camk=.055,.22,.80
elif kind=='pine':
    A=Acc();lathe(A,[(.055,0),(.062,.012),(.07,.045),(.074,.048),(.074,.052),(.066,.052),(.064,.042)],64,1.15,.8,5);mesh('鉢',A.V,A.F,mat('pot',(.10,.045,.03),(.22,.11,.075),60,.45),False)
    G=Acc();n=110;g=np.linspace(-1,1,n);Vg=[(.073*x,.044+.012*(1-x*x)*(1-z*z)+.0020*N3(x*9,z*7,2)+.0010*N3(x*30,z*22,4),.050*z) for x in g for z in g];G.add(Vg,[(i*n+j,i*n+j+1,(i+1)*n+j+1,(i+1)*n+j) for i in range(n-1) for j in range(n-1)]);mesh('こけ',G.V,G.F,MM())
    P=[np.array(p) for p in((-.012,.046,0),(.010,.072,.006),(.034,.096,-.002),(.036,.122,-.012),(.012,.145,-.010),(-.014,.166,.004),(-.012,.190,.012),(.004,.214,.006))]
    def cat(P,m): # なめらかな曲線
        P=[2*P[0]-P[1]]+P+[2*P[-1]-P[-2]];o=[]
        for i in range(1,len(P)-2):
            for k in range(m): t=k/m;o.append(.5*(2*P[i]+(P[i+1]-P[i-1])*t+(2*P[i-1]-5*P[i]+4*P[i+1]-P[i+2])*t*t+(3*P[i]-P[i-1]-3*P[i+1]+P[i+2])*t**3))
        return o+[P[-2]]
    Q=cat(P,26);nq=len(Q);rad=[.0165*(1-.80*(i/nq)**.8)+.009*math.exp(-i/9) for i in range(nq)];nw=88;V=[];kv=[]
    for i,p in enumerate(Q):
        d=Q[min(i+1,nq-1)]-Q[max(i-1,0)];a,b,_=frame(d,(0,0,1));L=i*.0011
        for k in range(nw):
            t=2*math.pi*k/nw;c,sn=math.cos(t),math.sin(t);r=rad[i];pl=ridged(L/.0085,t*max(r,.006)/.0058,4.);amp=min(1.,r/.012);fl=1+.16*N3(c*1.3,sn*1.3,L*22)+(.22*math.sin(5*t+1)*math.exp(-i/7));bk=amp*(.0030*pl+.0008*N3(c*9,sn*9,L*260));kd=0;w=a*c+b*sn
            u=np.array([-.75,.35,.55]);de=np.linalg.norm(p+w*r-(np.array(Q[44])+u/np.linalg.norm(u)*rad[44]))/.0085   # 幹のウロ
            if de<1: q_=smooth01((1-de)/.35);bk=bk*(1-q_)-.0065*q_;kd=1
            mo=smooth01((N3(c*1.5+4,sn*1.5,L*30)+.55-L*9)/.2)
            if mo>0 and kd==0: bk=bk*(1-.7*mo)+mo*(.0022+.0011*N3(c*8,sn*8,L*300));kd=2 if mo>.5 else 0
            V.append(p+w*(r*fl+bk));kv.append(kd)
    F=[];lab=[]
    for i in range(nq-1):
        for k in range(nw): q=(i*nw+k,i*nw+(k+1)%nw,(i+1)*nw+(k+1)%nw,(i+1)*nw+k);F.append(q);lab.append(kv[q[0]])
    split(V,F,lab,('幹','ウロの中','幹の苔'),(MB(),MH(),MM()));T=Acc();Nd=Acc();tufts=[]
    def needle(o,d,L,w): a,b,d=frame(d);bd=np.array([0,-.10*L,0]);m=o+d*L*.55;e=o+d*L+bd;Nd.add([o+a*w,o-a*w*.5+b*w*.87,o-a*w*.5-b*w*.87,m+a*w,m-a*w*.5+b*w*.87,m-a*w*.5-b*w*.87,e],[(0,1,4,3),(1,2,5,4),(2,0,3,5),(3,4,6),(4,5,6),(5,3,6)])
    def branch(p,d,L,r,lv):
        pts=[p];d=nv(d);n=8
        for i in range(n): d=nv(d+np.random.normal(0,.17,3)*np.array([1,.5,1])+np.array([0,-.02+.012*i,0]));pts.append(pts[-1]+d*L/n)
        tube(T,pts,np.linspace(r,r*.4,n+1),9,.10)
        if lv==0: tufts.extend([(pts[k],d) for k in(4,6,8)]);return
        for i in range(2,n+1):
            for sg in(-1,1):
                if random.random()<.85: s=np.cross(d,[0,1.,0])*sg;branch(pts[i],nv(d*.55+s*random.uniform(.6,1.1)+np.array([0,random.uniform(.0,.25),0])),L*random.uniform(.28,.42),r*.42,lv-1)
    for i,(k,az,L) in enumerate([(58,25,.070),(78,195,.078),(100,290,.052),(112,80,.050),(130,215,.052),(146,20,.045),(160,130,.040),(176,250,.032)]): a=math.radians(az);branch(np.array(Q[k]),np.array([math.cos(a),.06,math.sin(a)]),L,.0042-.0003*i,1)
    tufts.append((np.array(Q[-1]),np.array([0,1.,0])))
    for p,d in tufts:
        for _ in range(34): v=nv(d*.35+np.array([random.gauss(0,.62),.75+random.gauss(0,.35),random.gauss(0,.62)]));needle(np.array(p)+np.random.normal(0,.0012,3),v,random.uniform(.013,.020),.00042)
    print('松葉',len(tufts)*34);mesh('枝',T.V,T.F,mat('br',(.05,.032,.02),(.22,.15,.10),160,.9));mesh('松葉',Nd.V,Nd.F,mat('nd',(.018,.07,.018),(.13,.25,.06),60,.5),False);H0,size,camk=.125,.27,.88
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
fx=js['colorIntrinsics']['fx']*1280/1920;cam.sensor_width=36;cam.lens=fx*36/1280;cam.clip_start=.02;R_=S.render;R_.resolution_x,R_.resolution_y=1280,720;R_.engine='CYCLES';S.cycles.samples=8;S.cycles.use_denoising=True;S.cycles.max_bounces=1;S.cycles.diffuse_bounces=1;S.cycles.use_adaptive_sampling=True;R_.use_persistent_data=True;R_.threads_mode='FIXED';R_.threads=int(os.environ.get('TH','2'));R_.image_settings.file_format='PNG';S.view_settings.view_transform='Standard';S.view_settings.exposure=.6 if light=='dim' else 0
np.savez(out+'/truth.npz',**{k+'|V':np.concatenate([a for a,_ in v]) for k,v in objs.items()},**{k+'|T':np.concatenate([np.array([(f[0],f[i],f[i+1]) for f in F for i in range(1,len(f)-1)])+o for (V,F),o in zip(v,np.cumsum([0]+[len(a) for a,_ in v[:-1]]))]) for k,v in objs.items()},H0=H0,size=size)
import cv2
c=[];rng=np.random.default_rng(3);dr=np.cumsum(rng.normal(0,1,(NV,6)),0);dr-=dr.mean(0);dr/=dr.std(0)
recs=[];true=[]
from numpy import array as ar
for i,k in enumerate(sel):
    R=ar(ph[k]['R']).reshape(3,3);t=ar(ph[k]['t'])*camk+ar([0,H0-.045,0]);true.append((R,t))
    M=np.eye(4);A3=ar([[1,0,0],[0,0,-1],[0,1,0]]);M[:3,:3]=A3@R@np.diag([1,-1,-1]);M[:3,3]=A3@t;co.matrix_world=Matrix(M)
    f='photos/%04d.jpg'%i
    w=dr[i,:3]*math.radians(.35);dt=dr[i,3:]*.0025;K=ar([[0,-w[2],w[1]],[w[2],0,-w[0]],[-w[1],w[0],0]]);U,_,Vt=np.linalg.svd((np.eye(3)+K)@R);R2=U@Vt;t2=t+dt
    recs.append('    {"file": "%s", "timeNs": %d, "R": [%s], "t": [%s], "exposureS": 0.0333, "blurPx": 0.8, "focusD": 1.6, "segment": 0}'%(f,i*400000000,', '.join('%.7f'%x for x in R2.ravel()),', '.join('%.7f'%x for x in t2)))
    if test and i not in(0,NV//3,NV//2,NV*3//4): continue
    if not test and os.path.exists(out+'/'+f): continue
    R_.filepath='/tmp/%s_%s.png'%(kind,light);bpy.ops.render.render(write_still=True);im=cv2.imread(R_.filepath).astype(np.float32);im=cv2.GaussianBlur(im,(0,0),.6)
    s=(5.5 if light=='dim' else 2.);nz=cv2.GaussianBlur(np.random.normal(0,1,im.shape).astype(np.float32),(0,0),.6)*2.0;im=im+nz*s*np.sqrt(np.clip(im,8,255)/90);cv2.imwrite(out+'/'+f,np.clip(im,0,255).astype(np.uint8),[1,93])
np.savez(out+'/true_pose.npz',R=ar([a for a,_ in true]),t=ar([b for _,b in true]))
open(out+'/scan.json','w').write('{\n  "format": "myfilmcamera-scan-1",\n  "app": "syn",\n  "target": "OBJECT",\n  "box": {"center": [0.0, %.4f, 0.0], "size": %.3f},\n  "voxel": 0.003,\n  "colorIntrinsics": {"fx": %.4f, "fy": %.4f, "cx": 639.5, "cy": 359.5, "width": 1280, "height": 720, "centerOffset": 0.0},\n  "photos": [\n%s\n  ]\n}\n'%(H0,size,fx,fx,',\n'.join(recs)))
print({k:sum(len(F) for _,F in v) for k,v in objs.items()})

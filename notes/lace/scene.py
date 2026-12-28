# レースのカーテン・窓・晴れた外景： python3 scene.py <枚数> [試し]
import bpy,sys,math,random,numpy as np,cv2,os
NV=int(sys.argv[1]);test=len(sys.argv)>2;os.chdir('/home/claude/lace');random.seed(2);rng=np.random.default_rng(2)
# レースの濃さ（0=穴、1=糸）。0.5mm/画素。4mm の網（糸 1mm）＋花柄＋すその波
PX=.0005;LW,LH=1.7,1.5;w,h=int(LW/PX),int(LH/PX);y,x=np.mgrid[0:h,0:w]*PX;u,v=(x+y)/2**.5,(x-y)/2**.5;net=np.maximum((np.abs((u/.004)%1-.5)>.375),(np.abs((v/.004)%1-.5)>.375))*.8
P=.18;mot=np.zeros((h,w),np.float32);cell=int(P/PX);c=np.zeros((cell*2,cell),np.float32);yy,xx=np.mgrid[0:cell*2,0:cell]*PX
def flower(cx,cy,r,n,ph):
    global c
    for ox in(-P,0,P):
        for oy in(-2*P,0,2*P):
            dx,dy=xx-cx-ox,yy-cy-oy;R=np.hypot(dx,dy);t=np.arctan2(dy,dx)+ph;b=r*(.62+.38*np.cos(n*t));c=np.maximum(c,(R<b)*(.95-.35*((R<b*.75)&(R>b*.55))));c=np.where(R<r*.13,.2,c)
def leaf(cx,cy,L,a):
    global c
    for ox in(-P,0,P):
        for oy in(-2*P,0,2*P):
            dx,dy=xx-cx-ox,yy-cy-oy;s=dx*math.cos(a)+dy*math.sin(a);q=-dx*math.sin(a)+dy*math.cos(a);k=(s>0)&(s<L)&(np.abs(q)<.3*L*np.sin(np.pi*np.clip(s/L,0,1))**.8);c=np.maximum(c,k*np.where(np.abs(q)<.0012,.3,.9))
for cx,cy,r,n,ph in((.05,.06,.034,5,.2),(.13,.15,.026,6,.5),(.05,.24,.03,8,0),(.135,.32,.036,5,1.)): flower(cx,cy,r,n,ph)
for cx,cy,L,a in((.05,.06,.07,.9),(.13,.15,.06,2.3),(.05,.24,.065,.5),(.135,.32,.07,3.6),(.09,.10,.045,-.6),(.09,.28,.05,2.7)): leaf(cx,cy,L,a)
mot=np.tile(c,(h//(cell*2)+1,w//cell+1))[:h,:w];a=np.maximum(net,mot);np.save('gt/lace.npy',a[::2,::2].astype(np.float32));t=np.zeros((h,w,4),np.uint8);t[...,:3]=255;t[...,3]=255;t[...,0]=t[...,1]=t[...,2]=(a*255).astype(np.uint8);cv2.imwrite('gt/lace.png',t[...,:3])
bpy.ops.wm.read_factory_settings(use_empty=True);S=bpy.context.scene;col=S.collection
def B(p): return (p[0],-p[2],p[1])          # 世界：x 右、y 上、z 手前（部屋の側）
def mat(n,f):
    m=bpy.data.materials.new(n);m.use_nodes=True;f(m.node_tree.nodes,m.node_tree.links);return m
def noise(c1,c2,sc,rough=.8):
    def f(N,L):
        b=N['Principled BSDF'];n=N.new('ShaderNodeTexNoise');n.inputs['Scale'].default_value=sc;n.inputs['Detail'].default_value=8;r=N.new('ShaderNodeValToRGB');r.color_ramp.elements[0].position=.36;r.color_ramp.elements[1].position=.64;r.color_ramp.elements[0].color=(*c1,1);r.color_ramp.elements[1].color=(*c2,1);tc=N.new('ShaderNodeTexCoord');L.new(tc.outputs['Object'],n.inputs['Vector']);L.new(n.outputs[0],r.inputs[0]);L.new(r.outputs[0],b.inputs['Base Color']);b.inputs['Roughness'].default_value=rough
    return f
def obj(V,F,m,uv=None,sm=False):
    me=bpy.data.meshes.new('o');me.from_pydata([B(p) for p in V],[],F);me.materials.append(m)
    if uv is not None: l=me.uv_layers.new();[setattr(l.data[i],'uv',uv[me.loops[i].vertex_index]) for i in range(len(me.loops))]
    if sm: me.polygons.foreach_set('use_smooth',[True]*len(me.polygons))
    me.update();o=bpy.data.objects.new('o',me);col.objects.link(o);return o
def box(x0,x1,y0,y1,z0,z1,m): V=[(a,b,c) for a in(x0,x1) for b in(y0,y1) for c in(z0,z1)];return obj(V,[(0,1,3,2),(4,6,7,5),(0,4,5,1),(2,3,7,6),(0,2,6,4),(1,5,7,3)],m)
# 外：地面・生け垣・家・木・丘
G=[];gr=mat('grass',noise((.05,.12,.02),(.16,.26,.06),1.5));obj([(-80,-1.6,-.4),(80,-1.6,-.4),(80,-1.6,-120),(-80,-1.6,-120)],[(0,1,2,3)],gr)
wh=mat('wall',noise((.62,.58,.5),(.75,.72,.64),3));rf=mat('roof',noise((.22,.06,.04),(.36,.12,.07),6));wd=mat('win',noise((.03,.05,.08),(.09,.13,.18),2));br=mat('brick',noise((.28,.13,.08),(.42,.22,.14),9));fe=mat('fence',noise((.25,.16,.09),(.4,.27,.16),12))
def house(x,z,w_,h_,d,m): 
    box(x,x+w_,-1.6,-1.6+h_,z-d,z,m);y=-1.6+h_;obj([(x-.3,y,z+.3),(x+w_+.3,y,z+.3),(x+w_+.3,y,z-d-.3),(x-.3,y,z-d-.3),(x-.3+w_*.2,y+1.6,z-d/2),(x+w_*.8+.3,y+1.6,z-d/2)],[(0,1,5,4),(2,3,4,5),(1,2,5),(3,0,4)],rf)
    for i in range(3):
        for j in range(2): xx_=x+w_*(.12+.3*i);yy_=-1.6+h_*(.14+.45*j);box(xx_,xx_+w_*.17,yy_,yy_+h_*.24,z-.05,z+.03,wd)
house(-4.2,-11,4.6,4.4,5,wh);house(2.4,-15,5,4.8,5,br);house(-14,-24,7,5,6,br);house(9,-28,7,5,6,wh)
for i in range(26): xx_=-6.5+i*.5;box(xx_,xx_+.36,-1.6,-.55+.06*random.random(),-5.05,-5,fe)
lf=mat('leafs',noise((.02,.07,.01),(.14,.26,.05),5));tk=mat('trunk',noise((.08,.05,.03),(.2,.13,.08),8))
for x_,z_,s in((-2.1,-7,1.),(1.7,-8.5,1.3),(4.4,-7.5,1.1),(-6.5,-14,1.8),(.6,-20,2.2),(6.8,-19,2.)):
    box(x_-.09*s,x_+.09*s,-1.6,.1*s,z_-.09*s,z_+.09*s,tk)
    for k in range(9):
        bpy.ops.mesh.primitive_ico_sphere_add(subdivisions=4,radius=random.uniform(.35,.62)*s,location=B((x_+random.gauss(0,.42)*s,.55*s+random.gauss(0,.35)*s,z_+random.gauss(0,.4)*s)));o=bpy.context.object;o.data.materials.append(lf);tx=bpy.data.textures.new('t','CLOUDS');tx.noise_scale=.16*s;d=o.modifiers.new('d','DISPLACE');d.texture=tx;d.strength=.3*s
hl=mat('hill',noise((.10,.17,.13),(.2,.28,.2),.12));V=[];F=[];n=60
for i in range(n): xx_=-140+280*i/(n-1);yy_=9+7*math.sin(i*.33)+4*math.sin(i*.9+1);V+=[(xx_,-1.6,-110),(xx_,yy_,-110)]
obj(V,[(2*i,2*i+2,2*i+3,2*i+1) for i in range(n-1)],hl)
W=bpy.data.worlds.new('w');S.world=W;W.use_nodes=True;N,L=W.node_tree.nodes,W.node_tree.links;bg=N['Background'];tc=N.new('ShaderNodeTexCoord');mp=N.new('ShaderNodeMapping');mp.inputs['Scale'].default_value=(1,1,3.5);nn=N.new('ShaderNodeTexNoise');nn.inputs['Scale'].default_value=2.6;nn.inputs['Detail'].default_value=9;r=N.new('ShaderNodeValToRGB');r.color_ramp.elements[0].position=.48;r.color_ramp.elements[1].position=.66;r.color_ramp.elements[0].color=(.22,.42,.85,1);r.color_ramp.elements[1].color=(.95,.96,1,1);L.new(tc.outputs['Generated'],mp.inputs[0]);L.new(mp.outputs[0],nn.inputs['Vector']);L.new(nn.outputs[0],r.inputs[0]);L.new(r.outputs[0],bg.inputs[0]);bg.inputs[1].default_value=.75
su=bpy.data.lights.new('sun','SUN');su.energy=3.;su.angle=.01;so=bpy.data.objects.new('sun',su);so.rotation_euler=(math.radians(42),math.radians(24),0);col.objects.link(so)
al=bpy.data.lights.new('sk','AREA');al.energy=95;al.shape='RECTANGLE';al.size=2.2;al.size_y=1.2;ao=bpy.data.objects.new('sk',al);ao.location=B((.5,1.5,-1.7));col.objects.link(ao);ao.visible_camera=False;ao.visible_glossy=False;ao.visible_transmission=False
from mathutils import Vector
ao.rotation_euler=(Vector(B((0,0,0)))-ao.location).to_track_quat('-Z','Y').to_euler()
# 部屋：壁に窓の穴、棚などの家具、窓枠、ガラス
rm=mat('room',noise((.5,.46,.4),(.62,.58,.5),4));fr=mat('frame',noise((.55,.55,.54),(.66,.66,.65),20,.4));X0,X1,Y0,Y1=-.8,.8,-.6,.6;ZW=-.12
box(-3,X0,-1.6,1.5,ZW-.12,ZW,rm);box(X1,3,-1.6,1.5,ZW-.12,ZW,rm);box(X0,X1,-1.6,Y0,ZW-.12,ZW,rm);box(X0,X1,Y1,1.5,ZW-.12,ZW,rm);box(-3,3,-1.6,1.5,4,4.1,rm);box(-3.1,-3,-1.6,1.5,ZW,4,rm);box(3,3.1,-1.6,1.5,ZW,4,rm);box(-3,3,1.5,1.6,ZW-.1,4,rm);box(-3,3,-1.7,-1.6,ZW-.1,4,fe)
for k in range(12): x_=random.uniform(-2.6,2.4);c_=[random.random()*.7+.1 for _ in range(3)];box(x_,x_+.35,-1.6,random.uniform(-.6,1.1),3.2,3.6,mat('f%d'%k,noise(tuple(q*.6 for q in c_),tuple(c_),7)))
T=.045
for q in((X0,X0+T,Y0,Y1),(X1-T,X1,Y0,Y1),(X0,X1,Y0,Y0+T),(X0,X1,Y1-T,Y1),(-.03,.03,Y0,Y1),(X0,X1,.12,.155)): box(*q,ZW-.07,ZW-.03,fr)
def glass(N,L):
    b=N['Principled BSDF'];o=N['Material Output'];g=N.new('ShaderNodeBsdfGlossy');g.inputs['Roughness'].default_value=0;t=N.new('ShaderNodeBsdfTransparent');t.inputs[0].default_value=(.95,.97,.96,1);f=N.new('ShaderNodeFresnel');f.inputs[0].default_value=1.5;m=N.new('ShaderNodeMixShader');L.new(f.outputs[0],m.inputs[0]);L.new(t.outputs[0],m.inputs[1]);L.new(g.outputs[0],m.inputs[2]);L.new(m.outputs[0],o.inputs[0])
gl=obj([(X0,Y0,ZW-.05),(X1,Y0,ZW-.05),(X1,Y1,ZW-.05),(X0,Y1,ZW-.05)],[(0,1,2,3)],mat('glass',glass))
# カーテン：ひだ ±2cm。右端は少し開いている（x>0.5 はレース無し）
im=bpy.data.images.load('/home/claude/lace/gt/lace.png');im.colorspace_settings.name='Non-Color'
def lace(kind):
    def f(N,L):
        o=N['Material Output'];tx=N.new('ShaderNodeTexImage');tx.image=im;tx.interpolation='Linear';t=N.new('ShaderNodeBsdfTransparent');m=N.new('ShaderNodeMixShader');L.new(tx.outputs[0],m.inputs[0]);L.new(t.outputs[0],m.inputs[1])
        if kind=='real': d=N.new('ShaderNodeBsdfDiffuse');d.inputs[0].default_value=(.82,.8,.76,1);k=N.new('ShaderNodeBsdfTranslucent');k.inputs[0].default_value=(.93,.92,.89,1);q=N.new('ShaderNodeMixShader');q.inputs[0].default_value=.62;L.new(d.outputs[0],q.inputs[1]);L.new(k.outputs[0],q.inputs[2]);L.new(q.outputs[0],m.inputs[2])
        else: e=N.new('ShaderNodeEmission');e.inputs[0].default_value=(0,0,0,1);L.new(e.outputs[0],m.inputs[2])
        L.new(m.outputs[0],o.inputs[0])
    return f
nx,ny=420,30;XA,XB=-1.0,.5;fz=lambda x,y:.018*math.sin(2*math.pi*x/.17+.5*y)+.007*math.sin(2*math.pi*x/.071+1.3*y+1);V=[];uv=[];s=0;px_=None
for i in range(nx+1):
    x_=XA+(XB-XA)*i/nx;z_=fz(x_,0);s=0 if px_ is None else s+math.hypot(x_-px_[0],z_-px_[1]);px_=(x_,z_)
    for j in range(ny+1): y_=-.72+1.44*j/ny;V.append((x_,y_,fz(x_,y_)));uv.append((s/LW,(y_+.75)/LH))
cu=obj(V,[(i*(ny+1)+j,(i+1)*(ny+1)+j,(i+1)*(ny+1)+j+1,i*(ny+1)+j+1) for i in range(nx) for j in range(ny)],mat('lace',lace('real')),uv,True);blk=mat('laceT',lace('T'));real=cu.data.materials[0]
# 撮影：手持ちで窓から約 1m、左右に動きながら 2 段
cam=bpy.data.cameras.new('c');co=bpy.data.objects.new('c',cam);col.objects.link(co);S.camera=co;R_=S.render;R_.resolution_x,R_.resolution_y=1280,960;f=1000.;cam.sensor_width=36;cam.lens=f*36/1280;cam.clip_start=.02;cam.clip_end=400;R_.engine='CYCLES';S.cycles.samples=8;S.cycles.use_denoising=False;S.cycles.max_bounces=3;S.cycles.transparent_max_bounces=12;S.cycles.diffuse_bounces=1;S.cycles.use_adaptive_sampling=True;R_.use_persistent_data=True;S.view_settings.view_transform='Raw';R_.image_settings.file_format='OPEN_EXR';R_.image_settings.color_depth='16';R_.threads_mode='FIXED';R_.threads=2;os.environ['OPENCV_IO_ENABLE_OPENEXR']='1'
RR=[];tt=[];A3=np.array([[1,0,0],[0,0,-1],[0,1,0]])
for i in range(NV):
    a=i/(NV-1);row=i%2;C=np.array([-.05+.42*math.sin(2*math.pi*a*1.0)+rng.normal(0,.012),.02+(.16 if row else -.14)*math.cos(2*math.pi*a*.5)+rng.normal(0,.012),1.02+.10*math.cos(2*math.pi*a*2)+rng.normal(0,.012)]);tg=np.array([-.05+.12*math.sin(2*math.pi*a),.02,-.3]);z=(tg-C)/np.linalg.norm(tg-C);xr=np.cross(z,[0,1.,0]);xr/=np.linalg.norm(xr);ro=rng.normal(0,.02);yd=np.cross(z,xr);R=np.stack([xr*math.cos(ro)+yd*math.sin(ro),yd*math.cos(ro)-xr*math.sin(ro),z],1);RR.append(R);tt.append(C)
np.savez('in/pose.npz',R=np.array(RR),t=np.array(tt),f=f)
from mathutils import Matrix
def rend(i,p): 
    M=np.eye(4);M[:3,:3]=A3@RR[i]@np.diag([1,-1,-1]);M[:3,3]=A3@tt[i];co.matrix_world=Matrix(M);S.view_settings.exposure=0;R_.filepath=p;bpy.ops.render.render(write_still=True)
ev=[NV//2,NV//4,3]
for i in ([ev[0]] if test else range(NV)):
    if not os.path.exists('in/%02d.exr'%i): rend(i,'/home/claude/lace/in/%02d.exr'%i)
S.cycles.samples=48
for i in ev[:1] if test else ev[:2]:   # 正解：レース無し／レースもガラスも無し／透過率（糸を黒くして差から求める）
    if os.path.exists('gt/TB_%02d.exr'%i): continue
    cu.hide_render=True;rend(i,'/home/claude/lace/gt/B_%02d.exr'%i);gl.hide_render=True;rend(i,'/home/claude/lace/gt/O_%02d.exr'%i);gl.hide_render=False;cu.hide_render=False;cu.data.materials[0]=blk;rend(i,'/home/claude/lace/gt/TB_%02d.exr'%i);cu.data.materials[0]=real
np.save('gt/ev.npy',ev)

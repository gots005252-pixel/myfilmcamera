# 反射の研究用：黒い半つやの箱・金属の手すり・絵柄つきの陶器のマグ。面の色(拡散)と反射(光沢)を別々に書き出す
import bpy,sys,math,random,numpy as np,os
NV=int(sys.argv[1]);test=len(sys.argv)>2;os.chdir('/home/claude/bar');rng=np.random.default_rng(1);random.seed(1)
bpy.ops.wm.read_factory_settings(use_empty=True);S=bpy.context.scene;col=S.collection
def B(p): return (p[0],-p[2],p[1])
def mat(n,fn):
    m=bpy.data.materials.new(n);m.use_nodes=True;fn(m.node_tree.nodes,m.node_tree.links,m.node_tree.nodes['Principled BSDF']);return m
def noise(c1,c2,sc,rough,st=(1,1,1),metal=0,ior=1.5):
    def f(N,L,b):
        n=N.new('ShaderNodeTexNoise');n.inputs['Scale'].default_value=sc;n.inputs['Detail'].default_value=7;r=N.new('ShaderNodeValToRGB');r.color_ramp.elements[0].position=.36;r.color_ramp.elements[1].position=.64;r.color_ramp.elements[0].color=(*c1,1);r.color_ramp.elements[1].color=(*c2,1);t=N.new('ShaderNodeTexCoord');mp=N.new('ShaderNodeMapping');mp.inputs['Scale'].default_value=st;L.new(t.outputs['Object'],mp.inputs[0]);L.new(mp.outputs[0],n.inputs['Vector']);L.new(n.outputs[0],r.inputs[0]);L.new(r.outputs[0],b.inputs['Base Color']);b.inputs['Roughness'].default_value=rough;b.inputs['Metallic'].default_value=metal;b.inputs['IOR'].default_value=ior
    return f
def obj(V,F,m,idx=0,sm=False,uv=None):
    me=bpy.data.meshes.new('o');me.from_pydata([B(p) for p in V],[],F);me.materials.append(m)
    if uv is not None: l=me.uv_layers.new();[setattr(l.data[i],'uv',uv[me.loops[i].vertex_index]) for i in range(len(me.loops))]
    me.update();bpy.context.view_layer.objects.active=None
    if sm: me.polygons.foreach_set('use_smooth',[True]*len(me.polygons))
    o=bpy.data.objects.new('o',me);col.objects.link(o);o.pass_index=idx;return o
def box(c,s,m,idx=0,bev=0): 
    x,y,z=c;a,b,d=s[0]/2,s[1]/2,s[2]/2;V=[(x+i*a,y+j*b,z+k*d) for i in(-1,1) for j in(-1,1) for k in(-1,1)];o=obj(V,[(0,1,3,2),(4,6,7,5),(0,4,5,1),(2,3,7,6),(0,2,6,4),(1,5,7,3)],m,idx)
    if bev: q=o.modifiers.new('b','BEVEL');q.width=bev;q.segments=4
    return o

def shape(m,R): # 断面の頂点（角は半径1.5mmで丸める）と、なめらかな法線の指定
    if m==0: return [(R*math.cos(2*math.pi*k/96),R*math.sin(2*math.pi*k/96)) for k in range(96)]
    if m==1: return [(1.18*R*math.cos(2*math.pi*k/96),.7*1.18*R*math.sin(2*math.pi*k/96)) for k in range(96)]
    A=R/math.sqrt(m*math.sin(2*math.pi/m)/(2*math.pi));q=.0015;c=A-q/math.cos(math.pi/m);v=[]
    for k in range(m):
        a=2*math.pi*k/m
        for t in np.linspace(-math.pi/m,math.pi/m,7): v.append((c*math.cos(a)+q*math.cos(a+t),c*math.sin(a)+q*math.sin(a+t)))
    return v
BAR=[]
for k,m in enumerate((0,8,6,4,1)):
    y=.06+.012*k;z=-.17+.085*k;an=math.radians([12,-9,5,-14,8][k]);d=np.array([math.cos(an),.06*(-1)**k,math.sin(an)]);d/=np.linalg.norm(d);e=np.cross(d,[0,1.,0]);e/=np.linalg.norm(e);g=np.cross(d,e);ph=[0,.13,.31,.42,.6][k];c=np.array([0,y,z]);P=shape(m,.0165);n=len(P);V=[c+s*d+(x*math.cos(ph)-w*math.sin(ph))*e+(x*math.sin(ph)+w*math.cos(ph))*g for s in np.linspace(-.1,.1,13) for x,w in P]
    st=mat('s%d'%k,noise((.42,.42,.43),(.60,.60,.60),180,.30,(1,1,1),1.));o=obj(V,[(i*n+j,i*n+(j+1)%n,(i+1)*n+(j+1)%n,(i+1)*n+j) for i in range(12) for j in range(n)]+[tuple(range(n)),tuple(range(12*n,13*n))],st,k+1,m<2);BAR.append([m,*c,*d,*e,*g,ph])
    if m>1:
        for f in o.data.polygons: f.use_smooth=False
np.save('/home/claude/bar/bar.npy',np.array(BAR))
obj([(-.6,0,-.5),(-.6,0,.5),(.6,0,.5),(.6,0,-.5)],[(0,1,2,3)],mat('wood',noise((.20,.10,.04),(.42,.24,.11),14,.6,(1,12,1))),6)
wl=mat('w1',noise((.45,.42,.36),(.6,.57,.5),3,.9));g2=mat('w2',noise((.08,.22,.14),(.14,.32,.2),3,.9));r3=mat('w3',noise((.35,.12,.08),(.5,.2,.12),3,.9))
for q,m in((((-2,-1,-1.8),(2,-1,-1.8),(2,1.6,-1.8),(-2,1.6,-1.8)),wl),(((-2,-1,1.8),(2,-1,1.8),(2,1.6,1.8),(-2,1.6,1.8)),g2),(((-2,-1,-1.8),(-2,-1,1.8),(-2,1.6,1.8),(-2,1.6,-1.8)),r3),(((2,-1,-1.8),(2,-1,1.8),(2,1.6,1.8),(2,1.6,-1.8)),wl),(((-2,1.6,-1.8),(2,1.6,-1.8),(2,1.6,1.8),(-2,1.6,1.8)),wl),(((-2,-1,-1.8),(2,-1,-1.8),(2,-1,1.8),(-2,-1,1.8)),wl)): obj(q,[(0,1,2,3)],m)
from mathutils import Vector,Matrix
def area(p,tg,sx,sy,e,c): l=bpy.data.lights.new('a','AREA');l.shape='RECTANGLE';l.size=sx;l.size_y=sy;l.energy=e;l.color=c;o=bpy.data.objects.new('a',l);o.location=B(p);o.rotation_euler=(Vector(B(tg))-o.location).to_track_quat('-Z','Y').to_euler();col.objects.link(o)
area((.35,1.5,-.2),(.3,0,-.2),1.1,.16,22,(1,.97,.9));area((-1.95,.5,.3),(0,0,0),.9,.9,26,(.72,.85,1));area((.9,1.0,1.2),(0,0,0),.12,.12,9,(1,.72,.42))
W=bpy.data.worlds.new('w');S.world=W;W.use_nodes=True;W.node_tree.nodes['Background'].inputs[1].default_value=0
cam=bpy.data.cameras.new('c');co=bpy.data.objects.new('c',cam);col.objects.link(co);S.camera=co;R_=S.render;R_.resolution_x,R_.resolution_y=960,540;f=690.;cam.sensor_width=36;cam.lens=f*36/960;cam.clip_start=.02;R_.engine='CYCLES';S.cycles.samples=12;S.cycles.use_denoising=False;S.cycles.max_bounces=4;S.cycles.diffuse_bounces=2;S.cycles.glossy_bounces=2;S.cycles.use_adaptive_sampling=False;S.cycles.sample_clamp_indirect=3;R_.use_persistent_data=True;S.view_settings.view_transform='Raw';R_.threads_mode='FIXED';R_.threads=2
vl=bpy.context.view_layer
for p in('diffuse_direct','diffuse_indirect','diffuse_color','glossy_direct','glossy_indirect','glossy_color','position','normal','object_index'): setattr(vl,'use_pass_'+p,True)
s=R_.image_settings
try: s.media_type='MULTI_LAYER_IMAGE'
except Exception: pass
s.file_format='OPEN_EXR_MULTILAYER';s.color_depth='32'
RR=[];tt=[];A3=np.array([[1,0,0],[0,0,-1],[0,1,0]])
for i in range(NV):
    a=2*math.pi*(i/NV*2.0)+rng.normal(0,.05);el=math.radians([28,62][i>=NV/2]+9*math.sin(i*.8)+rng.normal(0,2));r=.56+.05*math.sin(i*.5);C=np.array([0,.07,0])+r*np.array([math.cos(el)*math.cos(a),math.sin(el),math.cos(el)*math.sin(a)]);tg=np.array([0,.07,0])+rng.normal(0,.012,3);z=(tg-C)/np.linalg.norm(tg-C);x=np.cross(z,[0,1.,0]);x/=np.linalg.norm(x);RR.append(np.stack([x,np.cross(z,x),z],1));tt.append(C)
np.savez('in/pose.npz',R=np.array(RR),t=np.array(tt),f=f)
for i in range(NV):
    if test and i not in(0,NV//2+3): continue
    if os.path.exists("in/%02d.exr"%i) or os.path.exists("in/%02d.npz"%i): continue
    M=np.eye(4);M[:3,:3]=A3@RR[i]@np.diag([1,-1,-1]);M[:3,3]=A3@tt[i];co.matrix_world=Matrix(M);R_.filepath='/home/claude/bar/in/%02d.exr'%i;bpy.ops.render.render(write_still=True)

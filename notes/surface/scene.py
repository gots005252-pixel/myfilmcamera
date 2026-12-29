# 反射の研究用：黒い半つやの箱・金属の手すり・絵柄つきの陶器のマグ。面の色(拡散)と反射(光沢)を別々に書き出す
import bpy,sys,math,random,numpy as np,os
NV=int(sys.argv[1]);test=len(sys.argv)>2;os.chdir('/home/claude/syn');rng=np.random.default_rng(1);random.seed(1)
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
# マグの絵柄（画像）：色の帯・丸・字のような線
import cv2
w,h=1600,640;t=np.full((h,w,3),(205,214,222),np.uint8)
cv2.ellipse(t,(500,330),(210,190),0,0,360,(40,90,190),-1);cv2.circle(t,(440,300),70,(245,245,245),-1);cv2.circle(t,(460,300),22,(20,20,20),-1);cv2.rectangle(t,(330,60),(700,120),(200,40,40),-1);cv2.putText(t,'STUDY',(345,112),0,2.,(250,250,250),6);cv2.putText(t,'light & color',(340,590),0,1.6,(40,40,40),5)
for k in range(9): cv2.circle(t,(900+k*75,200+int(80*math.sin(k))),30,[(220,160,30),(40,140,80),(150,60,140)][k%3],-1)
for k in range(6): cv2.line(t,(900,400+k*28),(1500,400+k*28),(90,90,100),4)
cv2.imwrite('print.png',t[...,::-1]);im=bpy.data.images.load('/home/claude/syn/print.png')
def cer(N,L,b): x=N.new('ShaderNodeTexImage');x.image=im;L.new(x.outputs[0],b.inputs['Base Color']);b.inputs['Roughness'].default_value=.12;b.inputs['IOR'].default_value=1.5
box((-.13,.095,-.02),(.115,.19,.135),mat('spk',noise((.010,.0095,.009),(.028,.026,.024),260,.38)),1,.004)
def tube(p,q,r,m,idx,n=48,k=24):
    p,q=np.array(p,float),np.array(q,float);d=(q-p)/np.linalg.norm(q-p);a=np.cross(d,[0,1.,0]) if abs(d[1])<.9 else np.cross(d,[1.,0,0]);a/=np.linalg.norm(a);b=np.cross(d,a);V=[p+(q-p)*i/k+r*(math.cos(2*math.pi*j/n)*a+math.sin(2*math.pi*j/n)*b) for i in range(k+1) for j in range(n)];return obj(V,[(i*n+j,i*n+(j+1)%n,(i+1)*n+(j+1)%n,(i+1)*n+j) for i in range(k) for j in range(n)],m,idx,True)
st=mat('steel',noise((.42,.42,.43),(.60,.60,.60),180,.30,(1,1,1),1.));cn=mat('conc',noise((.22,.21,.2),(.5,.48,.45),120,.9))
tube((.0,.10,-.16),(.24,.10,-.10),.0165,st,2);box((-.01,.06,-.165),(.045,.12,.045),cn,4);box((.255,.06,-.095),(.045,.12,.045),cn,4)
def mug():
    n,k=96,30;c=(.09,0,.06);R=.041;H=.09;V=[];uv=[];F=[]
    for i in range(k+1):
        for j in range(n+1): a=2*math.pi*j/n;V.append((c[0]+R*math.cos(a),.002+H*i/k,c[2]+R*math.sin(a)));uv.append((1-j/n,i/k))
    m=n+1;F=[(i*m+j,(i+1)*m+j,(i+1)*m+j+1,i*m+j+1) for i in range(k) for j in range(n)];obj(V,F,mat('mug',cer),3,True,uv);V=[];g=[]
    wh=mat('in',noise((.60,.66,.70),(.64,.70,.74),5,.12))
    for i in range(k+1):
        for j in range(n): a=2*math.pi*j/n;r=R-.0035 if i<k else .001;V.append((c[0]+r*math.cos(a),.092-.084*min(i,k-1)/(k-1),c[2]+r*math.sin(a)))
    obj(V,[(i*n+j,i*n+(j+1)%n,(i+1)*n+(j+1)%n,(i+1)*n+j) for i in range(k) for j in range(n)],wh,5,True);V=[(c[0]+r*math.cos(2*math.pi*j/n),.092,c[2]+r*math.sin(2*math.pi*j/n)) for r in(R,R-.0035) for j in range(n)];obj(V,[(j,(j+1)%n,n+(j+1)%n,n+j) for j in range(n)],wh,5)
mug();obj([(-.6,0,-.5),(-.6,0,.5),(.6,0,.5),(.6,0,-.5)],[(0,1,2,3)],mat('wood',noise((.20,.10,.04),(.42,.24,.11),14,.35,(1,12,1))),6)

def rock(c,r,idx,m):
    import bmesh
    from mathutils import noise as mn
    me=bpy.data.meshes.new('rock');bm=bmesh.new();bmesh.ops.create_icosphere(bm,subdivisions=6,radius=1.)
    for v in bm.verts:
        p=v.co.normalized();q=1+.28*mn.noise(p*1.1+Vector((3,1,2)))+.10*mn.noise(p*2.6)+.035*mn.noise(p*6.);z=p.z*q*.72;v.co=Vector((p.x*q*r+c[0],-(p.y*q*r+c[2]) ,max(z*r+c[1],.0005)))
    bm.to_mesh(me);bm.free();me.materials.append(m);me.polygons.foreach_set('use_smooth',[True]*len(me.polygons));o=bpy.data.objects.new('rock',me);col.objects.link(o);o.pass_index=idx;return o
from mathutils import Vector
rock((-.035,.036,.115),.052,7,mat('rock',noise((.10,.14,.11),(.42,.44,.36),55,.8)))
wl=mat('w1',noise((.45,.42,.36),(.6,.57,.5),3,.9));g2=mat('w2',noise((.08,.22,.14),(.14,.32,.2),3,.9));r3=mat('w3',noise((.35,.12,.08),(.5,.2,.12),3,.9))
for q,m in((((-2,-1,-1.8),(2,-1,-1.8),(2,1.6,-1.8),(-2,1.6,-1.8)),wl),(((-2,-1,1.8),(2,-1,1.8),(2,1.6,1.8),(-2,1.6,1.8)),g2),(((-2,-1,-1.8),(-2,-1,1.8),(-2,1.6,1.8),(-2,1.6,-1.8)),r3),(((2,-1,-1.8),(2,-1,1.8),(2,1.6,1.8),(2,1.6,-1.8)),wl),(((-2,1.6,-1.8),(2,1.6,-1.8),(2,1.6,1.8),(-2,1.6,1.8)),wl),(((-2,-1,-1.8),(2,-1,-1.8),(2,-1,1.8),(-2,-1,1.8)),wl)): obj(q,[(0,1,2,3)],m)
from mathutils import Vector,Matrix
def area(p,tg,sx,sy,e,c): l=bpy.data.lights.new('a','AREA');l.shape='RECTANGLE';l.size=sx;l.size_y=sy;l.energy=e;l.color=c;o=bpy.data.objects.new('a',l);o.location=B(p);o.rotation_euler=(Vector(B(tg))-o.location).to_track_quat('-Z','Y').to_euler();col.objects.link(o)
area((.35,1.5,-.2),(.3,0,-.2),1.1,.16,22,(1,.97,.9));area((-1.95,.5,.3),(0,0,0),.9,.9,26,(.72,.85,1));area((.9,1.0,1.2),(0,0,0),.12,.12,9,(1,.72,.42))
W=bpy.data.worlds.new('w');S.world=W;W.use_nodes=True;W.node_tree.nodes['Background'].inputs[1].default_value=0
cam=bpy.data.cameras.new('c');co=bpy.data.objects.new('c',cam);col.objects.link(co);S.camera=co;R_=S.render;R_.resolution_x,R_.resolution_y=960,540;f=690.;cam.sensor_width=36;cam.lens=f*36/960;cam.clip_start=.02;R_.engine='CYCLES';S.cycles.samples=14;S.cycles.use_denoising=False;S.cycles.max_bounces=4;S.cycles.diffuse_bounces=2;S.cycles.glossy_bounces=2;S.cycles.use_adaptive_sampling=False;S.cycles.sample_clamp_indirect=3;R_.use_persistent_data=True;S.view_settings.view_transform='Standard';R_.threads_mode='FIXED';R_.threads=2

s=R_.image_settings;s.file_format='PNG';s.color_mode='RGB'
RR=[];tt=[];A3=np.array([[1,0,0],[0,0,-1],[0,1,0]])
for i in range(NV):
    a=2*math.pi*(i/NV*2.0)+rng.normal(0,.05);el=math.radians([28,58][i>=NV/2]+9*math.sin(i*.8)+rng.normal(0,2));r=.50+.05*math.sin(i*.5);C=np.array([.0,.06,.0])+r*np.array([math.cos(el)*math.cos(a),math.sin(el),math.cos(el)*math.sin(a)]);tg=np.array([.0,.05,.0])+rng.normal(0,.012,3);z=(tg-C)/np.linalg.norm(tg-C);x=np.cross(z,[0,1.,0]);x/=np.linalg.norm(x);RR.append(np.stack([x,np.cross(z,x),z],1));tt.append(C)
dg=bpy.context.evaluated_depsgraph_get();out={}
for ob in S.objects:
    if ob.type!='MESH' or ob.pass_index not in(1,2,3,7): continue
    me=ob.evaluated_get(dg).to_mesh();me.calc_loop_triangles();V=np.array([(v.co.x,v.co.z,-v.co.y) for v in me.vertices]);T=np.array([tuple(t.vertices) for t in me.loop_triangles]);out['V%d'%ob.pass_index]=V;out['T%d'%ob.pass_index]=T
np.savez('truth.npz',R=np.array(RR),t=np.array(tt),f=f,**out)
for i in range(NV):
    if test and i not in(0,NV//2+3): continue
    if os.path.exists('in/%02d.png'%i): continue
    M=np.eye(4);M[:3,:3]=A3@RR[i]@np.diag([1,-1,-1]);M[:3,3]=A3@tt[i];co.matrix_world=Matrix(M);R_.filepath='/home/claude/syn/in/%02d.png'%i;S.cycles.seed=i;bpy.ops.render.render(write_still=True)

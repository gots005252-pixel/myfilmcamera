# 部品 → 部品名つきの GLB と STEP。境目は閉じた曲線どおりに三角形を切り分ける
import numpy as np
from prim import nz
def cut(V,F,f): # f=0 の線で三角形を切る → 新しい頂点・(正の側, 負の側) の三角形
    V=[V];n=len(V[0]);E={};pos,neg=[],[];new=[];B=V[0]
    s=f>0;c=s[F].sum(1);pos=[t for t in F[c==3]];neg=[t for t in F[c==0]]
    def e(a,b):
        k=(min(a,b),max(a,b))
        if k not in E: w=f[k[0]]/(f[k[0]]-f[k[1]]);E[k]=n+len(new);new.append(B[k[0]]*(1-w)+B[k[1]]*w)
        return E[k]
    for t in F[(c==1)|(c==2)]:
        one=s[t] if s[t].sum()==1 else ~s[t];i=int(np.argmax(one));a,b,d=t[i],t[(i+1)%3],t[(i+2)%3];x,y=e(a,b),e(a,d);A,C=(pos,neg) if s[a] else (neg,pos);A.append([a,x,y]);C+= [[x,b,d],[x,d,y]]
    return np.r_[B,np.array(new).reshape(-1,B.shape[1])],np.array(pos).reshape(-1,3).astype(int),np.array(neg).reshape(-1,3).astype(int)
def clean(V,F): u,i=np.unique(F,return_inverse=True);return V[u],i.reshape(-1,3)
def fan(R,n): c=R.mean(0);m=len(R);F=np.c_[np.full(m,m),np.arange(m),(np.arange(m)+1)%m];V=np.r_[R,c[None]];w=np.cross(V[F[0,1]]-c,V[F[0,2]]-c);return V,(F if w@n>0 else F[:,::-1])
def flip(V,F,N): # 向きを格子の法線にそろえる
    f=F[len(F)//2];w=np.cross(V[f[1]]-V[f[0]],V[f[2]]-V[f[0]]);return F if w@N[f[0]]>0 else F[:,::-1]
def glb(fn,parts): # parts：(名前, V, F, N か None, 色sRGB 0..1)
    import trimesh;sc=trimesh.Scene()
    for i,(n,V,F,N,col) in enumerate(parts):
        lin=lambda c:((np.array(c)+.055)/1.055)**2.4;m=trimesh.Trimesh(V,F,vertex_normals=N,process=False);m.visual=trimesh.visual.TextureVisuals(material=trimesh.visual.material.PBRMaterial(name=n,baseColorFactor=[*lin(col),1.],metallicFactor=0.,roughnessFactor=.8,doubleSided=True));sc.add_geometry(m,node_name=n,geom_name=n)
    open(fn,'wb').write(sc.export(file_type='glb'))
# ---- STEP
def bsurf(X,closed=False,tol=2e-4): # 格子の点 → B スプライン面（mm）
    from OCP.TColgp import TColgp_Array2OfPnt;from OCP.gp import gp_Pnt;from OCP.GeomAPI import GeomAPI_PointsToBSplineSurface;from OCP.GeomAbs import GeomAbs_C2
    if closed: X=np.concatenate([X,X[:,:1]],1)
    A=TColgp_Array2OfPnt(1,X.shape[0],1,X.shape[1])
    for i in range(X.shape[0]):
        for j in range(X.shape[1]): A.SetValue(i+1,j+1,gp_Pnt(*(X[i,j]*1e3).tolist()))
    return GeomAPI_PointsToBSplineSurface(A,3,8,GeomAbs_C2,tol*1e3).Surface()
def face(S):
    from OCP.BRepBuilderAPI import BRepBuilderAPI_MakeFace;return BRepBuilderAPI_MakeFace(S,1e-6).Face()
def patch(S,uv): # 面の上の閉じた曲線 uv（面の媒介変数）で切り取った面
    from OCP.TColgp import TColgp_HArray1OfPnt2d;from OCP.gp import gp_Pnt2d;from OCP.Geom2dAPI import Geom2dAPI_Interpolate;from OCP.BRepBuilderAPI import BRepBuilderAPI_MakeEdge,BRepBuilderAPI_MakeWire,BRepBuilderAPI_MakeFace;from OCP.BRepLib import BRepLib
    h=TColgp_HArray1OfPnt2d(1,len(uv))
    for i,q in enumerate(uv): h.SetValue(i+1,gp_Pnt2d(*map(float,q)))
    g=Geom2dAPI_Interpolate(h,True,1e-7);g.Perform();e=BRepBuilderAPI_MakeEdge(g.Curve(),S).Edge();BRepLib.BuildCurves3d_s(e);w=BRepBuilderAPI_MakeWire(e).Wire();f=BRepBuilderAPI_MakeFace(S,w,True).Face();BRepLib.BuildCurves3d_s(f);return f
def disc(R): # 平面の切り口（輪の点）
    from OCP.TColgp import TColgp_HArray1OfPnt;from OCP.gp import gp_Pnt,gp_Pln,gp_Dir;from OCP.GeomAPI import GeomAPI_Interpolate;from OCP.BRepBuilderAPI import BRepBuilderAPI_MakeEdge,BRepBuilderAPI_MakeWire,BRepBuilderAPI_MakeFace
    c=R.mean(0);n=np.linalg.svd(R-c,full_matrices=False)[2][2];R=R-((R-c)@n)[:,None]*n;h=TColgp_HArray1OfPnt(1,len(R))
    for i,q in enumerate(R*1e3): h.SetValue(i+1,gp_Pnt(*q.tolist()))
    g=GeomAPI_Interpolate(h,True,1e-6);g.Perform();return BRepBuilderAPI_MakeFace(gp_Pln(gp_Pnt(*(c*1e3).tolist()),gp_Dir(*n.tolist())),BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(g.Curve()).Edge()).Wire(),True).Face()
def solid(fs,tol=.3): # 面を縫い合わせて立体に。閉じなければ面のまま
    from OCP.BRepBuilderAPI import BRepBuilderAPI_Sewing,BRepBuilderAPI_MakeSolid;from OCP.TopoDS import TopoDS;from OCP.TopAbs import TopAbs_SHELL;from OCP.TopExp import TopExp_Explorer;from OCP.BRepLib import BRepLib
    w=BRepBuilderAPI_Sewing(tol)
    for f in fs: w.Add(f)
    w.Perform();r=w.SewedShape();x=TopExp_Explorer(r,TopAbs_SHELL)
    if x.More():
        sh=TopoDS.Shell_s(x.Current())
        if sh.Closed(): s=BRepBuilderAPI_MakeSolid(sh).Solid();BRepLib.OrientClosedSolid_s(s);return s
    return r
def step(fn,parts): # parts：(名前, 形, 色)
    from OCP.TDocStd import TDocStd_Document;from OCP.TCollection import TCollection_ExtendedString as ES;from OCP.XCAFDoc import XCAFDoc_DocumentTool,XCAFDoc_ColorSurf;from OCP.TDataStd import TDataStd_Name;from OCP.STEPCAFControl import STEPCAFControl_Writer;from OCP.Quantity import Quantity_Color,Quantity_TOC_sRGB;from OCP.BRepCheck import BRepCheck_Analyzer;from OCP.IFSelect import IFSelect_RetDone
    d=TDocStd_Document(ES('v'));t=XCAFDoc_DocumentTool.ShapeTool_s(d.Main());c=XCAFDoc_DocumentTool.ColorTool_s(d.Main());bad=[]
    for n,s,col in parts:
        l=t.AddShape(s,False);TDataStd_Name.Set_s(l,ES(n,True));c.SetColor(l,Quantity_Color(*map(float,col),Quantity_TOC_sRGB),XCAFDoc_ColorSurf)
        if not BRepCheck_Analyzer(s).IsValid(): bad.append(n)
    w=STEPCAFControl_Writer();w.SetNameMode(True);w.SetColorMode(True);w.Transfer(d);ok=w.Write(fn)==IFSelect_RetDone;print('STEP',ok,'部品',len(parts),'検査に通らない部品',bad)

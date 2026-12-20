import json,numpy as np,itertools,math
S='/home/claude/shots/Scan_20261220_091358/'
P=json.load(open(S+'scan.json'))['photos']
A={p['file']:(np.array(p['R']).reshape(3,3),np.array(p['t'])) for p in P}
sub=set();K=None
for l in open('/home/claude/hH1/poses.txt'):
    s=l.split()
    if s[0]=='K':K=list(map(float,s[1:]))
    elif s: sub.add(s[0])
fx,fy,cx,cy=K[:4]
c0=np.array([-0.02,0.118,0.005])
F={'前':((0.01,0.01,1.0),-0.0636),'背':((0.01,0,-1.0),-0.0544),'左':((-1,0,0),-0.087*-1*-1),'右':((1,0,0),-0.0475),'天':((0,1,0),-0.2133)}
# left: x=-0.087, n=-x => n.x+d=0 -> -x+d=0 with x=-0.087 => d=-0.087 ... use plane points
F['左']=((-1,0,0),-0.087);F['右']=((1,0,0),-0.0475);F['天']=((0,1,0),-0.2133)
up=np.array([0,1.,0])
def faceinfo(name):
    n,d=F[name];n=np.array(n,float);n/=np.linalg.norm(n)
    C=c0-(n@c0+d)*n
    if name=='天':h=np.cross([0,0,1.],n)
    else:h=np.cross(up,n)
    h/=np.linalg.norm(h);v=np.cross(n,h);return n,d,C,h,v
def rows(files,name):
    n,d,C,h,v=faceinfo(name);out=[]
    for f in files:
        R,t=A[f]
        if n@t+d<=0:continue
        pc=(C-t)@R
        if pc[2]<=0.05:continue
        u=fx*1280/1280*pc[0]/pc[2]+cx;w=fy*pc[1]/pc[2]+cy
        if not(0<u<1280 and 0<w<720):continue
        r=t-C;dist=np.linalg.norm(r);wv=r/dist
        out.append(dict(f=f,cos=n@wv,dist=dist,az=math.degrees(math.atan2(wv@h,wv@n)),el=math.degrees(math.atan2(wv@v,wv@n)),w=wv,t=t))
    return out
allf=[p['file'] for p in P];sf=[f for f in allf if f in sub]
md=['# 撮影カバレッジ\n','座標m, 面中心が画角内かつカメラが面の外側。az/el=面の左右/上下方向の視線傾き(0=正対)\n']
def spread(rs):
    W=np.array([r['w'] for r in rs]);
    return math.degrees(math.acos(np.clip((W@W.T).min(),-1,1))) if len(rs) else 0
res={}
for tag,fl in(('150枚',allf),('90枚',sf)):
    md.append(f'\n## {tag}\n\n|面|写る|cos≥0.5|cos≥0.8|最大角度差(cos≥.5)|dist中央値cm|az範囲(cos≥.5)|el範囲(cos≥.5)|\n|-|-|-|-|-|-|-|-|')
    for nm in F:
        r=rows(fl,nm);r5=[x for x in r if x['cos']>=.5];r8=[x for x in r if x['cos']>=.8]
        res[(tag,nm)]=r
        rg=lambda k:f"{min(x[k] for x in r5):.0f}〜{max(x[k] for x in r5):.0f}" if r5 else '-'
        md.append(f"|{nm}|{len(r)}|{len(r5)}|{len(r8)}|{spread(r5):.0f}°|{np.median([x['dist'] for x in r])*100 if r else 0:.0f}|{rg('az')}|{rg('el')}|")
md.append('\n## 視差ペア(両方cos≥0.6, 基線3〜20cm, 角度差5〜30°)\n')
for tag,fl in(('150枚',allf),('90枚',sf)):
  for nm in('前','背'):
    r=[x for x in res[(tag,nm)] if x['cos']>=.6];prs=[]
    for a,b in itertools.combinations(r,2):
        bl=np.linalg.norm(a['t']-b['t']);ang=math.degrees(math.acos(np.clip(a['w']@b['w'],-1,1)))
        if .03<=bl<=.2 and 5<=ang<=30:prs.append((a['f'],b['f'],bl*100,ang))
    md.append(f'- {tag} {nm}: cos≥0.6 {len(r)}枚, ペア {len(prs)}')
    for p in sorted(prs,key=lambda p:-p[3])[:3]:md.append(f'  - {p[0]} / {p[1]} 基線{p[2]:.1f}cm 角度差{p[3]:.1f}°')
    # connected usefulness: az/el of the cos>=.6
    if r:md.append(f'  - az範囲 {min(x["az"] for x in r):.0f}〜{max(x["az"] for x in r):.0f}, el範囲 {min(x["el"] for x in r):.0f}〜{max(x["el"] for x in r):.0f}')
md.append('\n## 高さ・仰角\n')
for tag,fl in(('150枚',allf),('90枚',sf)):
    ys=np.array([A[f][1][1] for f in fl]);pit=np.array([math.degrees(math.asin(-(A[f][0][:,2])[1])) for f in fl])
    md.append(f'- {tag}: camera y 範囲{ys.min():.2f}〜{ys.max():.2f} 中央{np.median(ys):.2f}(箱中心.118,天.213); 視線の下向き角 中央{np.median(pit):.0f}° 、下向き>20°: {np.mean(pit>20)*100:.0f}%')
    for nm in('前','背'):
        r=[x for x in res[(tag,nm)] if x['cos']>=.5]
        ele=[x['el'] for x in r];md.append(f'  - {nm} 仰角(カメラが面中心より上=+) 中央{np.median(ele) if ele else 0:.0f}°, >20°(見下ろし){sum(e>20 for e in ele)}, ±20°以内 {sum(abs(e)<=20 for e in ele)}, <-20° {sum(e<-20 for e in ele)} (cos≥.5中)')
        r2=res[(tag,nm)];md.append(f'    全可視 {len(r2)}枚中 ±20° {sum(abs(x["el"])<=20 for x in r2)}, 見下ろし>20° {sum(x["el"]>20 for x in r2)}')
open('/home/claude/an3/coverage.md','w').write('\n'.join(md))
print('\n'.join(md))

# 陰影による円柱と角の見分けの試験（円柱の試作 cyl.py・cyl_check.py の結果 cyl.pkl を使う。パスは /home/claude 直書き）
import sys,os,re,json,numpy as np,cv2,pickle
sc,ho,od,tag=sys.argv[1:5]; sys.argv=['x',sc,ho,od]; os.environ['ALL']='1'
s=open('cyl2.py').read(); exec(s[:s.index("def same(z,y)")])
Z=[z for z in pickle.load(open(od+'/cyl.pkl','rb')) if z['vis']>=12]; ss=np.linspace(-1.2,1.2,97); inn=np.abs(ss)<=.85; imc={}
def im(i):
    if i not in imc: imc[i]=cv2.cvtColor(cv2.resize(cv2.imread(os.path.join(scan,names[i])),(1280,720),interpolation=cv2.INTER_AREA),6).astype(np.float32)
    return imc[i]
out=[]
for z in Z:
    x0,d,r,ext=z['x0'],z['d'],z['r'],z['ext']; L0=ext[1]-ext[0]; ts=np.linspace(ext[0]+.12*L0,ext[1]-.12*L0,48); n=0; cc=[]; 
    for i in z['views']:
        w=x0-C[i]; w=w-(w@d)*d; D=np.linalg.norm(w); w/=D; t=np.cross(d,w); sa=ss*r/D; ca=np.sqrt(1-sa*sa); Tn=ca[:,None]*w+sa[:,None]*t; X=x0-w*D+(D*ca)[:,None]*Tn
        u,q=proj(i,(X[:,None]+ts[None,:,None]*d).reshape(-1,3)); u=u.reshape(len(ss),-1,2).astype(np.float32); wd=np.hypot(*(u[-1]-u[0]).mean(0))/1.2
        if wd<12: continue
        v=np.log(cv2.remap(im(i),u[...,0],u[...,1],1)+6); p=np.median(v,1); k0=v[inn]-p[inn,None]; k0=k0-np.median(k0,0)      # 軸に沿った明るさの傾きは許す
        rough=np.median(np.abs(k0)); rng_=np.ptp(p[inn]); n+=1
        if rough>.05 or rng_<.15: continue     # ざらざら＝隠れているか、一様でない面。明暗がなければ判断できない
        tv=np.abs(np.diff(p[inn])); c=np.cumsum(np.r_[0,np.diff(p[inn])]); m=int(round(.12*len(tv))); conc=np.convolve(tv,np.ones(m),'valid').max()/tv.sum(); mono=abs(np.diff(p[inn]).sum())/tv.sum(); cc.append((conc,mono,rough))
    if n<12: continue
    a=np.array(cc) if cc else np.zeros((0,3)); out.append((len(a)/n,np.median(a[:,0]) if len(a) else 9,len(a),n,z))
print('==',tag,'候補',len(out)); out.sort(key=lambda q:-q[0])
for fr,co,k,n,z in out:
    rail=z['x'][1]>.5 and 'S2' in sc
    if rail or fr>.2: print('  %s r%.1f 中心%s なめらかな写真 %d/%d(%.2f) 急な所の割合 %.2f 偶然比%.2f 並び%d t%.1f'%('手すり' if rail else 'ほか  ',z['r']*1e3,np.round(z['x']*1e3).astype(int),k,n,fr,co,z['lift'],z['grid'],z['t']))

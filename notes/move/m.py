import struct,numpy as np,glob,re,sys
from PIL import Image,ImageDraw
f=open('out/M.bin','rb').read();o=0
def I():
    global o;v=struct.unpack_from('>i',f,o)[0];o+=4;return v
def A():
    global o;n=I();v=np.frombuffer(f,'>f4',n,o).astype(np.float32);o+=4*n;return v
n=I();K=A();P=[]
for i in range(n):
    P.append(dict(no=I(),r0=A().reshape(3,3),p0=A(),r=A().reshape(3,3),p=A(),kp=A().reshape(-1,2),d=A().reshape(-1,128),wk=A().reshape(-1,2),wd=A().reshape(-1,128),ob=A().reshape(-1,4),mo=A()))
js=open(glob.glob('scan-data/Scan_20261223_225450/scan.json')[0]).read()
files=re.findall(r'"file":\s*"([^"]+)"',js)
box=re.search(r'"box":\s*\{[^}]*\}',js).group(0)
fx,fy,cx,cy,k1,k2=K
def und(kp):
    x=(kp[:,0]-cx)/fx;y=(kp[:,1]-cy)/fy;u,v=x.copy(),y.copy()
    for _ in range(8):
        q=u*u+v*v;d=1+k1*q+k2*q*q;u,v=x/d,y/d
    return np.c_[u,v,np.ones(len(u))]
def match(a,b,r=.8):
    s=a['d']@b['d'].T; d=2-2*s
    i=np.argpartition(d,1,1)[:,:2];dd=np.take_along_axis(d,i,1);od=np.argsort(dd,1);i=np.take_along_axis(i,od,1);dd=np.take_along_axis(dd,od,1)
    bk=d.argmin(0);ok=(dd[:,0]<r*r*dd[:,1])&(bk[i[:,0]]==np.arange(len(d)));return np.where(ok)[0],i[ok,0]
def samp(a,b,i,j):
    x=und(a['kp'][i]);y=und(b['kp'][j]);d=b['p']-a['p'];w=x@a['r'].T;l=np.cross(d,w)@b['r'];w2=y@b['r'].T;l2=np.cross(d,w2)@a['r'];e=(l*y).sum(1)
    return np.abs(e)/np.sqrt((l[:,:2]**2).sum(1)+(l2[:,:2]**2).sum(1))*fx
def by(no):return next(k for k in range(n) if P[k]['no']==no)
def img(k):
    c=[g for g in files if re.search(r'0*%d\.jpg$'%P[k]['no'],g) and int(re.search(r'(\d+)\.jpg',g).group(1))==P[k]['no']][0]
    im=Image.open('scan-data/Scan_20261223_225450/'+c).convert('RGB');return im.resize((1280,int(im.height*1280/im.width)))
import json
_ph=json.loads(js)['photos']
print('番号とファイルの違い',[(p['no'],_ph[p['no']]['file']) for p in P if int(re.search(r'(\d+)\.jpg',_ph[p['no']]['file']).group(1))!=p['no']][:5])
def img(k):
    im=Image.open('scan-data/Scan_20261223_225450/'+_ph[P[k]['no']]['file']).convert('RGB');return im.resize((1280,int(im.height*1280/im.width)))

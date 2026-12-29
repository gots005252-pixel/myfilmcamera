# 傷の特徴点を入れた撮影位置で、貼り付けまで通したときの、使わない写真との一致。5 枚に 1 枚を取り置く
import sys,subprocess,os,shutil;sys.path[:0]=['/home/claude/scr','/home/claude/myfilmcamera/tools/scan3d']
import loo
from loo import *
from backtest import load_glb,render
J='/opt/gradle-8.14.9/lib/kotlin-stdlib-2.0.21.jar';env={k:v for k,v in os.environ.items() if k not in('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS')}
def go(tag,R1,t1,K1,of):
    d='/home/claude/e_'+tag;shutil.rmtree(d,ignore_errors=True);os.makedirs(d);shutil.copy(O+'/model.glb',d);ho=range(of,len(nm),5)
    with open(d+'/poses.txt','w') as f:
        for i,n in enumerate(nm):
            if i not in ho: f.write(n+' '+' '.join('%.8f'%x for x in np.r_[R1[i].ravel(),t1[i]])+'\n')
        f.write('K '+' '.join('%.8f'%x for x in K1)+'\n')
    subprocess.run(['java','-Xmx3500m','-cp','/home/claude/k3:'+J,'com.myfilmcamera.scan3d.ShapeTool','/home/claude/S',d,d+'/textured.glb'],env=env,stdout=open(d+'/log.txt','w'),stderr=subprocess.STDOUT)
    g=load_glb(d+'/textured.glb');W,H=1280,720;r=[]
    for i in ho:
        im,cov,_=render(*g,R1[i],t1[i],[K1[0],K1[1],K1[2],K1[3],K1[4],K1[5]],W,H);ph=cv2.resize(cv2.imread('/home/claude/S/'+nm[i]),(W,H),interpolation=cv2.INTER_AREA);m=cv2.erode(cov.astype(np.uint8),np.ones((9,9)))>0
        if m.sum()<200: continue
        hp=lambda a:(lambda q:q-cv2.GaussianBlur(q,(0,0),4))(cv2.cvtColor(np.clip(a,0,255).astype(np.uint8),cv2.COLOR_BGR2GRAY).astype(np.float32))
        a,b=[cv2.cvtColor(np.clip(q,0,255).astype(np.uint8),cv2.COLOR_BGR2GRAY).astype(np.float32)[m] for q in(im,ph)];c,e=hp(im)[m],hp(ph)[m];r.append((np.corrcoef(a,b)[0,1],np.corrcoef(c,e)[0,1]))
    r=np.array(r);print('%-10s 取り置き %d 枚 模様の一致 %.4f 細かい模様の一致 %.4f'%(tag,len(r),*np.median(r,0)),flush=True);return r
SC0={k:v for k,v in SCR.items()};from scipy.stats import wilcoxon;import loo;D=[];r0=run([],1)[0][:3]
for of in(0,1,2,3,4):
    for f in F: o,C,x=SC0[f];loo.SCR[f]=([q for q in o if q[0]%5!=of],C,x)
    b=go('base',*r0,of);s=go('scr',*run(list(F),3)[0][:3],of);D.append(s-b);d=np.concatenate(D);print('累計 %d 枚 差の中央 %.4f %.4f 良くなった %d %d p %.3f %.3f'%(len(d),*np.median(d,0),*(d>0).sum(0),*[wilcoxon(d[:,j])[1] for j in(0,1)]),flush=True)
print('終わり')

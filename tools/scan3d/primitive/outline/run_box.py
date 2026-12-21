# 箱の前面の四角形と左右の面取り：縦（横）の直線を位置 x と高さ h で掃引し、一致の極小を拾う
import sys,numpy as np,json;sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
Wf,Hf=135.9,183.5
def vline(x,y0=15,y1=170):return poly([[x,y0],[x,y1]],120)
def hline(y,x0=15,x1=121):return poly([[x0,y],[x1,y]],120)
out={}
for side,xs,mk in (('左',np.arange(-4,16,0.5),lambda x:vline(x)),('右',np.arange(Wf-16,Wf+4,0.5),lambda x:vline(x)),
                   ('上',np.arange(-4,16,0.5),lambda y:hline(y)),('下',np.arange(Hf-16,Hf+4,0.5),lambda y:hline(y))):
    hs=np.arange(-16,4,1.0);M=np.array([[cost(mk(x),h) for x in xs] for h in hs])
    # 局所的な極小（2D、周り 3×3 より低い）を値の順に
    pk=[]
    for i in range(1,len(hs)-1):
        for j in range(1,len(xs)-1):
            if M[i,j]==M[i-1:i+2,j-1:j+2].min():pk.append((round(M[i,j],3),float(xs[j]),float(hs[i])))
    pk.sort();out[side]=pk[:4];print(side,'(cost, 位置 mm, 高さ mm):',pk[:4],flush=True)
json.dump(out,open('box_edges.json','w'))

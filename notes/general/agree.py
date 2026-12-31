# 形だけの採点（正解が無い実物でも使える）：使わない写真へ、面の奥行きを使って近くの写真を写し、似方を見る。色の合わせ込みは入らない
import sys;from fit import *
def zs(d,V,F): return {i:rast((V-d.t[i])@d.R[i],F,*d.K[:4],W,H)[0] for i in range(d.N)}
def agree(d,ZA,ZB):
    K=d.K;g=[cv2.GaussianBlur(cv2.cvtColor(a,cv2.COLOR_BGR2GRAY).astype(np.float32),(0,0),1.) for a in d.I];u0,v0=np.meshgrid(np.arange(W),np.arange(H));out=[];dirs=d.R[:,:,2];p_=lambda x:cv2.boxFilter(x,-1,(9,9))
    for i in d.te:
        c=np.degrees(np.arccos(np.clip(dirs@dirs[i],-1,1)));js=[j for j in np.argsort(c) if c[j]>4 and j not in set(d.te)][:6];res=[]
        for Z in(ZA,ZB):
            z=np.where(np.isfinite(Z[i]),Z[i],0);X=np.stack([(u0-K[2])/K[0]*z,(v0-K[3])/K[1]*z,z],-1)@d.R[i].T+d.t[i];ss=[]
            for j in js:
                p=(X-d.t[j])@d.R[j];zz=np.maximum(p[...,2],.01);u=(K[0]*p[...,0]/zz+K[2]).astype(np.float32);v=(K[1]*p[...,1]/zz+K[3]).astype(np.float32);b=cv2.remap(g[j],u,v,1);zj=cv2.remap(np.where(np.isfinite(Z[j]),Z[j],9).astype(np.float32),u,v,0);a=g[i];ma,mb=p_(a),p_(b);va=p_(a*a)-ma*ma;vb=p_(b*b)-mb*mb;s=(p_(a*b)-ma*mb)/np.sqrt(np.maximum(va,1e-3)*np.maximum(vb,1e-3));s=np.where((zj>p[...,2]-.004)&(z>0),s,np.nan);ss.append(s)
            import warnings;warnings.simplefilter('ignore');ss=np.sort(np.stack(ss),0);res.append(np.nanmean(ss[-6:],0));tex=va>4.
        m=tex&np.isfinite(ZA[i])&np.isfinite(ZB[i])&~np.isnan(res[0])&~np.isnan(res[1]);out.append([res[0][m].mean(),res[1][m].mean(),(res[0][m]>.75).mean()*100,(res[1][m]>.75).mean()*100])
    return np.mean(out,0)
if __name__=='__main__':
    D,O,f,NP=sys.argv[1:5];d=load(D,O,int(NP));m=np.load(f);r=agree(d,zs(d,d.V,d.F),zs(d,m['V'],m['F']));print('写真どうしの似方 今 %.3f → 新 %.3f、合う画素 今 %.0f → 新 %.0f %%'%tuple(r))

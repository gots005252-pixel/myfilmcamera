"""v0.107〜0.109 の記録から、誤った追従（# live 行の moved）を取り除いた Scan を作る：unshift.py <Scan> <out>"""
import sys,json,os,numpy as np
S,O=sys.argv[1:3]; os.makedirs(O,exist_ok=True)
T=[];P=[];L=[]
for l in open(S+'/rec_poses.txt'):
  a=l.split()
  if l.startswith('# live'): i=a.index('moved'); L.append((int(a[2]),np.array([float(x) for x in a[i+1:i+4]])))
  elif l[0]!='#': T.append(int(a[0])); P.append([float(x) for x in a[1:4]])
T=np.array(T);P=np.array(P); o=np.argsort(T,kind='stable');T=T[o];P=P[o]; L.sort(key=lambda x:x[0])
ct=[0];cm=[np.zeros(3)]; res=[]
for (t1,m1),(t2,m2) in zip(L,L[1:]):
  if np.abs(m1-m2).max()<1e-6: continue
  k=np.where((T>t1)&(T<=t2))[0]; dp=P[k]-P[k-1]; dt=(T[k]-T[k-1])/1e9
  v=np.median(dp/np.maximum(dt,1e-3)[:,None],0)
  e=np.linalg.norm(dp+(m2-m1)-v*dt[:,None],axis=1); j=np.argmin(e); res.append(e[j]*1000); ct.append(T[k[j]]);cm.append(m2)
print('changes',len(res),'residual step mm med/p90',np.percentile(res,[50,90]))
ct=np.array(ct);cm=np.array(cm); mv=lambda t:cm[np.searchsorted(ct,t,side='right')-1]
for f,ks in(('scan.json',('photos','frames')),('stills.json',('stills',))):
  j=json.load(open(f'{S}/{f}'))
  for k in ks:
    for e in j[k]: e['t']=[round(float(a+b),7) for a,b in zip(e['t'],mv(e['timeNs']))]
  json.dump(j,open(f'{O}/{f}','w'),ensure_ascii=False)
for d in('photos','stills','diag.txt'):
  if not os.path.exists(f'{O}/{d}'): os.symlink(f'{S}/{d}',f'{O}/{d}')

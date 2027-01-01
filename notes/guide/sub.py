import json,re,os,sys,numpy as np
src,dst,mode=sys.argv[1:4]
txt=open(src+'/scan.json').read();j=json.loads(txt);c=np.array(j['box']['center'])
rng=np.random.default_rng(1);drop=set()
hi=[]
for p in j['photos']:
    d=np.array(p['t'])-c;el=np.degrees(np.arctan2(d[1],np.hypot(d[0],d[2])));az=np.degrees(np.arctan2(d[0],d[2]))%360
    if mode[:4]=='high' and el>35: hi.append((el,az,p['file'])); continue
    x={'full':False,'rand':rng.random()<.25,'nolow':el<0,'nolow10':el<10,'nohigh':el>35,'sector':60<=az<120,'sector30':60<=az<90}.get(mode,False)
    if x: drop.add(p['file'])
if mode[:4]=='high': # 35°より上は方位ごとに均等に N 枚だけ残す（45〜60°に近い物）
    n=int(mode[4:]);keep=set()
    for k in range(n): keep.add(min((h for h in hi if h[2] not in keep),key=lambda h:abs((h[1]-k*360/n+180)%360-180)+2*abs(h[0]-52))[2])
    drop={h[2] for h in hi}-keep
i=txt.index('"photos"');head,body=txt[:i],txt[i:]
for f in drop: body,n=re.subn(r'\{"file":\s*"%s"[^{}]*\},?'%re.escape(f),'',body);assert n==1
os.makedirs(dst,exist_ok=True);open(dst+'/scan.json','w').write(head+body)
for f in os.listdir(src):
    if f!='scan.json' and not os.path.lexists(dst+'/'+f): os.symlink(os.path.abspath(src+'/'+f),dst+'/'+f)
print(mode,'残り',len(j['photos'])-len(drop))

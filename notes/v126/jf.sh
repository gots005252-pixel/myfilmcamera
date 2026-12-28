# jf.sh x.jfr : 使った時間（標本）の多い所
jfr print --events jdk.ExecutionSample --stack-depth 12 $1 > /tmp/$(basename $1).txt
python3 - /tmp/$(basename $1).txt <<'P'
import re,sys,collections
top=collections.Counter();inc=collections.Counter();mods=collections.Counter();n=0
for b in open(sys.argv[1],errors='replace').read().split('jdk.ExecutionSample')[1:]:
    f=re.findall(r'^\s+([\w$.<>-]+)\(.*?\)\s+line',b,re.M) or re.findall(r'^\s+([\w$.<>-]+)\(',b,re.M)
    if not f: continue
    n+=1;top[f[0].replace('com.myfilmcamera.scan3d.','')]+=1
    ours=[x.replace('com.myfilmcamera.scan3d.','') for x in f if 'myfilmcamera' in x]
    for x in set(ours): inc[x]+=1
    mods[(ours or ['その他'])[0].split('.')[0]]+=1
print('標本',n)
print('自分');[print('  %5.1f%% %s'%(100*c/n,k)) for k,c in top.most_common(28)]
print('含む');[print('  %5.1f%% %s'%(100*c/n,k)) for k,c in inc.most_common(45)]
P

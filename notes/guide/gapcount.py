# 案内の空きの知らせが、記録の全写真で見て何方位に残るか（5° ごとの 72 方位）。LOW=18 が今、12 が案
import sys; sys.path.insert(0,'/home/claude/team/notes/guide'); from link import *
for n in S:
    js=json.load(open(D+S[n]+'/scan.json')); c=np.array(js['box']['center']); X=np.array([p['t'] for p in js['photos']])-c; el=np.degrees(np.arctan2(X[:,1],np.hypot(X[:,0],X[:,2]))); az=np.degrees(np.arctan2(X[:,0],X[:,2])); r=[]
    for LOW in (18,12):
        k=0
        for a in range(-180,180,5):
            e=np.sort(el[(np.abs((az-a+180)%360-180)<20)&(el>-30)&(el<55)]); e=[x for x in e if np.sum(np.abs(e-x)<6)>=2]
            k+=any(y-x>(LOW if x<5 else 18) for x,y in zip(e,e[1:]))
        r.append(k)
    print(n,'今',r[0],'/72 案',r[1],'/72')

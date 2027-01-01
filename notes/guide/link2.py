import sys; sys.path.insert(0,'/home/claude/team/notes/guide'); from link import *
T={}
for n in S:
    js=json.load(open(D+S[n]+'/scan.json')); c=np.array(js['box']['center']); ph=js['photos']; U,P,O,Q=load(n); N=len(U)
    X=np.array([ph[u]['t'] for u in U])-c; r=np.linalg.norm(X,axis=1); V=X/r[:,None]; el=np.degrees(np.arcsin(V[:,1])); az=np.degrees(np.arctan2(V[:,0],V[:,2])); m=np.zeros((N,N),int)
    for a,b,k in Q: m[a,b]=m[b,a]=k
    sel={(a,b) for a,b,_ in Q}
    print('==',n)
    for nm,lo,hi in (('両方 5°未満',-40,5),('片方だけ 5°未満',None,None),('両方 5°以上',5,90)):
        for dn,dl,dh in (('<12',0,12),('12-18',12,18),('18-24',18,24),('24-30',24,30)):
            k=[]
            for i in range(N):
                for j in range(i+1,N):
                    a=np.degrees(np.arccos(min(1,V[i]@V[j])))
                    if not dl<=a<dh: continue
                    x=(el[i]<5)+(el[j]<5)
                    if nm[:2]=='両方' and ((lo<0 and x<2) or (lo>0 and x>0)): continue
                    if nm[:2]=='片方' and x!=1: continue
                    k.append(m[i,j])
            if k: print(f'  {nm} {dn}°: {len(k)}組 20点以上 {np.mean(np.array(k)>=20)*100:.0f}% 中央 {np.median(k):.0f}',end=' |')
        print()

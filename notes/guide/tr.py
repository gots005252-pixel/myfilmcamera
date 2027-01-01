import sys; sys.path.insert(0,'/home/claude/team/notes/guide'); from link import *
import re
for n in S:
    f=D+S[n]+'/rec_poses.txt'
    try: L=[l.split() for l in open(f) if l.startswith('# track')]
    except FileNotFoundError: print(n,'rec_poses なし'); continue
    js=json.load(open(D+S[n]+'/scan.json')); c=np.array(js['box']['center']); ph=js['photos']; U,P,O,Q=load(n); cc=comp(len(U),[(i,j) for i,j,z in Q if z>=20]); main={U[i] for i in cc[0]}
    R={}
    for l in L:
        i=int(l[3]); 
        if i>=0: R[i]=(l[4],int(l[6]),int(l[8]),int(l[10]),l[12])
    print('==',n,'track',len(L),'写真',len(R)); num=[int(p['file'][7:11]) for p in ph]
    X=np.array([p['t'] for p in ph])-c; el=np.degrees(np.arctan2(X[:,1],np.hypot(X[:,0],X[:,2])))
    un=[u for u in range(len(ph)) if R.get(num[u],('?',))[0]=='UNSURE']; isl=[u for u in U if u not in main]
    print('  撮影中 UNSURE の写真',len(un),'仰角5未満',sum(el[u]<5 for u in un),'｜仕上げの島',len(isl),'うち UNSURE',sum(u in un for u in isl),'｜使って本体に入った UNSURE',sum(u in un for u in U if u in main))
    for u in isl: print('   島',num[u],'仰角%.0f'%el[u],R.get(num[u]))
    b=lambda s:np.percentile([R[num[u]][3] for u in s if num[u] in R],[10,25,50]) if s else None
    print('  best の 10・25・50 %：本体',b([u for u in U if u in main]),'本体の低い写真',b([u for u in U if u in main and el[u]<5]))

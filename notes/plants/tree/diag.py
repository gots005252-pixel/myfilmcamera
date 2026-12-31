exec(open('tree.py').read().split('#----')[0])
rg=np.random.default_rng(0)
for o in range(4):
    P=np.concatenate([b['P'][1:-1] for b in SKT if b['od']==o]);D_=np.concatenate([np.gradient(b['P'],axis=0)[1:-1] for b in SKT if b['od']==o]);D_/=np.linalg.norm(D_,axis=1)[:,None];r=np.concatenate([b['r'][1:-1] for b in SKT if b['od']==o]);S=np.array([S3(p,d,q,R,t,k4,B0,BUF,OFF,ZS,FULL)[0] for p,d,q in zip(P,D_,r)])
    print('段',o,'正解の点の点数',np.percentile(S,[10,25,50,75,90]).round(2),'2 mm ずらす',np.percentile([S3(p+rg.normal(0,1,3)*.0025*max(1,q/.003),d,q,R,t,k4,B0,BUF,OFF,ZS,FULL)[0] for p,d,q in zip(P,D_,r)],[10,25,50,75,90]).round(2))

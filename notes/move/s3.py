import sys,json,sil,cv2,numpy as np
scan,a,b=sys.argv[1:4]; ix={p['file']:i for i,p in enumerate(json.load(open(scan+'/scan.json'))['photos'])}
def poses(h):
    d={};K=None
    for l in open(h+'/poses.txt'):
        v=l.split()
        if v[0]=='K':K=list(map(float,v[1:]))
        else:d[v[0]]=(np.array(v[1:10],float).reshape(3,3),np.array(v[10:13],float))
    return d,K
P0,K0=poses(a);P1,K1=poses(b);M=[sil.load(a),sil.load(b)]
mv={f:np.linalg.norm(P0[f][1]-P1[f][1])*1000 for f in P0}; L=[f for f in P0 if mv[f]>1]; C=[f for f in sorted(P0) if f not in L][3::8]
for nm,S in (('直した写真',L),('対照',C)):
    E=[]
    for f in S:
        g=cv2.resize(cv2.imread(scan+'/'+f),(1280,720),interpolation=cv2.INTER_AREA);r=[]
        for m in (0,1):
            for P,K in ((P0,K0),(P1,K1)):
                im,z=sil.mask(M[m],*P[f],K);x,y,c=sil.best(im,g);r.append(np.hypot(x,y)*z/K[0]*1000)
        E.append(r);print(nm,ix[f],'カメラの動き %.1f mm | 前の模型 %.1f→%.1f 新しい模型 %.1f→%.1f'%(mv[f],*r),flush=True)
    if E:print(nm,'平均',np.mean(E,0).round(2),'中央',np.median(E,0).round(2))

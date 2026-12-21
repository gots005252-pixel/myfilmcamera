# ハイライト（写真ごとに周りの視点より 3 倍以上明るい塊）を精密姿勢で抽出し、鏡の反射の向きを記録
import numpy as np,cv2,sys,json
sys.path.insert(0,__import__('os').path.dirname(__file__));from c2 import P,proj,img
from common import faces,face_frame
box=np.load('box.npy');C,F=faces(box);MM=1.0;out=[]
for fn,idx in F.items():
    o,ea,eb,n=face_frame(C,idx);W,H=int(np.linalg.norm(ea)*1000/MM),int(np.linalg.norm(eb)*1000/MM)
    src=np.array([[0,0],[W,0],[W,H],[0,H]],np.float32);st=[];vs=[]
    for k,p in enumerate(P):
        v=p['t']-C[idx].mean(0)
        if (v@n)/np.linalg.norm(v)<0.25:continue
        uv,z=proj(p,np.array([o,o+ea,o+ea+eb,o+eb]));Hm=cv2.getPerspectiveTransform(src,uv.astype(np.float32))
        st.append(cv2.warpPerspective(img(k).astype(np.float32)+1,Hm,(W,H),flags=cv2.WARP_INVERSE_MAP|cv2.INTER_AREA,borderValue=0));vs.append(k)
    st=np.array(st);e=12;st[:,:e]=0;st[:,-e:]=0;st[:,:,:e]=0;st[:,:,-e:]=0
    L=np.log(np.where(st>0,st,np.nan));med=np.nanmedian(L,0);gain=np.nanmedian(L-med,axis=(1,2));L-=gain[:,None,None];med=np.nanmedian(L,0)
    np.savez_compressed(f'st2_{fn}.npz',L=L.astype(np.float16),views=vs,o=o,ea=ea,eb=eb,n=n,MM=MM)
    for i,k in enumerate(vs):
        b=((L[i]-med>np.log(3))&(L[i]>np.log(50))).astype(np.uint8)
        nc,lab,s,cen=cv2.connectedComponentsWithStats(b)
        for j in range(1,nc):
            a=s[j,4]
            if a<4 or a>600:continue
            x=o+ea*(cen[j][0]/W)+eb*(cen[j][1]/H);c=P[k]['t'];dv=(x-c)/np.linalg.norm(x-c);r=dv-2*(dv@n)*n
            out.append(dict(f=fn,k=k,a=int(a),x=x.tolist(),r=r.tolist(),c=c.tolist(),uvf=[float(cen[j][0]),float(cen[j][1])],peak=float(np.exp((L[i]-med)[lab==j].max()))))
    print(fn,len(vs),'blobs',sum(1 for q in out if q['f']==fn),flush=True)
json.dump(out,open('hl2.json','w'))

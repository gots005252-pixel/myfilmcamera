# 撮影位置が正解のときの z（Harness なしで網と束ね方だけ試す）。true.py <場面> <網>
import json;from fuse import *;from lab import truth3
def tz(D): js=json.load(open(D+'/scan.json'));c=js['colorIntrinsics'];tp=np.load(D+'/true_pose.npz');return dict(D=D,nm=['photos/%04d.jpg'%i for i in range(len(tp['t']))],R=tp['R'],t=tp['t'],Kd=np.array([c['fx'],c['fx'],c['cx'],c['cy']]),BC=np.array(js['box']['center']),BS=js['box']['size'])
if __name__=='__main__':
    D=sys.argv[1];z=tz(D);M,KK=maps(z,sys.argv[2]);C,A,L,I=truth3(D);from scipy.spatial import cKDTree as KT
    lo,hi=C.min(0)-.006,C.max(0)+.006;G=np.stack(np.meshgrid(*[np.arange(a,b,.0015) for a,b in zip(lo,hi)],indexing='ij'),-1).reshape(-1,3);lf=np.sum([(lambda p:cv2.remap(M[i][1],(KK[i,0]*p[:,0]/p[:,2]+KK[i,2]).astype(np.float32)[:,None],(KK[i,1]*p[:,1]/p[:,2]+KK[i,3]).astype(np.float32)[:,None],1)[:,0]<.3)((G[k:k+30000]-z['t'][i])@z['R'][i]) for i in range(1) for k in [0]],0) if 0 else None
    V=np.load('vt_%s.npy'%D) if os.path.exists('vt_%s.npy'%D) else np.load(D+'/lab.npz',allow_pickle=True)['Vf'].mean(0)
    for nm,Hm in(('根元の山',[o[0] for o in M]),('投票',[np.minimum(votemap(o)/3,1.5) for o in M]),('両方',[.5*o[0]+.5*np.minimum(votemap(o)/3,1.5) for o in M])):
        for mn in(.02,.05): T,s=select(G,z,KK,Hm,1200,mn*len(M));a,l,c,n=states(T,z,KK,M,Hm);report('%s %.2f'%(nm,mn),T,C,V,A,a)

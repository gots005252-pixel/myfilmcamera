# 今の面（model.glb）から写真ごとの奥行き（半分の解像度）を作る：葉が枝の手前か奥かの判定に使う
exec(open('load.py').read());import struct
src=open('loop.py').read();exec(src[src.index("@nb_.njit(fastmath=True)\ndef rast"):src.index("old=backtest")].replace("nb_.","nb."))
b=open(O+'/model.glb','rb').read();n=struct.unpack('<I',b[12:16])[0];j=json.loads(b[20:20+n]);bn=b[28+n:]
V=[];F=[];o=0
def acc(k): a=j['accessors'][k];v=j['bufferViews'][a['bufferView']];ty={5126:np.float32,5125:np.uint32,5123:np.uint16}[a['componentType']];c={'SCALAR':1,'VEC3':3}[a['type']];return np.frombuffer(bn,ty,a['count']*c,v.get('byteOffset',0)+a.get('byteOffset',0)).reshape(-1,c)
for m in j['meshes']:
    for p in m['primitives']: v=acc(p['attributes']['POSITION']);V.append(v);F.append(acc(p['indices']).reshape(-1,3).astype(np.int64)+o);o+=len(v)
V=np.concatenate(V).astype(float);F=np.concatenate(F);print(len(V),len(F),V.min(0),V.max(0),j.get('nodes'))
kh=np.array([K[0]/2,K[1]/2,(K[2]+.5)/2-.5,(K[3]+.5)/2-.5]);Z=[]
for i in range(N): z=rast((V-t[i])@R[i],F,*kh,W//2,H//2)[0];Z.append(np.where(np.isfinite(z),z,0).astype(np.float32))
np.save(O+'/ZS_%d.npy'%NU,np.stack(Z));tp=np.load(D+'/true_pose.npz');B=tp['t'][[int(n[-8:-4]) for n in nm]];print('撮影位置の誤差 mm',np.percentile(np.linalg.norm((B-m2)@Q_*s_+m1-t,axis=1)*1e3,[50,90]),'倍率',s_)
r=[]
for i in(0,N//2,N-1): r.append(np.hstack([cv2.resize(I0[i],(800,450)),cv2.applyColorMap(cv2.resize(np.uint8(np.clip((Z[i]-.25)*400*(Z[i]>0),0,255)),(800,450)),2)]))
cv2.imwrite('o.jpg',np.vstack(r))

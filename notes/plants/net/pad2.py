# pad0.py と同じ。正解の松葉は曲線（needles.npz）を採点用の別の場所 ND に置く
s_=open('grow.py').read();exec(s_[:s_.index("CNT=np.zeros((N")])
from evi import main1
Kh=np.array([K[0]/2,K[1]/2,(K[2]-1)/2,(K[3]-1)/2]);TR=pickle.load(open('/tmp/tree_%s.pkl'%TAG,'rb')) if os.path.exists('/tmp/tree_%s.pkl'%TAG) else None
Q=lambda X:(X-m2)@Q_*s_+m1;e=np.load(D+'/needles.npz');P=Q(e['P'].reshape(-1,3)).reshape(-1,5,3);LC=np.stack([P[:,0]]*3+[P[:,2]]*3+[P[:,4]],1)
im=np.stack([cv2.resize(a,(w2,h2),interpolation=cv2.INTER_AREA) for a in I0])
pickle.dump(dict(CLS=CLS,Z=ZS[:,:h2,:w2],R=R,t=t,K=Kh,K1=np.array(K[:4]),YR2=YR2,fl=fl,TR=TR,SKT=SKT,LC=[],LCT=LC,ND=(P,e['I'],e['K']),im=im,D=D,nm=nm,Kd=K,BC=BC,BS=BS),open('pad_%s.pkl'%TAG,'wb'))

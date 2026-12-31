# 共通：写真の分類・奥行き・撮影位置・正解をまとめて保存
s_=open('grow.py').read();exec(s_[:s_.index("CNT=np.zeros((N")])
from evi import main1
Kh=np.array([K[0]/2,K[1]/2,(K[2]-1)/2,(K[3]-1)/2]);TR=pickle.load(open('/tmp/tree_%s.pkl'%TAG,'rb'))
Q=lambda X:(X-m2)@Q_*s_+m1;T=np.load(D+'/truth.npz');LC=Q(T['葉|V']).reshape(-1,7,3)
im=np.stack([cv2.resize(a,(w2,h2),interpolation=cv2.INTER_AREA) for a in I0])
pickle.dump(dict(CLS=CLS,Z=ZS[:,:h2,:w2],R=R,t=t,K=Kh,K1=np.array(K[:4]),YR2=YR2,fl=fl,TR=TR,SKT=SKT,LC=LC,im=im,D=D,nm=nm,Kd=K,BC=BC,BS=BS),open('pad_%s.pkl'%TAG,'wb'))

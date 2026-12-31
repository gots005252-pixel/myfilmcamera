from fit1 import *;from evi import main1,dens;from scipy.optimize import linear_sum_assignment as lsa;from sklearn.metrics import adjusted_rand_score as ari
from scipy.cluster.hierarchy import linkage,fcluster
from scipy.sparse import coo_matrix;from scipy.sparse.csgraph import dijkstra
from infer import look3,resamp,orders
tag=sys.argv[1] if len(sys.argv)>1 else 'p2';z=pickle.load(open('pad_%s.pkl'%tag,'rb'));SK=z['SKT'];mt=np.array([main1(SK,k) for k in range(len(SK))]);TT=np.concatenate([[mt[k]]*2 for k,b in enumerate(SK) if b['od']==3]);TC=z['LC'].reshape(-1,52,7,3)[:,:,:3].mean((1,2))
g=np.load('g_%s.npz'%tag);T=g['T'];ok=g['O'].mean(1)>.3;T=T[ok];lab=TT[KT(TC).query(T)[1]]
def sc(c,nm):
    u,ci=np.unique(c,return_inverse=True);v,li=np.unique(lab,return_inverse=True);M=np.zeros((len(u),len(v)));np.add.at(M,(ci,li),1);iou=M/(M.sum(0)[None]+M.sum(1)[:,None]-M);a,b=lsa(-iou);print(nm,'塊 %d（10 個以上 %d）'%(len(u),(M.sum(1)>=10).sum()),'正しい枝に入る房 %.0f%%'%(100*M[a,b].sum()/len(c)),'IoU 0.5 以上の枝 %d/%d'%((iou[a,b]>.5).sum(),len(v)),'ARI %.2f'%ari(lab,c),flush=True)
print('正解の房の数',np.unique(TT,return_counts=True)[1])
if __name__=='__main__':
    sc(pickle.load(open('twig_%s.pkl'%tag,'rb'))['lab'],tag)

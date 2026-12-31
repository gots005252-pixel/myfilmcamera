from vote import *
def seeds(z,L=.0125,vx=.0012,sep=.0022,m=900,G=None):
    G=hull(z,vx)[0] if G is None else G;S,W=votes(z,G,L);a=S.mean(1);b=(S*W).sum(1)/(W.sum(1)+3);return G,a,b
def pick(G,s,sep,m):
    o=np.argsort(-s);kt=KT(G);dead=np.zeros(len(G),bool);k=[]
    for i in o:
        if dead[i]: continue
        k.append(i);dead[kt.query_ball_point(G[i],sep)]=True
        if len(k)>=m: break
    return np.array(k)
if __name__=='__main__':
    tag=sys.argv[1];z=pickle.load(open('pad_%s.pkl'%tag,'rb'));G,a,b=seeds(z);np.savez('sd_%s.npz'%tag,G=G,a=a,b=b)

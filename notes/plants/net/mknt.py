from cmp import *
tag,f,n=sys.argv[1],sys.argv[2],int(sys.argv[3]);z=pickle.load(open('pad_%s.pkl'%tag,'rb'));z.pop('im');G,_=hull(z,.0015);M,KK=maps(z,f);Hm=[.5*o[0]+.5*np.minimum(votemap(o)/3,1.5) for o in M];T,s=select(G,z,KK,Hm,n,.3);a,l,c,nv=states(T,z,KK,M,Hm);np.savez('nt_%s.npz'%tag,T=T,s=s,A=a,L=l,c=c,nv=nv)
if os.path.exists('vt_%s.npy'%tag): C,A,L=truth(z);report('網',T,C,np.load('vt_%s.npy'%tag),A,a)

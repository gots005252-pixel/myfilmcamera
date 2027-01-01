# 合わせた房（fit5 の出力）を twig.py が読む形 g_<tag>.npz に
from evs import *
T,P,O,C=load(sys.argv[2]);np.savez('g_%s.npz'%sys.argv[1],T=P[:,:,0].mean(1),D=P[:,:,2]-P[:,:,0],O=O,C=C)

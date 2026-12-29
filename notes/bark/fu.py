import sys;sys.argv=['x','o_pine','n_pine','a_pine','1'];from sp import *
for k,p in(('積み上げ直後','fuse_pine.glb'),('今のアプリ','a_pine/model.glb')): rep(k,mesh(p)[0])

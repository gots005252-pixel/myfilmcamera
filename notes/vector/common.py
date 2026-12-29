import sys;sys.path[:0]=['/home/claude/bark','/home/claude/syn','/home/claude/myfilmcamera/tools/scan3d']
import numpy as np,cv2,pickle,os
def setup(k): # k: log / pine。写真・撮影位置（アプリが求めた物）・深度の積み上げ直後の面の標本・正解
    os.chdir('/home/claude/bark');sys.argv=['x','o_'+k,'n_'+k,'a_'+k,'1'];import sp;return sp
def fused(sp,k,step): X,N=sp.mesh('/home/claude/bark/fuse_%s.glb'%k,step);V=sp.vw.t[:,None]-X[None,::50];a=((V*N[None,::50]).sum(2)>0).mean();print('カメラ向きの割合 %.2f'%a);return X,(N if a>.5 else -N)
def looks(sp,X,N,step): return sp.looks(sp.vw,X,N,X,step,range(len(sp.ix)),step/.0025)

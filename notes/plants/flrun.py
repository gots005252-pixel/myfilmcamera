s=open('run2.py').read();exec(s[:s.index("if __name__=='__main__':")])
exec(open('flower.py').read());CLS,E_,R_,sm,Pv,Cv=pickle.load(open('/tmp/r2_i2.pkl','rb'));mc=sm[1];cs=np.array([5.,5.]);MK=np.stack([(cv2.blur((np.linalg.norm((ab[i][...,1:]-mc)/cs,axis=-1)<3).astype(np.float32),(3,3))>.5) for i in UV]);fs=flowers(Pv,Cv,mc,np.maximum(R_['花びら'][1]['cs'],4.));t2=time.time()
fs,FF=allflowers(fs,MK);JF=[judge(p) for a in FF if a['s']>.9 for p in fpatch(a)];rep_('花びら（花ごと描いて）',JF,'花びら');pickle.dump((fs,FF),open('/tmp/fl_i2.pkl','wb'));print('%.0f s'%(time.time()-t2))

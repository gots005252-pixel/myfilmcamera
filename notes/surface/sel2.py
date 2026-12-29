exec(open('sel.py').read().split("    out('点ごと'")[0]+'''
    out('点ごと',np.zeros(len(lab),bool));A=n_*step**2*1e4;X=q['XS'];N=q['NS'];sp=np.zeros(K);fl=np.zeros(K)
    for p in range(K):
        m=lab==p;P=X[m]-X[m].mean(0);e=np.linalg.svd(P,full_matrices=False)[1]/np.sqrt(m.sum());fl[p]=e[2]/max(e[1],1e-6)   # 厚み÷幅：平らさ
    print('  面の平らさ（厚み÷幅）中央 %.3f、平面と判定 %d/%d'%(np.median(np.repeat(fl,n_)),(q['o'][q['big']]==1).sum(),K))
    for t in(.02,.05,.1): u=weak&(fl<t)[lab]&big;out('弱い所・平らさ %.2f 未満'%t,u);out('　かつ決める写真で負けない(z>-1)',u&~better(b,a,lab,K,0.,z=1)[lab])
''')

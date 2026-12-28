exec(open('/home/claude/shp/board.py').read().split("if __name__")[0])
z=np.zeros(len(X));sub=rng.choice(len(X),1800,False);er=[]
for rho in(None,2.5,1.8,1.4,1.1,.8): RHO=rho;er.append((light(nrm(z,z),I,sub)[1]*1e3,rho))
print('全部の点で距離を選ぶ',[(round(e,2),r) for e,r in er]);rho=min(er,key=lambda a:a[0])[1]
full=(I,W0,C,Vd)
def go(k,nm,rho=rho):
    global I,W0,C,Vd
    I,W0,C,Vd=[a[k] for a in full];p,q,E,e=run(I,rho);return score(p,q,nm),p,q
a=np.arange(len(n));H,p,q=go(a,'写真%d枚・距離は全点で選択'%len(n));pickle.dump((H,HT,p,q,sh),open('shp/board.pkl','wb'))
go(a[::2],'写真%d枚'%len(a[::2]));go(a[::4],'写真%d枚'%len(a[::4]));go(a,'光を無限遠と仮定',None)

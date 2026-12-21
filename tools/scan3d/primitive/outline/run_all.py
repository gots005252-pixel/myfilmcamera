import sys;sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
print('null p5/p50',null().round(3),flush=True)
R=[]
R.append(fit('枠（角丸の四角）',rrect,[67,58,100,104,12],2))
R.append(fit('網の縁の外周（円）',circle,[68,60,48],3))
R.append(fit('網の縁の内周（円）',circle,[68,60,43],3))
R.append(fit('センターキャップ（円）',circle,[68,61,11],-15))
for nm,xy in (('ボス左下',[29.5,98]),('ボス右下',[106,98.6]),('ボス左上',[29.5,22]),('ボス右上',[105.3,22.3])):
    R.append(fit(nm,circle,xy+[3.9],2))
xc=68.5
R.append(fit('ホーン外形（左右対称の多角形）',lambda p:poly(sympoly(p[1:],p[0])),[xc,24,118,26,147,25,177],6))
R.append(fit('ホーンの口（左右対称のくびれ多角形）',lambda p:poly(sympoly(p[1:],p[0])),[xc,14,121,7,147,15,174],1))
R.append(fit('お椀（鏡写しの楕円 2 つ）',ellpair,[xc,15.5,147,8,23],5))
json.dump(R,open('all_fit.json','w'),ensure_ascii=False,indent=0)

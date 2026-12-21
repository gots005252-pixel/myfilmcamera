import sys;sys.path.insert(0,__import__('os').path.dirname(__file__)+'/../reflect');sys.path.insert(0,__import__('os').path.dirname(__file__));from pfit import *
R=json.load(open('all_fit.json'))
R=[r for r in R if not r['name'].startswith(('枠','網の縁の内周'))]
R.insert(0,fit('枠（左右対称の面取り多角形）',lambda p:poly(sympoly(p[1:],p[0])),[68,45,5,53,13,53,100,33,113],3))
best=None
for r0 in (40,42,44,45):
    for h0 in (0,4,8):
        x=fit(f'網の縁の内周（円）r0={r0},h0={h0}',circle,[68,60,r0],h0)
        if best is None or x['cost']<best['cost']:best=x
best['name']='網の縁の内周（円）';R.insert(2,best)
json.dump(R,open('all_fit.json','w'),ensure_ascii=False,indent=0)

import sys; sys.path.insert(0,'/home/claude/an3')
from ana import *
side=sys.argv[1]
for nm in ('sgbm','sweepA','sweepB','sweepC','sweepD'):
    try: D=pickle.load(open((f'{nm.replace("sweep","sweep_"+side)}.pkl' if 'sweep' in nm else f'{nm}_{side}.pkl'),'rb'))
    except Exception as e: continue
    for i,M in enumerate(D['maps']):
        print(nm,i,{k:tuple(round(float(x),1) for x in v) for k,v in stats(M,D['x0'],D['y1'],D['res'],side).items()}, round(float(np.isfinite(M).mean()),2))

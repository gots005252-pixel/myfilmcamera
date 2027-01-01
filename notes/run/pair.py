import sys
def rd(d):
    L=[l.split('\t') for l in open(d+'/backtest/views.tsv').read().splitlines()];h=L[0];return {l[0]:dict(zip(h[1:],map(float,l[1:]))) for l in L[1:]}
import statistics as s,math
for a,b in zip(sys.argv[1::2],sys.argv[2::2]):
    A,B=rd(a),rd(b);o=[]
    for k in ('ncc','dE_gain','edge_px','edge_in'):
        d=[B[f][k]-A[f][k] for f in A if f in B];o.append('%s %+.4f±%.4f'%(k,s.mean(d),s.stdev(d)/math.sqrt(len(d))))
    print(a,'→',b,len(d),' '.join(o))

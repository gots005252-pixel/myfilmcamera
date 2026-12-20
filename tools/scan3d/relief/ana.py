import sys; sys.path.insert(0,'/home/claude/an3')
from common import *
import pickle
SIDE='front'
def regions(side):
    if side=='front':
        return {'dome':('c',-.02,.096,0,.009),'cone':('c',-.02,.096,.020,.040),'grille_ring':('c',-.02,.096,.043,.048),
                'horn':('r',-.035,-.005,.155,.20),'baffle':('r2',)}
    return {'duct':('c',-.0185,.17,0,.010),'duct_ring':('c',-.0185,.17,.016,.022),'terminal':('c',-.0185,.0675,0,.018),'terminal_cup_rim':('c',-.0185,.0675,.021,.026),'label':('r',-.035,-.002,.115,.135),'panel':('r2',)}
def mask(rg,X,Y):
    if rg[0]=='c': r=np.hypot(X-rg[1],Y-rg[2]); return (r>=rg[3])&(r<rg[4])
    if rg[0]=='r': return (X>=rg[1])&(X<=rg[2])&(Y>=rg[3])&(Y<=rg[4])
    if SIDE=='back': return ((X>-.075)&(X<-.055)&(Y>.06)&(Y<.15))|((X>.015)&(X<.035)&(Y>.06)&(Y<.15))
    return (((X<-.078)|(X>.033))&(Y>.04)&(Y<.15))
def stats(M,x0,y1,res,side):
    gh,gw=M.shape; X=x0+(np.arange(gw)+.5)*res; Y=y1-(np.arange(gh)+.5)*res; X,Y=np.meshgrid(X,Y)
    global SIDE; SIDE=side; out={}
    for k,rg in regions(side).items():
        m=mask(rg,X,Y); v=M[m]; ok=np.isfinite(v)
        if ok.sum()<5: out[k]=(np.nan,np.nan,1.0 if m.sum() else np.nan); continue
        vv=v[ok]; med=np.median(vv); mad=1.4826*np.median(np.abs(vv-med))
        out[k]=(med,mad,1-ok.mean())
    return out

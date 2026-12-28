import OpenEXR,numpy as np,os
def rd(p):
    c=p[:-4]+'.npy'
    if not os.path.exists(c):
        ch=OpenEXR.File(p).channels();a=[v.pixels for k,v in ch.items() if k.split('.')[-1] in('RGB','RGBA')]
        a=a[0][...,:3] if a else np.stack([next(v.pixels for k,v in ch.items() if k.split('.')[-1]==q) for q in 'RGB'],-1);np.save(c,a.astype(np.float32))
    return np.load(c)

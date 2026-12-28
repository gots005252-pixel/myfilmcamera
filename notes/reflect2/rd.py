import OpenEXR,numpy as np,os
def load(i,d='/home/claude/refl/in/'):
    c=d+'%02d.npz'%i
    if not os.path.exists(c):
        q={};[q.update({k.replace('ViewLayer.',''):v.pixels for k,v in p.channels.items()}) for p in OpenEXR.File(d+'%02d.exr'%i).parts];g=lambda n:np.stack([q[n+'.'+a] for a in 'XYZ'],-1);w=lambda a:np.stack([a[...,0],a[...,2],-a[...,1]],-1)
        np.savez(c,I=q['Combined'][...,:3].astype(np.float32),D=(q['Diffuse Color']*(q['Diffuse Direct']+q['Diffuse Indirect'])).astype(np.float32),S=(q['Glossy Color']*(q['Glossy Direct']+q['Glossy Indirect'])).astype(np.float32),X=w(g('Position')).astype(np.float32),N=w(g('Normal')).astype(np.float32),id=np.round(q['Object Index.X']).astype(np.int8));os.remove(d+'%02d.exr'%i)
    return dict(np.load(c))

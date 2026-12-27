"""
APK の dex で、2 つ組（long/double）のレジスタの読み出しが崩れている所を探す（ART の検証の一部を再現）。
R8 の不具合で実機だけ VerifyError になるのを、配る前に見つける（v0.114.0〜v0.123.0 で起きた）。1 か所でもあれば終了コード 1
  pip install androguard ; python3 tools/dexcheck.py app-release.apk
"""
import sys,zipfile,struct
from loguru import logger; logger.remove()
from androguard.core.dex import DEX
import re
W=('double','long')
def wide_dst(n): return n.startswith(('move-wide','move-result-wide','const-wide','aget-wide','iget-wide','sget-wide')) or (n.endswith(('-double','-long')) and n.startswith(('int-to','long-to','float-to','double-to','neg','not'))) or (re.match(r'(add|sub|mul|div|rem|and|or|xor|shl|shr|ushr)-(long|double)',n) is not None)
def regs(i):
    o=[]
    for t in i.get_output().split(', '):
        m=re.fullmatch(r'v(\d+)',t.strip())
        if not m: break
        o.append(int(m[1]))
    return o
def reads_wide(n,r):
    # 読む 2 つ組の先頭レジスタ
    if n.startswith('move-wide'): return [r[1]]
    if n.startswith('return-wide'): return [r[0]]
    if n.startswith(('aput-wide','iput-wide','sput-wide')): return [r[0]]
    if n.startswith(('cmpl-double','cmpg-double','cmp-long')): return r[1:3]
    m=re.match(r'(add|sub|mul|div|rem|and|or|xor|shl|shr|ushr)-(long|double)(/2addr)?',n)
    if m: 
        s=m[1] in('shl','shr','ushr'); q=r if m[3] else r[1:]; return q[:1] if s else q[:2]
    if n.startswith(('long-to','double-to','neg-long','neg-double','not-long')): return [r[1]]
    return []
def main(f):
    z=zipfile.ZipFile(f);bad=0;tot=0
    for d in [x for x in z.namelist() if re.match(r'classes\d*\.dex',x)]:
        D=DEX(z.read(d))
        for m in D.get_encoded_methods():
            c=m.get_code()
            if c is None: continue
            tot+=1;I={};p=0;order=[]
            for i in c.get_bc().get_instructions(): I[p]=i;order.append(p);p+=i.get_length()
            nr=c.get_registers_size();st=[None]*nr;k=nr-c.get_ins_size();de=m.get_descriptor()
            if not m.get_access_flags()&8: st[k]='s';k+=1
            for a in re.findall(r'\[*(?:L[^;]*;|[ZBSCIJFD])',de[1:de.index(')')].replace(' ','')):
                if a in('J','D'): st[k]='L';st[k+1]='H';k+=2
                else: st[k]='s';k+=1
            S={0:st};wl=[0];nx={order[q]:order[q+1] if q+1<len(order) else None for q in range(len(order))};err=set()
            while wl:
                a=wl.pop();s=list(S[a]);i=I[a];n=i.get_name();
                try:r=regs(i)
                except Exception:r=[]
                for v in reads_wide(n,r):
                    if v+1>=nr or s[v]!='L' or s[v+1]!='H': err.add((a,n,v,s[v],s[v+1] if v+1<nr else None))
                def setw(v): 
                    if s[v]=='H' and v: s[v-1]=None
                    if v+2<nr and s[v+1]=='L': s[v+2]=None
                    s[v]='L';s[v+1]='H'
                def sets(v):
                    if s[v]=='H' and v: s[v-1]=None
                    if s[v]=='L' and v+1<nr: s[v+1]=None
                    s[v]='s'
                if wide_dst(n) and r: setw(r[0])
                elif r and (n.startswith(('move','const','aget','iget','sget','new-','array-length','instance-of','cmp')) or re.match(r'(add|sub|mul|div|rem|and|or|xor|shl|shr|ushr|rsub|neg|not)-(int|float)',n) or n.endswith(('-int','-float','-byte','-char','-short')) and '-to-' in n): sets(r[0])
                out=[]
                if n.startswith('goto'): out=[a+i.get_ref_off()*2]
                elif n.startswith('if-'): out=[a+i.get_ref_off()*2,nx[a]]
                elif n.endswith('-switch'):
                    pay=I.get(a+i.get_ref_off()*2); out=[nx[a]]+([a+t*2 for t in pay.get_targets()] if pay is not None else [])
                elif n.startswith(('return','throw')): out=[]
                else: out=[nx[a]]
                for t in out:
                    if t is None or t not in I or I[t].get_name().endswith('payload'): continue
                    if t not in S: S[t]=list(s);wl.append(t)
                    else:
                        o=S[t];ch=False
                        for q in range(nr):
                            if o[q] is not None and o[q]!=s[q]: o[q]=None;ch=True
                        if ch: wl.append(t)
            # 収束した状態でだけ判定
            for a in S:
                i=I[a];n=i.get_name()
                try:r=regs(i)
                except Exception:continue
                e=[v for v in reads_wide(n,r) if v+1>=nr or S[a][v]!='L' or S[a][v+1]!='H']
                if e: bad+=1;print('  ',m.get_class_name(),m.get_name(),hex(a//2),n,r)
    print(f.split('/')[-1],'方法の数',tot,'崩れ',bad); return bad
sys.exit(1 if sum(main(f) for f in sys.argv[1:]) else 0)

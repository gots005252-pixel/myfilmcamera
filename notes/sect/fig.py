import re,numpy as np,matplotlib;matplotlib.use('Agg');import matplotlib.pyplot as plt;from matplotlib import font_manager as fm
f='/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc';fm.fontManager.addfont(f);plt.rcParams.update({'font.family':fm.FontProperties(fname=f).get_name(),'font.size':16,'axes.unicode_minus':False})
rows=['手すり前','手すり横','円柱','だ円0.7','8角','6角','4角'];lab=['実物 手前の手すり','実物 横の手すり','合成 円柱','合成 だ円','合成 8角柱','合成 6角柱','合成 4角柱'];F,A=plt.subplots(figsize=(11,8),constrained_layout=True);ok=n=0;ex={1:[0,0],2:[0,0]}
seen={}
for l in open('/home/claude/bar/a.log').read().splitlines()+open('/home/claude/bar/b.log').read().splitlines():
    v=dict((a,float(b)) for a,b in re.findall(r'(円柱|だ円0\.7|4角|6角|8角) (\d+\.\d+)',l));lv=int(re.search(r'粗さ(\d)',l)[1]);t=l.split()[0] if l.startswith('手') else re.search(r'正解 (\S+?)：',l)[1];x=min(v['4角'],v['6角'],v['8角'])-min(v['円柱'],v['だ円0.7']);y=rows.index(t);ro=y<4;n+=1;ok+=(x>0)==ro
    if not l.startswith('手'): ex[lv][0]+=min(v,key=v.get)==t;ex[lv][1]+=1
    j=seen.get(y,0);seen[y]=j+1;A.scatter(x,y+(j%9-4)*.06,s=95,color='#0f766e' if ro else '#c2410c',marker='o' if lv<2 else '^',alpha=.75)
A.axvline(0,color='#444',lw=2);A.set_yticks(range(7),lab);A.invert_yaxis();A.set_ylim(6.6,-.9);A.set_xlim(-12,21);A.grid(axis='x',alpha=.25);A.text(-6,-.55,'← 角柱が合う',ha='center',color='#c2410c');A.text(10,-.55,'丸い形が合う →',ha='center',color='#0f766e');A.set_xlabel('明るさを当てる誤差の差（角柱の最良 − 丸い形の最良）\n○ 出発点のずれ：小　△ ずれ：大');A.spines[['top','right']].set_visible(False)
print('丸/角',ok,n,'断面の種類',ex);F.savefig('/home/claude/円柱と角柱の判定.jpg',dpi=100)

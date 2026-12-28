import pickle,numpy as np,matplotlib;matplotlib.use('Agg');import matplotlib.pyplot as plt;from matplotlib import font_manager as fm
f='/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc';fm.fontManager.addfont(f);plt.rcParams.update({'font.family':fm.FontProperties(fname=f).get_name(),'font.size':15,'axes.unicode_minus':False})
H,HT,p,q,sh=pickle.load(open('/home/claude/shp/board.pkl','rb'))
F,A=plt.subplots(3,2,figsize=(12,14.5),gridspec_kw=dict(height_ratios=[1,1,1.15]),constrained_layout=True);e=[-114,114,74,-74]
for a,h,t in((A[0,0],HT,'合成の板：正解の高さ'),(A[0,1],H,'光り方だけから逆算した高さ')): im=a.imshow(h,cmap='RdBu_r',vmin=-1,vmax=1,extent=e);a.set_title(t);a.set_xlabel('mm')
F.colorbar(im,ax=A[0,:],label='高さ mm（±1で打ち切り）',shrink=.85)
x=np.linspace(-114,114,sh[1])
for a,z,t,l in((A[1,0],-38,'断面：0.6mmと0.2mmの凹凸',(-.9,.9)),(A[1,1],38,'断面：3mmの丘・0.18mmの波・3mmのくぼみ',(-3.6,3.6))):
    j=round((z+74)/2.5);a.plot(x,HT[j],color='#777',lw=5,alpha=.5,label='正解');a.plot(x,H[j],color='#c2410c',lw=2,label='逆算');a.set_ylim(*l);a.set_title(t);a.set_xlabel('mm');a.set_ylabel('高さ mm');a.legend(loc='upper right');a.grid(alpha=.25)
n=['円柱','だ円\n0.7倍','12角','8角','6角','4角']
for a,v,c,t in((A[2,0],[10.74,10.78,22.17,28.11,31.75,30.26],38.05,'実物：手前の手すり'),(A[2,1],[10.38,10.50,22.01,21.53,27.83,25.35],40.00,'実物：横の手すり')):
    b=a.bar(n,v,color=['#0f766e','#0f766e']+['#b8b8b8']*4,width=.65);a.bar_label(b,fmt='%.0f',padding=2);a.axhline(c,color='#c2410c',ls='--');a.text(5.4,c+.7,'明るさを入れ替えた対照（円柱）',ha='right',color='#c2410c',fontsize=13);a.set_ylim(0,46);a.set_title(fontsize=14,label=t+'\n別の写真を当てる誤差（小さいほど合う）');a.spines[['top','right']].set_visible(False)
F.savefig('/home/claude/光り方から形を逆算.jpg',dpi=100)

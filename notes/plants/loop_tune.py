import sys;sys.argv+=['1','0'];s=open('loop5.py').read();exec(s[:s.index("if __name__")])
if not os.path.exists('/tmp/st.pkl'):
    SAVE='/tmp/st.pkl';V_,F_=V0,F0;vw=views(V_,F_);mem={};V_,F_,PTS,ex=rnd3(V_,F_,vw,mem);print(ex);del vw
import pickle,gc;PTS,bad,ZR,SF=pickle.load(open('/tmp/st.pkl','rb'));gc.collect();Dn=full(PTS,8,5.);ref=SF|obj
for al,cut,ver in((.3,1.5,False),(.3,1.5,True),(.8,1.5,True),(.8,.7,True),(1.5,1.,True)):
    V,F=remake(Dn,ZR,SF,bad,al,cut,ver);vw=views(V,F);print('α%.1f 切り%.1f 見通し確認%d：一致 %.0f%% %s'%(al,cut,ver,agS(vw,ref),tru(V,F)),flush=True);del vw;gc.collect()

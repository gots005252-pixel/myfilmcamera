// 三角形の z バッファ（画素中心で判定）。tri: n×9 (u,v,z)×3。depth は W×H、初期値 1e9
#include <math.h>
void zbuf(const float*t,int n,float*d,int W,int H){
 for(int k=0;k<n;k++){const float*p=t+9*k;float x0=p[0],y0=p[1],z0=p[2],x1=p[3],y1=p[4],z1=p[5],x2=p[6],y2=p[7],z2=p[8];
  if(z0<=0||z1<=0||z2<=0)continue;
  float a=(x1-x0)*(y2-y0)-(x2-x0)*(y1-y0);if(fabsf(a)<1e-9f)continue;
  int xa=(int)floorf(fminf(x0,fminf(x1,x2))),xb=(int)ceilf(fmaxf(x0,fmaxf(x1,x2)));
  int ya=(int)floorf(fminf(y0,fminf(y1,y2))),yb=(int)ceilf(fmaxf(y0,fmaxf(y1,y2)));
  if(xa<0)xa=0;if(ya<0)ya=0;if(xb>W-1)xb=W-1;if(yb>H-1)yb=H-1;
  // 透視補正：1/z を線形補間
  float i0=1/z0,i1=1/z1,i2=1/z2;
  for(int y=ya;y<=yb;y++)for(int x=xa;x<=xb;x++){float px=x+.5f,py=y+.5f;
   float w0=((x1-px)*(y2-py)-(x2-px)*(y1-py))/a,w1=((x2-px)*(y0-py)-(x0-px)*(y2-py))/a,w2=1-w0-w1;
   if(w0<-1e-5f||w1<-1e-5f||w2<-1e-5f)continue;
   float z=1/(w0*i0+w1*i1+w2*i2);float*q=d+y*W+x;if(z<*q)*q=z;}}}

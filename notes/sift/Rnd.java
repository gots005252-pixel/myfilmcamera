import com.myfilmcamera.scan3d.*; import java.util.*; import java.security.*; import java.nio.*;
public class Rnd { static MessageDigest m; static void up(float[] x){ByteBuffer b=ByteBuffer.allocate(x.length*4);b.asFloatBuffer().put(x);m.update(b.array());}
 public static void main(String[] a) throws Exception { m=MessageDigest.getInstance("SHA-256"); int[][] z={{1280,960},{720,1281},{333,257},{40,40},{33,90},{1441,1079}}; long tot=0;
 var bl=ScanSift.class.getDeclaredMethod("blur$app",float[].class,int.class,int.class,double.class,int.class);
 for(int q=0;q<60;q++){ Random r=new Random(q); int w=z[q%6][0],h=z[q%6][1]; float[] g=new float[w*h]; int c=1+r.nextInt(9); float[] v=new float[(w/c+1)*(h/c+1)]; for(int i=0;i<v.length;i++)v[i]=q%5==0?r.nextInt(2):r.nextFloat();
  for(int y=0;y<h;y++)for(int x=0;x<w;x++)g[y*w+x]=(x>w*3/4)?0.5f:v[(y/c)*(w/c+1)+x/c];
  float[] roi=q%2==0?null:new float[]{w*.2f,h*.2f,w*.8f,h*.8f}; var f=ScanSift.INSTANCE.detect(g,w,h,q%3==0?800:5000,0.02,roi,0.005); up(f.getKp());up(f.getDes());tot+=f.getKp().length/2;
  for(int k=0;k<3;k++){int rr=1+r.nextInt(50); up((float[])bl.invoke(ScanSift.INSTANCE,g,w,h,rr/3.0,rr));} if(q%10==9)System.out.println(q+" "+tot+" "+HexFormat.of().formatHex(((MessageDigest)m.clone()).digest()).substring(0,24)); } } }

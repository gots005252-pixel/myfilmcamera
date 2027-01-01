import com.myfilmcamera.scan3d.*; import java.nio.file.*; import java.util.*; import java.security.*; import java.nio.*;
public class SB { public static void main(String[] a) throws Exception {
 int W=1280,H=960; String[] ns=new java.io.File("/home/claude/img").list(); Arrays.sort(ns); List<int[]> im=new ArrayList<>();
 for(String n:ns){byte[] b=Files.readAllBytes(Path.of("/home/claude/img/"+n)); int[] p=new int[W*H]; for(int i=0;i<p.length;i++)p[i]=(b[3*i]&255)<<16|(b[3*i+1]&255)<<8|(b[3*i+2]&255); im.add(p);}
 float[][] rois={null,{320,240,960,720}}; int R=Integer.parseInt(a[0]); double best=1e9;
 for(int r=0;r<R;r++){ long t=System.nanoTime(); for(int q=0;q<2;q++)for(int i=0;i<im.size();i++){ var f=ScanMatch.INSTANCE.extract(im.get(i),W,H,1280,0.02,rois[q]);
   if(r==0){ MessageDigest m=MessageDigest.getInstance("SHA-256"); int wk=0; for(var g:new ScanMatch.Features[]{f,f.getWeak()}){ if(g==null)continue; if(g!=f)wk=g.getCount(); for(float[] x:new float[][]{g.getKp(),g.getDes()}){ByteBuffer bb=ByteBuffer.allocate(x.length*4); bb.asFloatBuffer().put(x); m.update(bb.array());}}
    System.out.println(ns[i]+" "+q+" n="+f.getCount()+" weak="+wk+" "+HexFormat.of().formatHex(m.digest()).substring(0,24)); } }
  double s=(System.nanoTime()-t)/1e9/(2*im.size()); best=Math.min(best,s); }
 System.err.printf("best %.1f ms/image%n",best*1000); } }

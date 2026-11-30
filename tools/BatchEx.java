import com.blockbot.core.*; import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File; import java.util.*;
public class BatchEx { public static void main(String[] a) throws Exception {
  File[] fs=new File(a[0]).listFiles((d,n)->n.startsWith("a_")); Arrays.sort(fs);
  Vision.exclude = new int[]{Integer.parseInt(a[1]),Integer.parseInt(a[2]),Integer.parseInt(a[3]),Integer.parseInt(a[4])};
  for(File f: fs){ BufferedImage im=ImageIO.read(f); int w=im.getWidth(),h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w);
    Vision.Layout L=Vision.detect(px,w,h); if(L==null){System.out.println(f.getName()+" NO BOARD"); continue;}
    Vision.State s=Vision.read(px,w,h,L); System.out.println(f.getName()+" "+s.tray[0]+" | "+s.tray[1]+" | "+s.tray[2]+"  #"+Long.bitCount(s.board)); } } }

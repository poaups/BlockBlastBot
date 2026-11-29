import com.blockbot.core.*;
import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File; import java.util.*;
public class Batch { public static void main(String[] a) throws Exception {
  for (String dir : a) { File[] fs = new File(dir).listFiles((d,n)->n.startsWith("a_")||n.startsWith("f_")); Arrays.sort(fs);
    Map<String,Integer> cnt=new TreeMap<>(); int nob=0;
    StringBuilder seq=new StringBuilder();
    for (File f: fs) { BufferedImage im=ImageIO.read(f); int w=im.getWidth(),h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w);
      Vision.Layout L=Vision.detect(px,w,h); if(L==null){nob++; seq.append(f.getName()).append(":NOBOARD\n"); continue;}
      Vision.State s=Vision.read(px,w,h,L);
      String t=s.tray[0]+" | "+s.tray[1]+" | "+s.tray[2];
      seq.append(f.getName()).append(": ").append(t).append("  board#=").append(Long.bitCount(s.board)).append('\n');
      for(Piece p: s.tray) if(p!=null) cnt.merge(p.toString(),1,Integer::sum);
    }
    System.out.println("=== "+dir+" frames="+fs.length+" noBoard="+nob+" pieces seen="+cnt);
    if(a.length==1) System.out.print(seq);
  } } }

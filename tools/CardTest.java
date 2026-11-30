import com.blockbot.core.*; import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File; import java.util.*;
public class CardTest { public static void main(String[] a) throws Exception { int hits=0, tot=0; StringBuilder seq=new StringBuilder();
  for(String d: a){ File df=new File(d); File[] fs = df.isDirectory()? df.listFiles((x,n)->n.endsWith(".png")||n.endsWith(".jpg")) : new File[]{df}; Arrays.sort(fs);
    for(File f: fs){ if(f.getName().startsWith("sheet")) continue; BufferedImage im=ImageIO.read(f); int w=im.getWidth(),h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w);
      int[] r=Vision.findCardClose(px,w,h); tot++; if(r!=null){hits++; System.out.println(f.getPath()+" -> X at "+r[0]+","+r[1]);} } }
  System.out.println("found in "+hits+" of "+tot+" images"); } }

import com.blockbot.core.*; import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File;
public class Bubble { public static void main(String[] a) throws Exception {
  BufferedImage im=ImageIO.read(new File(a[0])); int w=im.getWidth(), h=im.getHeight(); int[] base=im.getRGB(0,0,w,h,null,0,w);
  // bubble as in the user's screenshot (scaled to this frame), then moved up by various amounts
  int bx0=0, bx1=(int)(840.0*w/1080), bh=(int)(129.0*h/2340);
  for (int y0 : new int[]{(int)(1593.0*h/2340), (int)(1500.0*h/2340), (int)(1400.0*h/2340), (int)(1200.0*h/2340)}) {
    int[] px=base.clone();
    for(int y=y0;y<y0+bh;y++) for(int x=bx0;x<bx1;x++) px[y*w+x]=0xFF333333;
    Vision.exclude=null; Vision.Layout L1=Vision.detect(px,w,h);
    Vision.exclude=new int[]{bx0,y0,bx1,y0+bh}; Vision.Layout L2=Vision.detect(px,w,h);
    System.out.printf("bubble y=%4d..%4d  without fix: %-40s with fix: %s%n", y0, y0+bh, L1==null?"NO BOARD":L1.toString(), L2==null?"NO BOARD":L2.toString());
  } } }

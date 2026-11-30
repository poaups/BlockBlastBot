import com.blockbot.core.*; import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File;
public class BoardEx { public static void main(String[] a) throws Exception { Vision.exclude=new int[]{0,700,405,810};
  for(String f: a){ BufferedImage im=ImageIO.read(new File(f)); int w=im.getWidth(),h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w);
  Vision.Layout L=Vision.detect(px,w,h); System.out.println(f+"\n"+Board.toString(Vision.readBoard(px,w,h,L))); } } }

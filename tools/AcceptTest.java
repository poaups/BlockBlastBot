import com.blockbot.core.*; import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.awt.Image; import java.io.File;
public class AcceptTest { public static void main(String[] a) throws Exception {
  for(String spec: a){ String[] p=spec.split("@"); BufferedImage im=ImageIO.read(new File(p[0])); double sc=p.length>1?Double.parseDouble(p[1]):1;
    if(sc!=1){ BufferedImage b=new BufferedImage((int)(im.getWidth()*sc),(int)(im.getHeight()*sc),BufferedImage.TYPE_INT_RGB); b.getGraphics().drawImage(im.getScaledInstance(b.getWidth(),b.getHeight(),Image.SCALE_SMOOTH),0,0,null); im=b; }
    int w=im.getWidth(),h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w); long t0=System.nanoTime(); int[] r=Vision.findAcceptButton(px,w,h); long ms=(System.nanoTime()-t0)/1000000;
    System.out.printf("%-18s %s (%d ms)%n", spec, r==null?"-":(r[2]==0?"ACCEPT":r[2]==1?"GOT IT":"RETRY")+" at "+r[0]+","+r[1], ms); } } }

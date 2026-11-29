import com.blockbot.core.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
public class VTest {
    public static void main(String[] a) throws Exception {
        for (String f : a) {
            BufferedImage im = ImageIO.read(new File(f));
            int w=im.getWidth(), h=im.getHeight();
            int[] px = im.getRGB(0,0,w,h,null,0,w);
            Vision.Layout L = Vision.detect(px,w,h);
            System.out.println("== "+f+" "+w+"x"+h+" "+L);
            if (L==null) continue;
            Vision.State s = Vision.read(px,w,h,L);
            System.out.println(s + "trayPitch="+String.format("%.1f",s.trayPitch));
            if (s.pieceCount()>0) System.out.println("best: "+new Solver().bestMove(s.board, s.tray));
        }
    }
}

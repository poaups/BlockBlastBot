import com.blockbot.core.*;
import java.util.*;

public class Sim {
    static List<Piece> SET = new ArrayList<>();
    static void add(String... r){ SET.add(Piece.of(r)); }
    static {
        add("X");
        add("XX"); add("X","X");
        add("XXX"); add("X","X","X");
        add("XXXX"); add("X","X","X","X");
        add("XXXXX"); add("X","X","X","X","X");
        add("XX","XX"); add("XXX","XXX","XXX"); add("XXX","XXX"); add("XX","XX","XX");
        add("XX","X."); add("XX",".X"); add("X.","XX"); add(".X","XX");
        add("X.","X.","XX"); add(".X",".X","XX"); add("XX","X.","X."); add("XX",".X",".X");
        add("XXX","X.."); add("XXX","..X"); add("X..","XXX"); add("..X","XXX");
        add("XXX",".X."); add(".X.","XXX"); add("X.","XX","X."); add(".X","XX",".X");
        add("XX.",".XX"); add(".XX","XX."); add("X.","XX",".X"); add(".X","XX","X.");
        add("XXX","X..","X.."); add("XXX","..X","..X"); add("X..","X..","XXX"); add("..X","..X","XXX");
        add("X.",".X"); add(".X","X.");
    }
    public static void main(String[] a){
        int games = a.length>0?Integer.parseInt(a[0]):20; int cap = a.length>1?Integer.parseInt(a[1]):3000;
        long seed0 = 1234;
        int[] res = new int[games]; long t0=System.currentTimeMillis(); long maxMs=0;
        for (int g=0; g<games; g++){
            Random rnd = new Random(seed0+g);
            Solver s = new Solver();
            long b=0; int rounds=0; long[] out=new long[1];
            outer:
            while (rounds<cap){
                Piece[] tray = new Piece[3];
                for(int i=0;i<3;i++) tray[i]=SET.get(rnd.nextInt(SET.size()));
                for(int k=0;k<3;k++){
                    long st=System.nanoTime();
                    Solver.Move m = s.bestMove(b, tray);
                    maxMs=Math.max(maxMs,(System.nanoTime()-st)/1000000);
                    if(m==null) break outer;
                    Piece p=tray[m.slot];
                    if((p.placements(b)>>> (m.row*8+m.col) &1)==0) throw new RuntimeException("bad move");
                    Board.place(b, p.mask<<(m.row*8+m.col), out); b=out[0];
                    tray[m.slot]=null;
                }
                rounds++;
            }
            res[g]=rounds;
        }
        Arrays.sort(res);
        System.out.println("rounds survived (sorted): "+Arrays.toString(res));
        System.out.println("median="+res[games/2]+" time="+(System.currentTimeMillis()-t0)+"ms maxMove="+maxMs+"ms");
    }
}

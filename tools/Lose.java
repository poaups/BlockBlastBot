import com.blockbot.core.*; import java.util.*;
public class Lose { public static void main(String[] x){ int G=30; int[] moves=new int[G];
  for(int g=0;g<G;g++){ Random rnd=new Random(g), r2=new Random(99+g); Solver ev=new Solver(); long b=0; int n=0; long[] out=new long[1];
    o: while(true){ Piece[] t=new Piece[3]; for(int i=0;i<3;i++) t[i]=Sim.SET.get(rnd.nextInt(Sim.SET.size()));
      for(int k=0;k<3;k++){ double best=-1e18; int bs=-1,bp=-1;
        for(int sl=0;sl<3;sl++){ if(t[sl]==null) continue; long st=t[sl].placements(b); while(st!=0){ int pos=Long.numberOfTrailingZeros(st); st&=st-1;
          int lines=Board.place(b,t[sl].mask<<pos,out); double sc=-ev.evaluate(out[0])-60*lines+r2.nextDouble()*3; if(sc>best){best=sc;bs=sl;bp=pos;} } }
        if(bs<0) break o; Board.place(b,t[bs].mask<<bp,out); b=out[0]; t[bs]=null; n++; } }
    moves[g]=n; }
  Arrays.sort(moves); System.out.println("lose mode: moves before game over (sorted) "+Arrays.toString(moves)); } }

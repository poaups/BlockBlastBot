import com.blockbot.core.*; import java.util.*;
public class StreakSim { public static void main(String[] a){
  for (double wb : new double[]{0, 10, 25, 50}) { int G=24; long rounds=0, moves=0, breaks=0, clears=0, streakMoves=0; int[] r=new int[G];
    for(int g=0;g<G;g++){ Random rnd=new Random(4242+g); Solver s=new Solver(); s.wStreakBreak=wb; long b=0; int since=3, n=0; long[] out=new long[1];
      o: while(n<1500*3){ Piece[] t=new Piece[3]; for(int i=0;i<3;i++) t[i]=Sim.SET.get(rnd.nextInt(Sim.SET.size()));
        for(int k=0;k<3;k++){ s.sinceClear=since; Solver.Move m=s.bestMove(b,t); if(m==null) break o;
          int lines=Board.place(b,t[m.slot].mask<<(m.row*8+m.col),out); b=out[0]; t[m.slot]=null; n++;
          if(lines>0){ clears++; since=0; } else if(since<3){ since++; if(since==3) breaks++; }
          if(since<3) streakMoves++; }
        rounds++; }
      r[g]=n/3; moves+=n; }
    Arrays.sort(r);
    System.out.printf("wStreakBreak=%4.0f  survival median=%d rounds | streak alive %.0f%% of moves | breaks per 100 moves=%.1f%n",
       wb, r[G/2], 100.0*streakMoves/moves, 100.0*breaks/moves); } } }

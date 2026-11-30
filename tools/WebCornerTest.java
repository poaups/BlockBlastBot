import com.blockbot.core.AdRules;
public class WebCornerTest { static int W=1080,H=2340,f=0;
  static void t(String n,boolean exp,boolean allow,String text,int l,int tp,int r,int b){
    int s=AdRules.cornerScore(text,null,null,true,true,allow,l,tp,r,b,W,H); boolean ok=(s>0)==exp; if(!ok)f++;
    System.out.printf("%-5s %-55s score=%d%n",ok?"ok":"FAIL",n,s);}
  public static void main(String[] a){
    t("tiny X in web end-card, top-right, after 6 s",true,true,null,990,90,1060,160);
    t("same before 6 s",false,false,null,990,90,1060,160);
    t("tiny X top-left web",true,true,"×",20,90,90,160);
    t("whatnot logo (web, top-left, wide)",false,true,null,55,120,600,230);
    t("Google Play badge (web)",false,true,"Google Play",120,1140,330,1210);
    t("Télécharger maintenant (web)",false,true,"Télécharger maintenant",150,1290,560,1360);
    t("tiny element mid-screen (web)",false,true,null,500,900,560,960);
    t("tiny '▶| Google Play' text in web",false,true,"Google Play",20,150,140,175);
    System.out.println(f==0?"ALL OK":f+" FAILURES"); } }

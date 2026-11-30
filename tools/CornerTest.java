import com.blockbot.core.AdRules;
public class CornerTest { static int W=1080,H=2340,f=0;
  static void t(String n,boolean exp,String text,String desc,boolean click,boolean web,int l,int tp,int r,int b){
    int s=AdRules.cornerScore(text,desc,null,click,web,l,tp,r,b,W,H); boolean ok=(s>0)==exp; if(!ok)f++;
    System.out.printf("%-5s %-50s score=%d%n",ok?"ok":"FAIL",n,s);}
  public static void main(String[] a){
    t("▶| Google Play pill (screenshot)",true,null,null,true,false,45,213,295,273);
    t("same pill but inside the ad's web content",false,null,null,true,true,45,213,295,273);
    t("unnamed X top-right",true,null,null,true,false,960,120,1050,210);
    t("pause icon top-right",false,null,"Pause",true,false,860,110,940,190);
    t("sound icon",false,null,"Mute",true,false,970,110,1050,190);
    t("app logo 178px tall top-left",false,null,null,true,false,55,132,233,310);
    t("'Continue' middle of screen",false,"Continue",null,true,false,550,400,740,480);
    t("Installer button",false,"Installer",null,true,false,680,2100,1000,2210);
    t("not clickable icon",false,null,null,false,false,45,213,295,273);
    t("info (i) bottom-left",false,null,null,true,false,0,2290,50,2340);
    System.out.println(f==0?"ALL OK":f+" FAILURES"); } }

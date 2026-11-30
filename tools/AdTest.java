import com.blockbot.core.AdRules;
public class AdTest { static int W=1080,H=2340; static int fails=0;
  static void t(String label, int expectSign, String text, String desc, String id, int bw, int bh){
    int s=AdRules.score(text,desc,id,bw,bh,W,H); boolean ok = expectSign>0 ? s>0 : s==0;
    if(!ok) fails++; System.out.printf("%-5s %-45s score=%d%n", ok?"ok":"FAIL", label, s); }
  public static void main(String[] a){
    t("AdMob close desc", 1, null,"Interstitial close button",null,96,96);
    t("Play sheet X (Fermer)", 1, null,"Fermer",null,120,120);
    t("Play sheet X (Close)", 1, null,"Close",null,120,120);
    t("'Close' text top-left (screenshot)", 1, "Close",null,null,200,80);
    t("X glyph", 1, "×",null,null,90,90);
    t("id close_button", 1, null,null,"com.applovin:id/close_button",90,90);
    t("Skip video", 1, "Skip Video",null,null,220,90);
    t("Passer", 1, "Passer",null,null,200,90);
    t("Close video (rewarded confirm)", 1, "Close Video",null,null,300,100);
    t("Installer (big blue)", -1, "Installer",null,null,940,110);
    t("Installer small", -1, "Installer",null,null,300,100);
    t("Install now", -1, "Install now",null,null,300,100);
    t("Open", -1, "Open",null,null,200,90);
    t("Ouvrir", -1, "Ouvrir",null,null,200,90);
    t("Learn more", -1, "Learn more",null,null,300,90);
    t("Resume / continue watching", -1, "Resume",null,null,200,90);
    t("Close but huge area", -1, null,"close",null,1080,2000);
    t("pause icon", -1, null,"Pause",null,90,90);
    t("sound icon", -1, null,"Mute",null,90,90);
    t("game text Fermeture? (no)", -1, "Ma ferme",null,null,200,90);
    t("Telecharger", -1, "Télécharger",null,null,300,90);
    t("Watch ad for reward", -1, "Watch ad to revive",null,null,300,90);
    t("empty", -1, null,null,null,90,90);
    System.out.println(fails==0? "ALL OK" : fails+" FAILURES"); } }

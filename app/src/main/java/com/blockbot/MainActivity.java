package com.blockbot;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/** Setup screen: explains the steps and opens the right system settings. */
public class MainActivity extends Activity {
    private TextView state;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 2, pad, pad);
        root.setBackgroundColor(0xFF1B2347);

        TextView title = text("Block Blast Bot " + BuildConfig.VERSION_TAG, 26, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        state = text("", 15, 0xFFFFD54F);
        state.setPadding(0, pad, 0, pad);
        root.addView(state);

        root.addView(text(
                "1. Appuie sur « Activer le bot » puis active « Block Blast Bot » dans Accessibilité.\n" +
                "   Si l'interrupteur est grisé : bouton « Autoriser » ci-dessous → ⋮ (en haut à droite) " +
                "→ « Autoriser les paramètres restreints », puis recommence.\n\n" +
                "2. Ouvre Block Blast et lance une partie (en mode portrait).\n\n" +
                "3. Appuie sur « ▶ START » dans la petite bulle noire. Les premiers coups sont un peu plus " +
                "lents : le bot garde le doigt sur la pièce un instant pour mesurer sa visée (« mesure »), une fois par taille de pièce.\n\n" +
                "Tu peux déplacer la bulle en glissant sur son texte. « ■ STOP » pour arrêter.\n\n" +
                "💀 : mode perdre. Le bot joue le pire coup à chaque fois pour finir la partie vite " +
                "(rappuie pour revenir au mode normal).\n\n" +
                "En mode normal, après un GAME OVER le bot appuie sur RETRY et rejoue tout seul. " +
                "🔥 dans la bulle = série (streak) en cours : il essaie de casser une ligne au moins tous les 3 coups.\n\n" +
                "Fenêtres du jeu avec une croix (ex. « Your Rank ») : le bot appuie sur la croix, jamais sur « Watch ad ».\n" +
                "✖ dans la bulle : ferme complètement le bot.",
                15, 0xFFE0E0E0));

        root.addView(button("Activer le bot (Accessibilité)", () ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        root.addView(button("Autoriser (paramètres restreints)", () -> {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        }));
        root.addView(button("✖ Fermer le bot (le désactive complètement)", () -> {
            BotService s = BotService.instance;
            if (s != null) s.quit();
            Toast.makeText(this, "Bot fermé", Toast.LENGTH_SHORT).show();
            finish();
        }));
        root.addView(button("Refaire la calibration", () -> {
            BotService s = BotService.instance;
            if (s != null) s.resetCalibration();
            else {
                SharedPreferences.Editor e = getSharedPreferences("bot", MODE_PRIVATE).edit();
                for (int n = 1; n <= 5; n++) e.remove("v4kx" + n).remove("v4ky" + n).remove("v4ox" + n).remove("v4oy" + n);
                e.apply();
            }
            Toast.makeText(this, "Calibration réinitialisée", Toast.LENGTH_SHORT).show();
        }));

        // speed setting: pause after each move
        final SharedPreferences prefs = getSharedPreferences("bot", MODE_PRIVATE);
        final TextView speed = text("", 14, Color.WHITE);
        speed.setPadding(0, pad, 0, 0);
        root.addView(speed);
        SeekBar bar = new SeekBar(this);
        bar.setMax(1470);
        int cur = prefs.getInt("delay4", 60);
        bar.setProgress(cur - 30);
        speed.setText("Pause après chaque coup : " + cur + " ms");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                int ms = v + 30;
                speed.setText("Pause après chaque coup : " + ms + " ms");
                prefs.edit().putInt("delay4", ms).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(bar);

        root.addView(text("\nAstuce : si le bot rate souvent ses pièces, augmente la pause et refais la calibration.",
                13, 0xFFB0B8E0));

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        state.setText(BotService.instance != null
                ? "✅ Bot actif. Ouvre Block Blast et appuie sur ▶ START."
                : "❌ Bot pas encore activé dans Accessibilité.");
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (10 * getResources().getDisplayMetrics().density);
        b.setLayoutParams(lp);
        return b;
    }
}

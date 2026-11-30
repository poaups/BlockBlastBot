package com.blockbot.core;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Decides whether an on-screen button (read through Accessibility) is an ad's close/skip
 * button. Pure Java so it can be tested off the phone.
 *
 * Safety first: anything that looks like "install / open / download / learn more" is refused,
 * and so is any big area (the clickable surface of an ad). A close button is small.
 */
public final class AdRules {
    private AdRules() {}

    /** Higher = better close button. 0 = not a close button, never click. */
    public static int score(String text, String desc, String viewId,
                            int bw, int bh, int screenW, int screenH) {
        String t = norm(text), d = norm(desc), id = norm(viewId);
        String all = (t + " " + d + " " + id).trim();
        if (all.isEmpty()) return 0;
        if (bw <= 0 || bh <= 0) return 0;
        // a close button is small: refuse large areas (ad surface, banners, store buttons)
        if (bw > screenW * 0.45 || bh > screenH * 0.12) return 0;
        for (String bad : FORBIDDEN) if (all.contains(bad)) return 0;

        int s = 0;
        // the "X" glyph alone
        for (String x : X_GLYPHS) if (t.equals(x) || d.equals(x)) s = Math.max(s, 6);
        for (String w : CLOSE_WORDS) if (t.contains(w) || d.contains(w)) s = Math.max(s, 5);
        for (String w : CLOSE_IDS) if (id.contains(w)) s = Math.max(s, 4);
        for (String w : SKIP_WORDS) if (t.contains(w) || d.contains(w) || id.contains(w)) s = Math.max(s, 3);
        if (s == 0) return 0;
        // prefer the usual places: top corners
        boolean small = bw < screenW * 0.25 && bh < screenH * 0.08;
        if (small) s += 1;
        return s;
    }

    /** Lower-case, accents removed, trimmed. */
    static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).trim();
    }

    static final String[] X_GLYPHS = {"x", "×", "✕", "✖", "╳", "⨯", "✗", "✘"};

    static final String[] CLOSE_WORDS = {
            "close", "fermer", "dismiss", "schliessen", "cerrar", "chiudi", "fechar",
            "close ad", "close video", "fermer la publicite", "quitter la pub"};

    static final String[] CLOSE_IDS = {
            "close", "dismiss", "btn_x", "ic_x", "iv_x", "cancel_button"};

    static final String[] SKIP_WORDS = {
            "skip", "passer", "ignorer", "skip ad", "skip video", "skip_button"};

    /** Never click buttons containing these (they open the store / browser / buy something). */
    static final String[] FORBIDDEN = {
            "install", "download", "telecharg", "ouvrir", "open", "learn more", "en savoir",
            "visit", "visiter", "obtenir", "get it", "get now", "play now", "jouer maintenant",
            "jouer", "acheter", "buy", "purchase", "abonner", "subscribe", "shop", "boutique",
            "mettre a jour", "update", "continuer a regarder", "resume", "reprendre",
            "watch", "regarder", "reward", "recompense", "claim", "recuperer"};
}

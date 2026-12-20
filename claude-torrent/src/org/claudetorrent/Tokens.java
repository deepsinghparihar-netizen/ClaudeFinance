package org.claudetorrent;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;

/** Claude's colours and type, as used in the Ink Launcher: warm neutrals and clay on true black. */
final class Tokens {
    static final int BLACK = 0xFF000000;
    static final int CARD = 0xFF1C1B19;        // sheets and cards
    static final int ELEVATED = 0xFF262624;    // pressed and selected rows
    static final int BORDER = 0xFF2A2927;      // dividers and bar tracks
    static final int CHIP_LINE = 0xFF393937;   // thin control borders
    static final int BOX = 0xFF242422;         // the search box
    static final int BTN = 0xFF30302E;
    static final int CLAY = 0xFFD97757;        // the one key action; rare
    static final int CLAY_PRESSED = 0xFFBA5B3C;
    static final int CLAY_SOFT = 0xFF2B1D17;
    static final int ON_CLAY = 0xFFFFFBF5;
    static final int TEXT = 0xFFF4F3EE;
    static final int NAME = 0xFFE0DED5;
    static final int SECONDARY = 0xFFA5A49A;
    static final int MUTED = 0xFF7D7B74;
    static final int HINT = 0xFF8F8D86;
    static final int SAGE = 0xFF9CBF9F;        // good news, never louder than the text
    static final int KRAFT = 0xFFD4A27F;       // a caution
    static final int RED = 0xFFE0604F;         // something is wrong

    private static Typeface serifFile;
    private static Typeface sans;
    private static float density = 1;

    static void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        if (sans == null) {
            Typeface t = Typeface.create("google-sans", Typeface.NORMAL);
            sans = t == null ? Typeface.DEFAULT : t;
        }
    }

    static int dp(float v) {
        return Math.round(v * density);
    }

    /** The serif for titles and names. Source Serif 4 from the app's assets, or the system serif. */
    static Typeface serif(Context c, int weight, float sizeSp) {
        String key = weight + "/" + sizeSp;
        Typeface cached = SERIFS.get(key);
        if (cached != null) return cached;
        Typeface made = buildSerif(c, weight, sizeSp);
        SERIFS.put(key, made);
        return made;
    }

    private static final java.util.HashMap<String, Typeface> SERIFS = new java.util.HashMap<>();

    private static Typeface buildSerif(Context c, int weight, float sizeSp) {
        try {
            return new Typeface.Builder(c.getAssets(), "fonts/serif.ttf")
                    .setFontVariationSettings("'wght' " + weight + ", 'opsz' " + Math.max(8, Math.min(60, sizeSp)))
                    .build();
        } catch (Throwable e) {
            if (serifFile == null) serifFile = Typeface.SERIF;
            return serifFile;
        }
    }

    static Typeface sans(int weight) {
        if (android.os.Build.VERSION.SDK_INT >= 28) return Typeface.create(sans, weight, false);
        return Typeface.create(sans, weight >= 500 ? Typeface.BOLD : Typeface.NORMAL);
    }

    static GradientDrawable round(int fill, float radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    /** A background that shows the pressed colour under the finger. */
    static StateListDrawable pressable(int normal, int pressed, float radiusDp, int stroke) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_pressed}, round(pressed, radiusDp, stroke));
        s.addState(new int[] {}, round(normal, radiusDp, stroke));
        return s;
    }

    static String size(long bytes) {
        if (bytes < 0) return "";
        if (bytes < 1024) return bytes + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        do {
            v /= 1024;
            i++;
        } while (v >= 1024 && i < 3);
        return (v >= 100 || i == 0 ? String.format(java.util.Locale.UK, "%.0f", v) : String.format(java.util.Locale.UK, "%.1f", v)) + " " + u[i];
    }

    static String count(long n) {
        if (n < 1000) return String.valueOf(n);
        if (n < 1000000) return String.format(java.util.Locale.UK, "%.1fk", n / 1000.0);
        return String.format(java.util.Locale.UK, "%.1fm", n / 1000000.0);
    }

    static String duration(long seconds) {
        if (seconds < 0) return "";
        if (seconds < 60) return seconds + " s left";
        if (seconds < 3600) return seconds / 60 + " min left";
        if (seconds < 86400) return seconds / 3600 + " h " + (seconds % 3600) / 60 + " min left";
        return seconds / 86400 + " d " + (seconds % 86400) / 3600 + " h left";
    }
}

package com.inkcraft.onyx.pen.data;

import android.graphics.Color;

import com.inkcraft.onyx.R;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 16-color Boox-inspired ink & highlighter palette (2 rows x 8 columns):
 *  - Row 1: Monochrome grays (Black, Dark, Gray, Light, White) + Red, Green, Blue.
 *  - Row 2: Highlighters & vibrant accents (Cyan, Pink, Orange, Yellow, Forest, Purple, Sky, Coral).
 *
 * Includes E-Ink visibility mapping for Markers/Highlighters: bright colors like Yellow (#FFFFEB3B)
 * render slightly darker on monochrome E-Ink displays so highlights stand out clearly over black ink,
 * while exporting in full vibrant true color to PDF and PNG!
 */
public enum StrokeColor {

    // Row 1 (Monochrome + Primary)
    BLACK(0xFF000000, R.string.black),
    DARK_GRAY(0xFF424242, R.string.dark_gray_color),
    MEDIUM_GRAY(0xFF7A7A7A, R.string.medium_gray),
    LIGHT_GRAY(0xFFBFBFBF, R.string.light_gray),
    WHITE(0xFFFFFFFF, R.string.white_ink),
    RED(0xFFE53935, R.string.red),
    GREEN(0xFF2E7D32, R.string.green),
    BLUE(0xFF0D47A1, R.string.blue),

    // Row 2 (Highlighters & Vibrant Accents)
    CYAN(0xFF00E5FF, R.string.cyan),
    MAGENTA(0xFFE040FB, R.string.magenta),
    ORANGE(0xFFFF9800, R.string.orange),
    YELLOW(0xFFFFEB3B, R.string.yellow),
    FOREST(0xFF1B5E20, R.string.forest),
    PURPLE(0xFF7B1FA2, R.string.purple),
    SKY(0xFF03A9F4, R.string.sky),
    CORAL(0xFFFF5722, R.string.coral);

    public static final List<StrokeColor> LIST = Arrays.asList(values());

    private final int value;
    private final int textResId;

    StrokeColor(int value, int textResId) {
        this.value = value;
        this.textResId = textResId;
    }

    public int getValue() {
        return value;
    }

    public int getTextResId() {
        return textResId;
    }

    public static String formatHex(int color) {
        return String.format(Locale.US, "#%08X", color);
    }

    /**
     * Maps bright chromatic highlighter colors (such as Yellow, Cyan, Sky, Orange) to a clearly
     * visible medium-gray shade on monochrome Carta 1200 E-Ink displays (just like Boox Notes),
     * while preserving the true RGB color in the stroke data for full-color PDF / PNG export.
     */
    public static int toEinkDisplayColor(int trueColor, boolean isMarker) {
        if (!isMarker) {
            return trueColor;
        }
        int r = (trueColor >> 16) & 0xFF;
        int g = (trueColor >> 8) & 0xFF;
        int b = trueColor & 0xFF;
        int maxC = Math.max(r, Math.max(g, b));
        int minC = Math.min(r, Math.min(g, b));
        int sat = maxC - minC;

        // Pure grayscale / white markers keep their explicit chosen shade
        if (sat < 24) {
            return trueColor;
        }

        // Perceptual luminance (0..255). Yellow (#FFFFEB3B) is ~224 (near-invisible on mono E-Ink).
        float lum = 0.299f * r + 0.587f * g + 0.114f * b;
        if (lum > 142f) {
            // Compress bright highlighter luminance [142..255] into clearly visible gray [138..162]
            // so Yellow renders as a crisp ~#9F9F9F highlight on Go 10.3 while text stays pitch black!
            float t = Math.min(1f, (lum - 142f) / 113f);
            int gray = Math.round(138f + t * 24f) & 0xFF;
            return (trueColor & 0xFF000000) | (gray << 16) | (gray << 8) | gray;
        }
        return trueColor;
    }

    public static StrokeColor find(int value) {
        for (StrokeColor strokeColor : values()) {
            if (strokeColor.value == value) {
                return strokeColor;
            }
        }
        int r = (value >> 16) & 0xFF;
        int g = (value >> 8) & 0xFF;
        int b = value & 0xFF;
        StrokeColor best = BLACK;
        int bestDist = Integer.MAX_VALUE;
        for (StrokeColor c : values()) {
            int dr = r - ((c.value >> 16) & 0xFF);
            int dg = g - ((c.value >> 8) & 0xFF);
            int db = b - (c.value & 0xFF);
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                best = c;
            }
        }
        return best;
    }
}

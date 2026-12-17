package com.inkcraft.onyx.pen.data;

import android.graphics.Color;

import com.inkcraft.onyx.R;

import java.util.Arrays;
import java.util.List;

/**
 * Rich E-Ink grayscale + accent ink color palette.
 * Grayscale shades are carefully spaced across 16-level Carta 1200 luminance levels;
 * accent colors render as distinct grays on E-Ink and export in full color to PDF/PNG.
 */
public enum StrokeColor {

    BLACK(Color.BLACK, R.string.black),
    CHARCOAL(0xFF2A2A2A, R.string.charcoal),
    DARK_GRAY(0xFF4F4F4F, R.string.dark_gray_color),
    MEDIUM_GRAY(0xFF7A7A7A, R.string.medium_gray),
    SILVER_GRAY(0xFFA6A6A6, R.string.silver_gray),
    LIGHT_GRAY(0xFFD0D0D0, R.string.light_gray),
    WHITE(Color.WHITE, R.string.white_ink),
    BLUE(0xFF000084, R.string.blue),
    RED(0xFFD93025, R.string.red),
    GREEN(0xFF008A2E, R.string.green),
    ORANGE(0xFFD97706, R.string.orange),
    PURPLE(0xFF6D28D9, R.string.purple);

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

    public static StrokeColor find(int value) {
        for (StrokeColor strokeColor : values()) {
            if (strokeColor.value == value) {
                return strokeColor;
            }
        }
        // Fallback nearest match for legacy saved colors (e.g. old #404040 / #FF6163 / #00B036)
        int r = Color.red(value);
        int g = Color.green(value);
        int b = Color.blue(value);
        StrokeColor best = BLACK;
        int bestDist = Integer.MAX_VALUE;
        for (StrokeColor c : values()) {
            int dr = r - Color.red(c.value);
            int dg = g - Color.green(c.value);
            int db = b - Color.blue(c.value);
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                best = c;
            }
        }
        return best;
    }
}

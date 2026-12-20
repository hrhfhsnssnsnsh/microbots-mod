package com.hamada.microbots;

import net.minecraft.util.math.Vec3d;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public enum Shape {
    FOLLOW("بتمشي وراك", "follow", "اتبعني", "ورايا"),
    CLOUD("سحابة بتلف حواليك", "cloud", "سحابة"),
    SHIELD("درع قبة", "shield", "dome", "درع", "قبة"),
    WALL("حيطة قدامك", "wall", "حيطة", "جدار"),
    TORNADO("إعصار", "tornado", "اعصار", "إعصار"),
    WINGS("أجنحة", "wings", "جناح", "اجنحة", "أجنحة"),
    BRIDGE("كوبري", "bridge", "كوبري", "جسر"),
    STRIKE("هجوم", "strike", "attack", "هاجم", "اضرب", "هجوم"),
    // Special commands handled by Swarm (they have no formation of their own)
    DRAW("وضع الرسم", "draw", "wand", "ارسم", "رسم", "قلم", "عصاية"),
    CLEAR("مسح الرسمة", "clear", "امسح", "مسح");

    public final String label;
    private final String[] words;

    Shape(String label, String... words) {
        this.label = label;
        this.words = words;
    }

    /** Finds a shape from free text (English or Egyptian Arabic). */
    public static Shape fromText(String text) {
        String t = text.toLowerCase(Locale.ROOT).trim();
        for (Shape s : values()) {
            for (String w : s.words) {
                if (t.contains(w)) return s;
            }
        }
        return null;
    }

    public static List<String> names() {
        return Arrays.stream(values()).map(s -> s.name().toLowerCase(Locale.ROOT)).toList();
    }

    private static double frac(double x) {
        return x - Math.floor(x);
    }

    /**
     * Target position for bot number i out of n.
     * f = player's feet, fwd/right = horizontal look basis, t = tick counter,
     * strike = position of the attacked entity (only used by STRIKE).
     */
    public Vec3d target(int i, int n, Vec3d f, Vec3d fwd, Vec3d right, long t, Vec3d strike) {
        double u = (i + 0.5) / n;
        double g = i * 2.399963; // golden angle

        switch (this) {
            case CLOUD -> {
                double a = g + t * 0.06 * (1 + (i % 3) * 0.4);
                double r = 1.0 + 0.9 * frac(i * 0.37);
                double h = 0.2 + 1.9 * frac(i * 0.618);
                return f.add(Math.cos(a) * r, h + Math.sin(t * 0.1 + i) * 0.12, Math.sin(a) * r);
            }
            case SHIELD -> {
                double phi = Math.acos(1 - u); // upper hemisphere
                double th = g + t * 0.03;
                double r = 2.3 + Math.sin(t * 0.1 + i) * 0.05;
                return f.add(Math.sin(phi) * Math.cos(th) * r, Math.cos(phi) * r, Math.sin(phi) * Math.sin(th) * r);
            }
            case WALL -> {
                int cols = 20;
                int col = i % cols, row = i / cols;
                double wave = Math.sin(t * 0.15 + col * 0.5) * 0.08;
                return f.add(fwd.multiply(3.0 + wave))
                        .add(right.multiply((col - (cols - 1) / 2.0) * 0.3))
                        .add(0, 0.2 + row * 0.3, 0);
            }
            case TORNADO -> {
                double h = u * 6.0;
                double r = 0.4 + u * 2.2;
                double a = u * 18 + t * 0.35 + (i % 2) * Math.PI;
                return f.add(fwd.multiply(4.5)).add(Math.cos(a) * r, h, Math.sin(a) * r);
            }
            case WINGS -> {
                double side = (i & 1) == 0 ? 1 : -1;
                double k = ((i >> 1) + 0.5) / (n / 2.0);
                double flap = Math.sin(t * 0.18) * k * 0.9;
                double x = side * (0.35 + k * 3.2);
                double y = 1.5 + Math.sin(k * Math.PI) * 1.1 - k * 0.5 + flap
                        + (frac(i * 0.37) - 0.5) * 0.9 * (1 - k * 0.6);
                double z = -0.45 - k * 0.5;
                return f.add(right.multiply(x)).add(fwd.multiply(z)).add(0, y, 0);
            }
            case BRIDGE -> {
                double along = 1 + u * 16;
                double lateral = (frac(i * 0.618) - 0.5) * 3.0;
                double y = -0.7 + Math.sin(t * 0.2 + i) * 0.15;
                return f.add(fwd.multiply(along)).add(right.multiply(lateral)).add(0, y, 0);
            }
            case STRIKE -> {
                if (strike == null) return CLOUD.target(i, n, f, fwd, right, t, null);
                double a = g + t * 0.55;
                double r = 0.7 + 0.5 * Math.sin(i * 1.7 + t * 0.2);
                double h = (frac(i * 0.37) - 0.5) * 1.6;
                return strike.add(Math.cos(a) * r, h, Math.sin(a) * r);
            }
        }
        return f;
    }
}

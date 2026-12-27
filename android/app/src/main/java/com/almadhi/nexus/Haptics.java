package com.almadhi.nexus;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/** The phone's own short ticks (like the Samsung keyboard) instead of switching the motor on for a few milliseconds. */
final class Haptics {
    private static final float[] LV = {.12f, .2f, .3f, .42f, .56f, .7f, .85f, 1f};   /* Feather … Max */
    private static final int T = VibrationEffect.Composition.PRIMITIVE_TICK, C = VibrationEffect.Composition.PRIMITIVE_CLICK;
    private final Vibrator v;
    private final boolean fine;

    @SuppressWarnings("deprecation") Haptics(Context c) {
        v = Build.VERSION.SDK_INT >= 31 ? c.getSystemService(VibratorManager.class).getDefaultVibrator() : (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
        fine = v != null && v.areAllPrimitivesSupported(T, C);
    }
    boolean has() { return v != null && v.hasVibrator(); }

    void play(String k, int level) {
        if (!has()) return;
        float s = LV[Math.max(0, Math.min(7, level))]; VibrationEffect e;
        if (fine) {
            VibrationEffect.Composition c = VibrationEffect.startComposition();
            switch (k) {
                case "key": c.addPrimitive(T, s * .8f); break;
                case "select": c.addPrimitive(T, s * .9f); break;
                case "heavy": c.addPrimitive(C, s); break;
                case "success": c.addPrimitive(T, s).addPrimitive(C, s, 70); break;
                case "warning": c.addPrimitive(C, s).addPrimitive(C, s, 90); break;
                case "error": c.addPrimitive(C, s).addPrimitive(C, s, 70).addPrimitive(C, s, 70); break;
                default: c.addPrimitive(level > 4 ? C : T, s);
            }
            e = c.compose();
        } else e = VibrationEffect.createPredefined(level < 4 ? VibrationEffect.EFFECT_TICK : level < 6 ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_HEAVY_CLICK);
        v.cancel();      /* a new tap replaces the one before it: never two on top of each other */
        v.vibrate(e);
        Hooks.log("tick " + k + " " + level);
    }
}

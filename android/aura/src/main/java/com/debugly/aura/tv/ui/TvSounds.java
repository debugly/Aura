package com.debugly.aura.tv.ui;

import android.content.Context;
import android.media.AudioManager;
import android.media.SoundPool;
import android.provider.Settings;

import com.debugly.aura.R;

/**
 * Subtle tvOS navigation sound effects for TV browsing screens,
 * ported from pengchujin/aerial-tv lite/Sounds.kt (MIT License).
 */
public final class TvSounds {

    private static SoundPool sPool;
    private static int sMoveId;
    private static int sSelectId;
    private static int sBackId;
    private static boolean sInitialized = false;

    private TvSounds() {
    }

    @SuppressWarnings("deprecation")
    public static synchronized void init(Context ctx) {
        if (sInitialized || ctx == null) return;
        sInitialized = true;
        try {
            Context app = ctx.getApplicationContext();
            sPool = new SoundPool(3, AudioManager.STREAM_SYSTEM, 0);
            sMoveId = sPool.load(app, R.raw.ui_move, 1);
            sSelectId = sPool.load(app, R.raw.ui_select, 1);
            sBackId = sPool.load(app, R.raw.ui_back, 1);
        } catch (Throwable ignored) {
            sPool = null;
        }
    }

    private static boolean isSystemEffectsEnabled(Context ctx) {
        try {
            return Settings.System.getInt(ctx.getContentResolver(), Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void playMove(Context ctx) {
        play(ctx, sMoveId, 0.35f);
    }

    public static void playSelect(Context ctx) {
        play(ctx, sSelectId, 0.50f);
    }

    public static void playBack(Context ctx) {
        play(ctx, sBackId, 0.45f);
    }

    private static void play(Context ctx, int soundId, float volume) {
        if (ctx == null || soundId == 0) return;
        if (!sInitialized) init(ctx);
        if (sPool == null || !isSystemEffectsEnabled(ctx)) return;
        try {
            sPool.play(soundId, volume, volume, 1, 0, 1f);
        } catch (Throwable ignored) {
        }
    }
}

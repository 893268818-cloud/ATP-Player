package app.atp.player.androidtv;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;

/** 苹果原厂温润轻叩焦点音效（支持全局静态调用，防连发削波）。 */
final class FocusSound {
    private static FocusSound shared;

    private final SoundPool pool;
    private int tickId;
    private volatile boolean loaded;
    private long lastPlayMs;

    private FocusSound(Context ctx) {
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        pool = new SoundPool.Builder().setMaxStreams(3).setAudioAttributes(attrs).build();
        pool.setOnLoadCompleteListener((sp, sampleId, status) -> {
            if (status == 0 && sampleId == tickId) loaded = true;
        });
        tickId = pool.load(ctx.getApplicationContext(), R.raw.focus_tick, 1);
    }

    static synchronized void init(Context ctx) {
        if (shared == null && ctx != null) {
            shared = new FocusSound(ctx);
        }
    }

    static void playTick() {
        FocusSound s = shared;
        if (s != null) s.playInternal();
    }

    private void playInternal() {
        if (!loaded || tickId == 0) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPlayMs < 45L) return;
        lastPlayMs = now;
        pool.play(tickId, 0.36f, 0.36f, 1, 0, 1.0f);
    }
}

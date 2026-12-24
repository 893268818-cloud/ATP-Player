package app.atp.player.androidtv;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 持久化在线去插播广告、跑马灯遮罩与自动播放下一集偏好设置（对齐 Apple TV 端偏好体系）。
 */
final class AdShieldPrefs {
    private static final String KEY_SKIP_HLS_ADS = "skip_hls_ads";
    private static final String KEY_MARQUEE_MODE = "marquee_mode";
    private static final String KEY_AUTO_PLAY_NEXT = "auto_play_next";

    private final SharedPreferences prefs;

    AdShieldPrefs(Context context) {
        this.prefs = context.getSharedPreferences("atp-tv-adshield", Context.MODE_PRIVATE);
    }

    boolean isSkipHLSAds() {
        return prefs.getBoolean(KEY_SKIP_HLS_ADS, true);
    }

    void setSkipHLSAds(boolean enabled) {
        prefs.edit().putBoolean(KEY_SKIP_HLS_ADS, enabled).apply();
    }

    MarqueeShield.Mode getMarqueeMode() {
        return MarqueeShield.Mode.fromKey(prefs.getString(KEY_MARQUEE_MODE, MarqueeShield.Mode.AUTO.key));
    }

    void setMarqueeMode(MarqueeShield.Mode mode) {
        prefs.edit().putString(KEY_MARQUEE_MODE, mode.key).apply();
    }

    boolean isAutoPlayNext() {
        return prefs.getBoolean(KEY_AUTO_PLAY_NEXT, true);
    }

    void setAutoPlayNext(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_PLAY_NEXT, enabled).apply();
    }
}

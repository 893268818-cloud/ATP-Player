package app.atp.player.androidtv;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/**
 * 对齐 Apple TV OnlineContinueCard：16:9 宽屏继续观看卡片。
 * 内置底部柔和暗幕、中央磨砂圆形播放徽标、右上角剩余分钟胶囊、底部暖金进度条；
 * 焦点亮白连续曲率描边与浮起放大仅作用于 16:9 画框，片名与集数续播提示自然落于下方。
 */
final class ContinueCardView extends LinearLayout {
    private final TvUi ui;
    private final Images images;
    private final Squircle.ClipFrame artFrame;
    private final ImageView artImage;
    private final TextView remainBadge;
    private final View playBadge;
    private final FrameLayout progressHost;
    private final View focusRing;
    private final TextView titleView;
    private final TextView hintView;

    private PlaybackHistory.Entry bound;
    private Consumer<PlaybackHistory.Entry> onOpen;
    private Consumer<PlaybackHistory.Entry> onLongPress;

    ContinueCardView(TvUi ui, Images images, int widthPx) {
        super(ui.context());
        this.ui = ui;
        this.images = images;
        int heightPx = Math.round(widthPx * 9f / 16f);

        setOrientation(VERTICAL);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true);
        setClipChildren(false);
        setClipToPadding(false);
        setLayoutParams(new ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));

        artFrame = new Squircle.ClipFrame(ui.context(), ui.dpf(12f));
        artFrame.setBackground(ui.squircleOutline(TvUi.SURFACE, 0x20FFFFFF, 1f, 12f));

        artImage = new ImageView(ui.context());
        artImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artFrame.addView(artImage, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 底部柔和暗幕
        View bottomScrim = new View(ui.context());
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0x3808090A, 0xCC08090A}));
        artFrame.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, Math.round(heightPx * 0.58f), Gravity.BOTTOM));

        // 中央纯正圆磨砂播放徽标（严格纯圆）
        TextView playIcon = ui.text("▶", 13f, TvUi.INK, true);
        playIcon.setGravity(Gravity.CENTER);
        playIcon.setPadding(ui.dp(2), 0, 0, 0);
        playIcon.setBackground(ui.circle(0x990D1016, 0x66FFFFFF, 1f));
        playBadge = playIcon;
        artFrame.addView(playIcon, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));

        // 右上角剩余时间胶囊
        remainBadge = ui.text("", 9.5f, TvUi.INK, true);
        remainBadge.setPadding(ui.dp(7), ui.dp(2.5f), ui.dp(7), ui.dp(2.5f));
        remainBadge.setBackground(ui.squircle(0xCC0D0F14, 7f));
        remainBadge.setVisibility(GONE);
        FrameLayout.LayoutParams remLp = new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.TOP | Gravity.END);
        remLp.setMargins(0, ui.dp(7), ui.dp(7), 0);
        artFrame.addView(remainBadge, remLp);

        // 底部暖金进度条
        progressHost = new FrameLayout(ui.context());
        FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(4), Gravity.BOTTOM);
        pLp.setMargins(ui.dp(10), 0, ui.dp(10), ui.dp(8));
        artFrame.addView(progressHost, pLp);

        // 焦点亮白连续曲率描边
        focusRing = new View(ui.context());
        focusRing.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_BG, 2.5f, 12f));
        focusRing.setAlpha(0f);
        artFrame.addView(focusRing, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        addView(artFrame, new LayoutParams(widthPx, heightPx));

        titleView = ui.text("", 12.5f, TvUi.INK_SOFT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(ui.dp(2), ui.dp(7), ui.dp(2), 0);
        addView(titleView, new LayoutParams(widthPx, TvUi.WRAP));

        hintView = ui.text("", 10.5f, TvUi.MUTED, false);
        hintView.setSingleLine(true);
        hintView.setEllipsize(TextUtils.TruncateAt.END);
        hintView.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), 0);
        addView(hintView, new LayoutParams(widthPx, TvUi.WRAP));

        setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) FocusSound.playTick();
            artFrame.animate()
                    .scaleX(hasFocus ? 1.055f : 1f)
                    .scaleY(hasFocus ? 1.055f : 1f)
                    .setDuration(150)
                    .setInterpolator(TvUi.EASE)
                    .start();
            artFrame.setElevation(hasFocus ? ui.dpf(14f) : 0f);
            focusRing.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
            playBadge.animate()
                    .scaleX(hasFocus ? 1.12f : 1f)
                    .scaleY(hasFocus ? 1.12f : 1f)
                    .setDuration(150)
                    .start();
            titleView.animate().translationY(hasFocus ? ui.dpf(3f) : 0f).setDuration(150).start();
            hintView.animate().translationY(hasFocus ? ui.dpf(3f) : 0f).setDuration(150).start();
            titleView.setTextColor(hasFocus ? TvUi.INK : TvUi.INK_SOFT);
            setZ(hasFocus ? ui.dpf(6f) : 0f);
        });

        setOnClickListener(v -> {
            if (bound != null && onOpen != null) onOpen.accept(bound);
        });
        setOnLongClickListener(v -> {
            if (bound != null && onLongPress != null) {
                onLongPress.accept(bound);
                return true;
            }
            return false;
        });
        setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP
                    && bound != null && onLongPress != null) {
                onLongPress.accept(bound);
                return true;
            }
            return false;
        });
    }

    void bind(PlaybackHistory.Entry entry, String artworkUrl,
              Consumer<PlaybackHistory.Entry> onOpen, Consumer<PlaybackHistory.Entry> onLongPress) {
        this.bound = entry;
        this.onOpen = onOpen;
        this.onLongPress = onLongPress;

        titleView.setText(entry.title().name());
        hintView.setText(entry.resumeHint());

        String remain = entry.remainingPill();
        if (!remain.isEmpty()) {
            remainBadge.setText(remain);
            remainBadge.setVisibility(VISIBLE);
        } else {
            remainBadge.setVisibility(GONE);
        }

        progressHost.removeAllViews();
        if (entry.progress() > 0.01) {
            progressHost.setVisibility(VISIBLE);
            progressHost.addView(ui.progressBar(entry.progress()), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        } else {
            progressHost.setVisibility(GONE);
        }

        String targetArt = (artworkUrl != null && !artworkUrl.isEmpty()) ? artworkUrl : entry.title().poster();
        images.loadStill(artImage, targetArt, null);
    }
}

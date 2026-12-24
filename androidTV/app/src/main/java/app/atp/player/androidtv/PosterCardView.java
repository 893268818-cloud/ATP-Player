package app.atp.player.androidtv;

import android.graphics.Color;
import android.graphics.Typeface;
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
 * 全站统一的 Apple TV 风格 2:3 影视海报卡片（对齐 tvOS PosterCard）。
 * 焦点亮白连续曲率描边、1.07× 放大与投影严格只作用在海报画框上，片名与副标题优雅落于下方，绝不出现套住文字的丑陋大白框。
 */
final class PosterCardView extends LinearLayout {
    private final TvUi ui;
    private final Images images;
    private final Squircle.ClipFrame posterFrame;
    private final ImageView posterImage;
    private final TextView fallbackTitle;
    private final TextView englishBadge;
    private final TextView ratingBadge;
    private final TextView episodeBadge;
    private final TextView favBadge;
    private final View focusRing;
    private final TextView titleView;
    private final TextView subtitleView;

    private Catalog.Title boundTitle;
    private Consumer<Catalog.Title> onOpen;
    private Consumer<Catalog.Title> onLongPress;

    PosterCardView(TvUi ui, Images images, int widthPx, int heightPx) {
        super(ui.context());
        this.ui = ui;
        this.images = images;
        setOrientation(VERTICAL);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true);
        setClipChildren(false);
        setClipToPadding(false);
        setLayoutParams(new ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));

        float cornerPx = ui.dpf(11f);
        posterFrame = new Squircle.ClipFrame(ui.context(), cornerPx);
        posterFrame.setBackground(ui.squircleOutline(TvUi.SURFACE, 0x1EFFFFFF, 1f, 11f));

        posterImage = new ImageView(ui.context());
        posterImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterFrame.addView(posterImage, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        fallbackTitle = ui.text("", 12f, TvUi.SUBTLE, true);
        fallbackTitle.setGravity(Gravity.CENTER);
        fallbackTitle.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        fallbackTitle.setMaxLines(3);
        fallbackTitle.setEllipsize(TextUtils.TruncateAt.END);
        posterFrame.addView(fallbackTitle, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 左上角：英文原声徽标
        englishBadge = ui.text("英文", 9.5f, TvUi.INK, true);
        englishBadge.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        englishBadge.setBackground(ui.squircle(TvUi.BLUE_BADGE, 6f));
        englishBadge.setVisibility(GONE);
        FrameLayout.LayoutParams enLp = new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.TOP | Gravity.START);
        enLp.setMargins(ui.dp(6), ui.dp(6), 0, 0);
        posterFrame.addView(englishBadge, enLp);

        // 右上角：豆瓣暖金评分
        ratingBadge = ui.text("", 9.5f, TvUi.GOLD, true);
        ratingBadge.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        ratingBadge.setBackground(ui.squircleOutline(0xCC0D0F14, 0x38F5B857, 1f, 6f));
        ratingBadge.setVisibility(GONE);
        FrameLayout.LayoutParams rtLp = new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.TOP | Gravity.END);
        rtLp.setMargins(0, ui.dp(6), ui.dp(6), 0);
        posterFrame.addView(ratingBadge, rtLp);

        // 左下角：观看集数徽标（播放记录页使用）
        episodeBadge = ui.text("", 9.5f, TvUi.INK, true);
        episodeBadge.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        episodeBadge.setBackground(ui.squircle(0xCC0D0F14, 6f));
        episodeBadge.setSingleLine(true);
        episodeBadge.setEllipsize(TextUtils.TruncateAt.END);
        episodeBadge.setVisibility(GONE);
        FrameLayout.LayoutParams epLp = new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.BOTTOM | Gravity.START);
        epLp.setMargins(ui.dp(6), 0, ui.dp(26), ui.dp(6));
        posterFrame.addView(episodeBadge, epLp);

        // 右下角：收藏暖金星标
        favBadge = ui.text("★", 10f, TvUi.GOLD, true);
        favBadge.setGravity(Gravity.CENTER);
        favBadge.setBackground(ui.circle(0xCC0D0F14, 0x55F5B857, 1f));
        favBadge.setVisibility(GONE);
        FrameLayout.LayoutParams favLp = new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.BOTTOM | Gravity.END);
        favLp.setMargins(0, 0, ui.dp(6), ui.dp(6));
        posterFrame.addView(favBadge, favLp);

        // 仅作用于海报外缘的纯净亮白连续曲率焦点框
        focusRing = new View(ui.context());
        focusRing.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_BG, 2.5f, 11f));
        focusRing.setAlpha(0f);
        posterFrame.addView(focusRing, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        addView(posterFrame, new LayoutParams(widthPx, heightPx));

        titleView = ui.text("", 12.5f, TvUi.INK_SOFT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(ui.dp(2), ui.dp(7), ui.dp(2), 0);
        addView(titleView, new LayoutParams(widthPx, TvUi.WRAP));

        subtitleView = ui.text("", 10.5f, TvUi.SUBTLE, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), 0);
        addView(subtitleView, new LayoutParams(widthPx, TvUi.WRAP));

        setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                FocusSound.playTick();
            }
            posterFrame.animate()
                    .scaleX(hasFocus ? 1.07f : 1f)
                    .scaleY(hasFocus ? 1.07f : 1f)
                    .setDuration(150)
                    .setInterpolator(TvUi.EASE)
                    .start();
            posterFrame.setElevation(hasFocus ? ui.dpf(14f) : 0f);
            focusRing.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
            titleView.animate().translationY(hasFocus ? ui.dpf(4f) : 0f).setDuration(150).start();
            subtitleView.animate().translationY(hasFocus ? ui.dpf(4f) : 0f).setDuration(150).start();
            titleView.setTextColor(hasFocus ? TvUi.INK : TvUi.INK_SOFT);
            titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            subtitleView.setTextColor(hasFocus ? TvUi.MUTED : TvUi.SUBTLE);
            setZ(hasFocus ? ui.dpf(6f) : 0f);
        });

        setOnClickListener(v -> {
            if (boundTitle != null && onOpen != null) {
                onOpen.accept(boundTitle);
            }
        });
        setOnLongClickListener(v -> {
            if (boundTitle != null && onLongPress != null) {
                onLongPress.accept(boundTitle);
                return true;
            }
            return false;
        });
        setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP
                    && boundTitle != null && onLongPress != null) {
                onLongPress.accept(boundTitle);
                return true;
            }
            return false;
        });
    }

    void bind(Catalog.Title title, String subtitleOverride, String episodeTag, boolean favorited,
              Consumer<Catalog.Title> onOpen, Consumer<Catalog.Title> onLongPress) {
        this.boundTitle = title;
        this.onOpen = onOpen;
        this.onLongPress = onLongPress;

        titleView.setText(title.name());
        fallbackTitle.setText(title.name());

        String sub = subtitleOverride != null ? subtitleOverride : title.subtitle();
        if (sub != null && !sub.isEmpty()) {
            subtitleView.setText(sub);
            subtitleView.setVisibility(VISIBLE);
        } else {
            subtitleView.setText("");
            subtitleView.setVisibility(INVISIBLE);
        }

        englishBadge.setVisibility(title.isEnglish() ? VISIBLE : GONE);

        String r = title.rating();
        if (r != null && !r.isEmpty()) {
            ratingBadge.setText("★ " + r);
            ratingBadge.setVisibility(VISIBLE);
        } else {
            ratingBadge.setVisibility(GONE);
        }

        if (episodeTag != null && !episodeTag.isEmpty()) {
            episodeBadge.setText(episodeTag);
            episodeBadge.setVisibility(VISIBLE);
        } else {
            episodeBadge.setVisibility(GONE);
        }

        favBadge.setVisibility(favorited ? VISIBLE : GONE);

        if (title.poster() != null && !title.poster().isEmpty()) {
            fallbackTitle.setVisibility(VISIBLE);
            images.loadPoster(posterImage, title.poster(), () -> fallbackTitle.setVisibility(GONE));
        } else {
            posterImage.setImageDrawable(null);
            fallbackTitle.setVisibility(VISIBLE);
        }
    }
}

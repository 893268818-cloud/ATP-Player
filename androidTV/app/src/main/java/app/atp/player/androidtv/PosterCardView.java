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
    private final int cardWidthPx;

    private Catalog.Title boundTitle;
    private Consumer<Catalog.Title> onOpen;
    private Consumer<Catalog.Title> onLongPress;

    long boundTitleId() {
        return boundTitle != null ? boundTitle.id() : -1L;
    }

    PosterCardView(TvUi ui, Images images, int widthPx, int heightPx) {
        super(ui.context());
        this.ui = ui;
        this.images = images;
        this.cardWidthPx = widthPx;
        setOrientation(VERTICAL);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true);
        setClipChildren(false);
        setClipToPadding(false);
        setLayoutParams(new ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));

        float cornerPx = ui.dpf(TvUi.RADIUS_CARD);
        posterFrame = new Squircle.ClipFrame(ui.context(), cornerPx);
        posterFrame.setBackground(ui.squircle(TvUi.SURFACE, TvUi.RADIUS_CARD));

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

        // 右上角：豆瓣评分
        ratingBadge = ui.text("", 9.5f, TvUi.GOLD, true);
        ratingBadge.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        ratingBadge.setBackground(ui.squircle(TvUi.BADGE_BG, TvUi.RADIUS_BADGE));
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

        // 右下角：收藏星标
        favBadge = ui.text("★", 10f, TvUi.GOLD, true);
        favBadge.setGravity(Gravity.CENTER);
        favBadge.setBackground(ui.circle(TvUi.BADGE_BG, Color.TRANSPARENT, 0f));
        favBadge.setVisibility(GONE);
        FrameLayout.LayoutParams favLp = new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.BOTTOM | Gravity.END);
        favLp.setMargins(0, 0, ui.dp(6), ui.dp(6));
        posterFrame.addView(favBadge, favLp);

        // 仅作用于海报外缘的柔暖象牙白连续曲率焦点框
        focusRing = new View(ui.context());
        focusRing.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_RING, 2.5f, TvUi.RADIUS_CARD));
        focusRing.setAlpha(0f);
        posterFrame.addView(focusRing, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        addView(posterFrame, new LayoutParams(widthPx, heightPx));

        titleView = ui.text("", 12.5f, TvUi.INK_SOFT, true);
        titleView.setMaxLines(2);
        titleView.setLineSpacing(ui.dpf(1.5f), 1f);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(ui.dp(2), ui.dp(6), ui.dp(2), 0);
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
            boolean reduce = ui.reduceMotion();
            if (reduce) {
                posterFrame.animate().cancel();
                posterFrame.setScaleX(1f);
                posterFrame.setScaleY(1f);
                focusRing.animate().cancel();
                focusRing.setAlpha(hasFocus ? 1f : 0f);
                titleView.animate().cancel();
                titleView.setTranslationY(0f);
                subtitleView.animate().cancel();
                subtitleView.setTranslationY(0f);
            } else {
                posterFrame.animate()
                        .scaleX(hasFocus ? 1.07f : 1f)
                        .scaleY(hasFocus ? 1.07f : 1f)
                        .setDuration(150)
                        .setInterpolator(TvUi.EASE)
                        .start();
                focusRing.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
                titleView.animate().translationY(hasFocus ? ui.dpf(4f) : 0f).setDuration(150).start();
                subtitleView.animate().translationY(hasFocus ? ui.dpf(4f) : 0f).setDuration(150).start();
            }
            posterFrame.setElevation(hasFocus ? ui.dpf(14f) : 0f);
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

    static String resolveDisplayRating(String primaryRating, String fallbackRating) {
        if (primaryRating != null && !primaryRating.trim().isEmpty()) return primaryRating.trim();
        if (fallbackRating != null && !fallbackRating.trim().isEmpty()) return fallbackRating.trim();
        return "";
    }

    /** 异步评分补全落地后原地淡入右上角星标（校验 boundTitle 防止 RecyclerView 复用串卡，零焦点抖动）。 */
    void updateRatingIfBound(long expectedTitleId, String rating) {
        if (boundTitle == null || boundTitle.id() != expectedTitleId) return;
        if (boundTitle.rating() != null && !boundTitle.rating().trim().isEmpty()) return;
        if (rating == null || rating.trim().isEmpty()) return;
        applyRatingBadge(rating.trim(), true);
        CharSequence cd = getContentDescription();
        if (cd != null && !cd.toString().contains("评分")) {
            setContentDescription(cd + "，评分 " + rating.trim());
        }
    }

    private void applyRatingBadge(String r, boolean animateIn) {
        ratingBadge.animate().cancel();
        if (r != null && !r.isEmpty()) {
            boolean wasHidden = ratingBadge.getVisibility() != VISIBLE;
            ratingBadge.setText("★ " + r);
            ratingBadge.setVisibility(VISIBLE);
            if (animateIn && wasHidden && !ui.reduceMotion()) {
                ratingBadge.setAlpha(0f);
                ratingBadge.animate().alpha(1f).setDuration(140L).start();
            } else {
                ratingBadge.setAlpha(1f);
            }
        } else {
            ratingBadge.setAlpha(1f);
            ratingBadge.setVisibility(GONE);
        }
    }

    /** 判断片名在指定最大行数内是否大概率发生省略截断（maxLines=2 时双行可容纳约 1.88 倍单行宽度，避免完整展示的 2 行片名仍叠出多余「第 X 季」角标）。 */
    static boolean isTitleLikelyTruncated(float measuredWidthPx, float singleLineWidthPx, int maxLines) {
        if (singleLineWidthPx <= 0f) return false;
        float capacity = maxLines <= 1 ? singleLineWidthPx : singleLineWidthPx * (maxLines - 0.12f);
        return measuredWidthPx > capacity;
    }

    /**
     * 统一海报左下角徽标：
     * - 历史记录（已有集数标签）：多季剧自动合并为「第 X 季 · 第Y集」，避免长片名截断后看不出季数；
     * - 搜索/频道/收藏/首页片单（无集数标签）：当长片名截断或片名未写明季号时补显示「第 X 季」，其余短标题保持画面干净。
     */
    static String resolveCornerBadge(String titleName, String episodeTag, String seasonLabel, boolean titleTruncated) {
        String cleanEp = episodeTag != null ? episodeTag.trim() : "";
        String cleanSeason = seasonLabel != null ? seasonLabel.trim() : "";
        if (!cleanEp.isEmpty()) {
            if (!cleanSeason.isEmpty() && !cleanEp.contains(cleanSeason)) {
                return cleanSeason + " · " + cleanEp;
            }
            return cleanEp;
        }
        if (!cleanSeason.isEmpty()
                && (titleTruncated || OnlineMetadataEnricher.parseSeasonNumber(titleName) == 0)) {
            return cleanSeason;
        }
        return "";
    }

    void bind(Catalog.Title title, String subtitleOverride, String episodeTag, boolean favorited,
              Consumer<Catalog.Title> onOpen, Consumer<Catalog.Title> onLongPress) {
        bind(title, subtitleOverride, episodeTag, "", favorited, null, onOpen, onLongPress);
    }

    void bind(Catalog.Title title, String subtitleOverride, String episodeTag, boolean favorited,
              String fallbackPosterUrl, Consumer<Catalog.Title> onOpen, Consumer<Catalog.Title> onLongPress) {
        bind(title, subtitleOverride, episodeTag, "", favorited, fallbackPosterUrl, onOpen, onLongPress);
    }

    void bind(Catalog.Title title, String subtitleOverride, String episodeTag, String seasonLabel,
              boolean favorited, String fallbackPosterUrl,
              Consumer<Catalog.Title> onOpen, Consumer<Catalog.Title> onLongPress) {
        bind(title, subtitleOverride, episodeTag, seasonLabel, favorited, fallbackPosterUrl, null, onOpen, onLongPress);
    }

    void bind(Catalog.Title title, String subtitleOverride, String episodeTag, String seasonLabel,
              boolean favorited, String fallbackPosterUrl, String ratingOverride,
              Consumer<Catalog.Title> onOpen, Consumer<Catalog.Title> onLongPress) {
        this.boundTitle = title;
        this.onOpen = onOpen;
        this.onLongPress = onLongPress;

        String rawName = title.name();
        titleView.setText(rawName);
        fallbackTitle.setText(rawName);

        String sub = subtitleOverride != null ? subtitleOverride : title.subtitle();
        if (sub != null && !sub.isEmpty()) {
            subtitleView.setText(sub);
            subtitleView.setVisibility(VISIBLE);
        } else {
            subtitleView.setText("");
            subtitleView.setVisibility(INVISIBLE);
        }

        englishBadge.setVisibility(title.isEnglish() ? VISIBLE : GONE);

        String r = resolveDisplayRating(title.rating(), ratingOverride);
        applyRatingBadge(r, false);

        float availableTitlePx = Math.max(1f, cardWidthPx - ui.dp(4) - 1f);
        boolean truncated = isTitleLikelyTruncated(titleView.getPaint().measureText(rawName), availableTitlePx, 2);
        String cornerLabel = resolveCornerBadge(rawName, episodeTag, seasonLabel, truncated);
        FrameLayout.LayoutParams epLp = (FrameLayout.LayoutParams) episodeBadge.getLayoutParams();
        int wantRightMargin = ui.dp(favorited ? 28 : 6);
        if (epLp != null && epLp.rightMargin != wantRightMargin) {
            epLp.rightMargin = wantRightMargin;
            episodeBadge.setLayoutParams(epLp);
        }
        if (!cornerLabel.isEmpty()) {
            episodeBadge.setText(cornerLabel);
            episodeBadge.setVisibility(VISIBLE);
        } else {
            episodeBadge.setVisibility(GONE);
        }

        favBadge.setVisibility(favorited ? VISIBLE : GONE);

        StringBuilder cd = new StringBuilder(rawName);
        if (seasonLabel != null && !seasonLabel.isEmpty() && !rawName.contains(seasonLabel)
                && OnlineMetadataEnricher.parseSeasonNumber(rawName) == 0) {
            cd.append("，").append(seasonLabel);
        }
        if (r != null && !r.isEmpty()) cd.append("，评分 ").append(r);
        if (sub != null && !sub.isEmpty()) cd.append("，").append(sub);
        if (favorited) cd.append("，已收藏");
        setContentDescription(cd.toString());

        String rawPoster = title.poster() != null ? title.poster().trim() : "";
        String fbPoster = fallbackPosterUrl != null ? fallbackPosterUrl.trim() : "";
        boolean unreliableRaw = rawPoster.isEmpty()
                || rawPoster.contains("archive.org")
                || rawPoster.contains("guangsuimage.com");
        String primary = (unreliableRaw && !fbPoster.isEmpty()) ? fbPoster : rawPoster;
        String secondary = primary.equals(fbPoster)
                ? (rawPoster.isEmpty() || rawPoster.contains("guangsuimage.com") ? null : rawPoster)
                : (fbPoster.isEmpty() ? null : fbPoster);

        if (!primary.isEmpty()) {
            fallbackTitle.setVisibility(VISIBLE);
            images.loadPosterWithFallback(posterImage, primary, secondary, () -> fallbackTitle.setVisibility(GONE));
        } else {
            posterImage.setTag(null);
            posterImage.setImageDrawable(null);
            fallbackTitle.setVisibility(VISIBLE);
        }
    }
}

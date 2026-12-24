package app.atp.player.androidtv;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 安卓电视统一影院暗室主题、连续曲率圆角（Squircle）、焦点浮起态与交互组件（像素级对齐 Apple TV TVTheme）。
 * 1080p Android TV 逻辑画布为 960×540dp，与 tvOS 1920×1080pt 保持精准 1:2 黄金比例。
 */
final class TvUi {
    static final int BASE = 0xFF08090A;
    static final int PANEL = 0xFF14161B;
    static final int SURFACE = 0xFF1B1E26;
    static final int SURFACE_GLASS = 0xCC161920;
    static final int SURFACE_ELEVATED = 0xFF2B303C;
    static final int OUTLINE = 0x26FFFFFF;
    static final int OUTLINE_STRONG = 0x52FFFFFF;
    /** 影院暖金：严格克制用于豆瓣评分、观看进度条、未看角标与收藏星标 */
    static final int GOLD = 0xFFF5B857;
    static final int GOLD_FILL = 0xFFD89A3C;
    static final int BLUE_BADGE = 0xD91E55A6;
    /** Apple TV 原生聚焦态：纯净亮白浮起 + 深黑文字 */
    static final int FOCUS_BG = 0xFFFFFFFF;
    static final int FOCUS_INK = 0xFF0F1013;
    static final int INK = 0xFFF6F7F9;
    static final int INK_SOFT = 0xFFDADEE6;
    static final int MUTED = 0xFFAAAFBC;
    static final int SUBTLE = 0xFF7B8190;
    static final int DANGER = 0xFFE55B5B;
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    static final DecelerateInterpolator EASE = new DecelerateInterpolator(1.6f);

    record DialogAction(String label, boolean destructive, Runnable action) {}

    interface FocusHook {
        void onFocusChanged(View v, boolean hasFocus);
    }

    private final Context context;
    private final float tvScale;

    TvUi(Context context) {
        this.context = context;
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        // 统一归一化到 960×540 逻辑 16:9 画布（1080p 下恒为 2.0×，4K 下恒为 4.0×），
        // 彻底消除不同品牌电视 ROM（如 TCL 240dpi / 索尼 320dpi / 小米 160dpi）密度不一致导致的排版偏小与留白错位。
        float wScale = dm.widthPixels > 0 ? dm.widthPixels / 960f : dm.density;
        float hScale = dm.heightPixels > 0 ? dm.heightPixels / 540f : dm.density;
        float normalized = Math.min(wScale, hScale);
        this.tvScale = normalized > 0.5f ? normalized : dm.density;
    }

    Context context() {
        return context;
    }

    int dp(float value) {
        return Math.round(value * tvScale);
    }

    float dpf(float value) {
        return value * tvScale;
    }

    /** 按统一电视逻辑画布比例设置字号（屏蔽不同电视 ROM 240dpi/320dpi scaledDensity 差异）。 */
    void sp(TextView view, float sizeSp) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeSp * tvScale);
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        return layout;
    }

    TextView text(CharSequence value, float sizeSp, int color, boolean bold) {
        TextView label = new TextView(context);
        label.setText(value);
        label.setTextColor(color);
        sp(label, sizeSp);
        if (bold) {
            label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return label;
    }

    /** 连续曲率纯色背景。 */
    Drawable squircle(int color, float radiusDp) {
        return new Squircle.ShapeDrawable(color, dpf(radiusDp));
    }

    /** 连续曲率带描边背景。 */
    Drawable squircleOutline(int fillColor, int strokeColor, float strokeWidthDp, float radiusDp) {
        return new Squircle.ShapeDrawable(fillColor, strokeColor, dpf(strokeWidthDp), dpf(radiusDp));
    }

    /** 纯正圆背景（仅用于圆形徽章/圆点/圆形按钮，与矩形 Squircle 严格区分）。 */
    GradientDrawable circle(int fillColor, int strokeColor, float strokeWidthDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fillColor);
        if (strokeWidthDp > 0f && Color.alpha(strokeColor) > 0) {
            d.setStroke(Math.max(1, dp(strokeWidthDp)), strokeColor);
        }
        return d;
    }

    /** 纯胶囊进度条轨道（圆弧胶囊，与矩形元素严格区分）。 */
    GradientDrawable capsule(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dpf(radiusDp));
        return d;
    }

    /** 标准熏黑玻璃连续曲率按钮（常态深色玻璃 + 细描边，落焦纯净亮白浮起 + 轻微缩放 + 音效）。 */
    Button button(CharSequence label, Runnable action) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setText(label);
        sp(button, 13f);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(36));
        button.setMinimumHeight(dp(36));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(14), dp(6), dp(14), dp(6));
        button.setStateListAnimator(null);
        button.setBackground(controlBackground(11f));
        button.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}
        }, new int[]{FOCUS_INK, INK, 0xE6F6F7F9}));
        attachFocusScale(button, 1.045f, 8f, null);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    /** Apple TV 顶栏导航胶囊（常态通透无框，选中微亮玻璃，落焦纯净亮白浮起；绝不覆盖额外监听）。 */
    Button navPill(CharSequence label, Runnable action, FocusHook hook) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setText(label);
        sp(button, 13.5f);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setSingleLine(true);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(32));
        button.setMinimumHeight(dp(32));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        button.setStateListAnimator(null);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, squircle(FOCUS_BG, 14f));
        bg.addState(new int[]{android.R.attr.state_selected}, squircleOutline(0x28FFFFFF, 0x3DFFFFFF, 1f, 14f));
        bg.addState(new int[]{}, squircle(Color.TRANSPARENT, 14f));
        button.setBackground(bg);
        button.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}
        }, new int[]{FOCUS_INK, INK, 0xB8F6F7F9}));
        attachFocusScale(button, 1.055f, 8f, hook);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    /** 影院主操作胶囊按钮（首页聚光灯 / 弹窗主按钮）。 */
    Button primaryPill(CharSequence label, Runnable action) {
        Button button = button(label, action);
        sp(button, 14f);
        button.setMinHeight(dp(40));
        button.setMinimumHeight(dp(40));
        button.setPadding(dp(20), dp(7), dp(20), dp(7));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, squircle(FOCUS_BG, 16f));
        bg.addState(new int[]{}, squircleOutline(0x3BFFFFFF, 0x62FFFFFF, 1f, 16f));
        button.setBackground(bg);
        button.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {}
        }, new int[]{FOCUS_INK, INK}));
        return button;
    }

    /**
     * 对齐 Apple TV ProgressFilledPlayLabel：详情页主播放按钮，内部高对比暖琥珀金渐变进度填充 + 进度前沿刻线 + 底部高亮轨。
     */
    final class ProgressPlayButton extends FrameLayout {
        private final Squircle.ClipFrame clip;
        private final FrameLayout fillTrack;
        private final View fillEdgeLine;
        private final View fillBottomAccent;
        private final TextView labelView;
        private final View focusBorder;
        private double progress;

        ProgressPlayButton(String text, double initialProgress, Runnable onClick) {
            super(context);
            this.progress = clampProgress(initialProgress);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
            setClipChildren(false);
            setClipToPadding(false);

            int btnH = dp(44);
            clip = new Squircle.ClipFrame(context, dpf(14f));
            clip.setBackground(squircleOutline(0x36FFFFFF, 0x58FFFFFF, 1f, 14f));

            fillTrack = new FrameLayout(context);
            fillEdgeLine = new View(context);
            fillTrack.addView(fillEdgeLine, new LayoutParams(dp(2), MATCH, Gravity.END));
            fillBottomAccent = new View(context);
            fillTrack.addView(fillBottomAccent, new LayoutParams(MATCH, dp(3), Gravity.BOTTOM));
            applyProgressPalette(false);
            clip.addView(fillTrack, new LayoutParams(0, MATCH));

            labelView = text(text, 14.5f, INK, true);
            labelView.setSingleLine(true);
            labelView.setEllipsize(TextUtils.TruncateAt.END);
            labelView.setGravity(Gravity.CENTER);
            labelView.setPadding(dp(20), dp(9), dp(20), dp(9));
            clip.addView(labelView, new LayoutParams(MATCH, btnH));

            focusBorder = new View(context);
            focusBorder.setBackground(squircleOutline(Color.TRANSPARENT, FOCUS_BG, 2f, 14f));
            focusBorder.setAlpha(0f);
            clip.addView(focusBorder, new LayoutParams(MATCH, btnH));

            addView(clip, new LayoutParams(MATCH, btnH));

            clip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateFillWidth(r - l));
            attachFocusScale(this, 1.04f, 10f, (v, hasFocus) -> {
                clip.setBackground(hasFocus
                        ? squircle(FOCUS_BG, 14f)
                        : squircleOutline(0x36FFFFFF, 0x58FFFFFF, 1f, 14f));
                applyProgressPalette(hasFocus);
                labelView.setTextColor(hasFocus ? FOCUS_INK : INK);
                labelView.setShadowLayer(hasFocus ? 0f : dpf(3f), 0f, hasFocus ? 0f : dpf(1f), 0x88000000);
                focusBorder.setAlpha(hasFocus ? 1f : 0f);
            });
            setOnClickListener(v -> onClick.run());
        }

        private void applyProgressPalette(boolean hasFocus) {
            if (hasFocus) {
                // 亮白落焦底上的饱满暖金琥珀渐变（对比清晰一眼可见，同时保证深墨字 > 9:1 极高可读性）
                fillTrack.setBackground(new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0xCCF8BD3A, 0xE8EC9618}));
                fillEdgeLine.setBackgroundColor(0xFFD97706);
                fillBottomAccent.setBackgroundColor(0xFFDC7E08);
            } else {
                // 暗玻璃常态下的温润琥珀金渐变 + 顶部微亮前沿刻线
                fillTrack.setBackground(new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0xC8D98714, 0xE6C66A08}));
                fillEdgeLine.setBackgroundColor(0xFFFFD166);
                fillBottomAccent.setBackgroundColor(0xFFFFBE3B);
            }
        }

        void update(String label, double newProgress) {
            labelView.setText(label);
            this.progress = clampProgress(newProgress);
            updateFillWidth(clip.getWidth());
        }

        private void updateFillWidth(int totalW) {
            if (totalW <= 0) return;
            int target = progress <= 0.01 ? 0 : Math.max(dp(16), (int) Math.round(totalW * progress));
            ViewGroup.LayoutParams lp = fillTrack.getLayoutParams();
            if (lp.width != target) {
                lp.width = target;
                fillTrack.setLayoutParams(lp);
            }
            fillTrack.setVisibility(target > 0 ? VISIBLE : GONE);
        }

        private double clampProgress(double v) {
            if (Double.isNaN(v) || v <= 0.01) return 0.0;
            return Math.min(1.0, Math.max(0.05, v));
        }
    }

    /** 详情页次级图标按钮的统一矢量图形类型（与 SF Symbols 等宽圆润线条保持同一套风格）。 */
    enum ActionGlyph {
        WATCHED,
        FAVORITE,
        LINES
    }

    /**
     * 与 ProgressPlayButton 同高（44dp）、同连续曲率（14dp）、同磨砂玻璃材质的方形小图标按钮：
     * - 三个图标共享 1.85dp 圆头圆角几何描边与 20dp 光学视框，彻底告别系统 Emoji 杂乱观感；
     * - 常态通透暗玻璃 + 柔和细白描边，激活态点亮影院暖金填充，落焦纯净亮白浮起。
     */
    final class IconActionButton extends FrameLayout {
        private final ActionGlyph glyph;
        private final GlyphView glyphView;
        private boolean active;
        private String hintText = "";

        IconActionButton(ActionGlyph glyph, String initialHint, Runnable onClick,
                         java.util.function.BiConsumer<IconActionButton, Boolean> onFocusChange) {
            super(context);
            this.glyph = glyph;
            this.hintText = initialHint != null ? initialHint : "";
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
            setClipChildren(false);
            setClipToPadding(false);
            setContentDescription(this.hintText);

            glyphView = new GlyphView();
            addView(glyphView, new LayoutParams(MATCH, MATCH));
            applyVisualState(false);

            attachFocusScale(this, 1.07f, 10f, (v, hasFocus) -> {
                applyVisualState(hasFocus);
                if (onFocusChange != null) onFocusChange.accept(this, hasFocus);
            });
            setOnClickListener(v -> onClick.run());
        }

        void setActive(boolean active) {
            if (this.active == active) return;
            this.active = active;
            applyVisualState(isFocused());
        }

        void setHintText(String hint) {
            this.hintText = hint != null ? hint : "";
            setContentDescription(this.hintText);
        }

        String hintText() {
            return hintText;
        }

        private void applyVisualState(boolean focused) {
            if (focused) {
                setBackground(squircle(FOCUS_BG, 14f));
            } else if (active) {
                setBackground(squircleOutline(0x34F5B857, 0x82F5B857, 1f, 14f));
            } else {
                setBackground(squircleOutline(0x2BFFFFFF, 0x4CFFFFFF, 1f, 14f));
            }
            glyphView.update(focused, active);
        }

        private final class GlyphView extends View {
            private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint cutoutPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();
            private boolean focused;
            private boolean isActive;

            GlyphView() {
                super(context);
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                strokePaint.setStrokeJoin(Paint.Join.ROUND);
                strokePaint.setStrokeWidth(dpf(1.85f));

                fillPaint.setStyle(Paint.Style.FILL);

                cutoutPaint.setStyle(Paint.Style.STROKE);
                cutoutPaint.setStrokeCap(Paint.Cap.ROUND);
                cutoutPaint.setStrokeJoin(Paint.Join.ROUND);
                cutoutPaint.setStrokeWidth(dpf(2.05f));
            }

            void update(boolean focused, boolean active) {
                this.focused = focused;
                this.isActive = active;
                invalidate();
            }

            @Override
            protected void onDraw(Canvas canvas) {
                float cx = getWidth() * 0.5f;
                float cy = getHeight() * 0.5f;
                if (cx <= 0f || cy <= 0f) return;

                int ink;
                if (focused) {
                    ink = isActive ? 0xFFC96F00 : FOCUS_INK;
                } else {
                    ink = isActive ? GOLD : 0xF0F6F7F9;
                }
                strokePaint.setColor(ink);
                fillPaint.setColor(ink);

                switch (glyph) {
                    case WATCHED:
                        drawWatched(canvas, cx, cy);
                        break;
                    case FAVORITE:
                        drawStar(canvas, cx, cy);
                        break;
                    case LINES:
                        drawLinesBolt(canvas, cx, cy);
                        break;
                }
            }

            private void drawWatched(Canvas canvas, float cx, float cy) {
                float r = dpf(isActive ? 8.3f : 7.6f);
                if (isActive) {
                    canvas.drawCircle(cx, cy, r, fillPaint);
                    cutoutPaint.setColor(focused ? FOCUS_BG : 0xFF1A140B);
                    path.reset();
                    path.moveTo(cx - dpf(3.3f), cy + dpf(0.2f));
                    path.lineTo(cx - dpf(0.9f), cy + dpf(2.7f));
                    path.lineTo(cx + dpf(3.7f), cy - dpf(2.5f));
                    canvas.drawPath(path, cutoutPaint);
                } else {
                    canvas.drawCircle(cx, cy, r, strokePaint);
                    path.reset();
                    path.moveTo(cx - dpf(3.1f), cy + dpf(0.2f));
                    path.lineTo(cx - dpf(0.8f), cy + dpf(2.5f));
                    path.lineTo(cx + dpf(3.4f), cy - dpf(2.3f));
                    canvas.drawPath(path, strokePaint);
                }
            }

            private void drawStar(Canvas canvas, float cx, float cy) {
                float outerR = dpf(8.5f);
                float innerR = dpf(3.75f);
                float oy = cy + dpf(0.55f);
                path.reset();
                for (int i = 0; i < 10; i++) {
                    double angle = Math.toRadians(-90.0 + i * 36.0);
                    float rad = (i % 2 == 0) ? outerR : innerR;
                    float x = cx + (float) (Math.cos(angle) * rad);
                    float y = oy + (float) (Math.sin(angle) * rad);
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                path.close();
                CornerPathEffect round = new CornerPathEffect(dpf(1.05f));
                if (isActive) {
                    fillPaint.setPathEffect(round);
                    canvas.drawPath(path, fillPaint);
                    fillPaint.setPathEffect(null);
                } else {
                    strokePaint.setPathEffect(round);
                    canvas.drawPath(path, strokePaint);
                    strokePaint.setPathEffect(null);
                }
            }

            private void drawLinesBolt(Canvas canvas, float cx, float cy) {
                path.reset();
                path.moveTo(cx + dpf(1.0f), cy - dpf(8.1f));
                path.lineTo(cx - dpf(5.3f), cy + dpf(0.75f));
                path.lineTo(cx - dpf(0.35f), cy + dpf(0.75f));
                path.lineTo(cx - dpf(1.1f), cy + dpf(8.1f));
                path.lineTo(cx + dpf(5.3f), cy - dpf(0.75f));
                path.lineTo(cx + dpf(0.35f), cy - dpf(0.75f));
                path.close();
                CornerPathEffect round = new CornerPathEffect(dpf(0.8f));
                if (isActive) {
                    fillPaint.setPathEffect(round);
                    canvas.drawPath(path, fillPaint);
                    fillPaint.setPathEffect(null);
                } else {
                    strokePaint.setPathEffect(round);
                    canvas.drawPath(path, strokePaint);
                    strokePaint.setPathEffect(null);
                }
            }
        }
    }

    StateListDrawable controlBackground(float radiusDp) {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, squircle(FOCUS_BG, radiusDp));
        bg.addState(new int[]{android.R.attr.state_selected}, squircleOutline(SURFACE_ELEVATED, OUTLINE_STRONG, 1f, radiusDp));
        bg.addState(new int[]{}, squircleOutline(SURFACE, OUTLINE, 1f, radiusDp));
        return bg;
    }

    /** 统一焦点缩放 + 抬起阴影 + 轻脆音效 + 可选自定义回调。 */
    void attachFocusScale(View target, float scale, float elevationDp, FocusHook hook) {
        target.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                FocusSound.playTick();
            }
            v.animate()
                    .scaleX(hasFocus ? scale : 1f)
                    .scaleY(hasFocus ? scale : 1f)
                    .setDuration(140)
                    .setInterpolator(EASE)
                    .start();
            v.setElevation(hasFocus ? dpf(elevationDp) : 0f);
            if (hook != null) {
                hook.onFocusChanged(v, hasFocus);
            }
        });
    }

    /** 暖金观看进度条（纯胶囊轨道，与矩形元素严格区分）。 */
    View progressBar(double progress) {
        double clamped = Math.min(1.0, Math.max(0.04, progress));
        FrameLayout track = new FrameLayout(context);
        track.setBackground(capsule(0x45FFFFFF, 3f));
        View bar = new View(context);
        bar.setBackground(capsule(GOLD, 3f));
        track.addView(bar, new FrameLayout.LayoutParams(0, MATCH));
        track.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            if (w > 0) {
                ViewGroup.LayoutParams lp = bar.getLayoutParams();
                int target = Math.max(dp(4), (int) Math.round(w * clamped));
                if (lp.width != target) {
                    lp.width = target;
                    bar.setLayoutParams(lp);
                }
            }
        });
        return track;
    }

    /** 精致暗室二次确认弹窗（替代一键直接清空收藏/历史）。 */
    void confirmDialog(String title, String message, String confirmLabel, boolean destructive, Runnable onConfirm) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column();
        card.setPadding(dp(26), dp(22), dp(26), dp(22));
        card.setBackground(squircleOutline(0xF515181F, 0x3AFFFFFF, 1f, 18f));
        card.setMinimumWidth(dp(360));

        card.addView(text(title, 18f, INK, true));
        gap(card, 8);
        TextView body = text(message, 13.5f, MUTED, false);
        body.setLineSpacing(dp(3), 1.15f);
        card.addView(body);
        gap(card, 20);

        LinearLayout actions = row();
        actions.setGravity(Gravity.END);
        Button cancel = button("取消", dialog::dismiss);
        actions.addView(cancel);
        hgap(actions, 10);
        Button ok = button(confirmLabel, () -> {
            dialog.dismiss();
            onConfirm.run();
        });
        if (destructive) {
            StateListDrawable dbg = new StateListDrawable();
            dbg.addState(new int[]{android.R.attr.state_focused}, squircle(DANGER, 11f));
            dbg.addState(new int[]{}, squircleOutline(0x38E55B5B, 0x80E55B5B, 1f, 11f));
            ok.setBackground(dbg);
            ok.setTextColor(new ColorStateList(new int[][]{
                    {android.R.attr.state_focused}, {}
            }, new int[]{INK, 0xFFFFB2B2}));
        }
        actions.addView(ok);
        card.addView(actions);

        dialog.setContentView(card);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        dialog.show();
        cancel.post(cancel::requestFocus);
    }

    /** 长按或菜单键唤起的暗室操作面板（支持继续观看删除、取消收藏、标记已看等）。 */
    void actionMenuDialog(String title, List<DialogAction> items) {
        if (items == null || items.isEmpty()) return;
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column();
        card.setPadding(dp(22), dp(18), dp(22), dp(18));
        card.setBackground(squircleOutline(0xF515181F, 0x3AFFFFFF, 1f, 18f));
        card.setMinimumWidth(dp(310));

        TextView head = text(title, 16f, INK, true);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(head);
        gap(card, 12);

        Button first = null;
        for (int i = 0; i < items.size(); i++) {
            DialogAction item = items.get(i);
            Button b = button(item.label(), () -> {
                dialog.dismiss();
                item.action().run();
            });
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setPadding(dp(16), dp(9), dp(16), dp(9));
            if (item.destructive()) {
                StateListDrawable dbg = new StateListDrawable();
                dbg.addState(new int[]{android.R.attr.state_focused}, squircle(DANGER, 11f));
                dbg.addState(new int[]{}, squircleOutline(0x28E55B5B, 0x60E55B5B, 1f, 11f));
                b.setBackground(dbg);
                b.setTextColor(new ColorStateList(new int[][]{
                        {android.R.attr.state_focused}, {}
                }, new int[]{INK, 0xFFFFB8B8}));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, dp(42));
            if (i > 0) lp.topMargin = dp(8);
            card.addView(b, lp);
            if (first == null) first = b;
        }

        dialog.setContentView(card);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
                d.dismiss();
                return true;
            }
            return false;
        });
        dialog.show();
        Button focusTarget = first;
        if (focusTarget != null) {
            focusTarget.post(focusTarget::requestFocus);
        }
    }

    /** 暗室简介全文阅读弹窗。 */
    void textModal(String title, String content) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column();
        card.setPadding(dp(26), dp(22), dp(26), dp(22));
        card.setBackground(squircleOutline(0xF515181F, 0x3AFFFFFF, 1f, 18f));
        card.setMinimumWidth(dp(460));

        card.addView(text(title, 18f, INK, true));
        gap(card, 12);
        TextView body = text(content, 13.5f, INK_SOFT, false);
        body.setLineSpacing(dp(4), 1.2f);
        card.addView(body);
        gap(card, 18);

        Button close = primaryPill("关闭", dialog::dismiss);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(WRAP, WRAP);
        clp.gravity = Gravity.END;
        card.addView(close, clp);

        dialog.setContentView(card);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        dialog.show();
        close.post(close::requestFocus);
    }

    void gap(LinearLayout layout, float heightDp) {
        layout.addView(new View(context), new LinearLayout.LayoutParams(1, dp(heightDp)));
    }

    void hgap(LinearLayout layout, float widthDp) {
        layout.addView(new View(context), new LinearLayout.LayoutParams(dp(widthDp), 1));
    }

    void cell(LinearLayout row, View view, float weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP, weight);
        if (row.getChildCount() > 0) {
            params.leftMargin = dp(8);
        }
        row.addView(view, params);
    }

    void sectionHeading(LinearLayout layout, String name, String countHint) {
        LinearLayout head = row();
        TextView title = text(name, 17f, INK, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
        }
        head.addView(title);
        if (countHint != null && !countHint.isEmpty()) {
            hgap(head, 10);
            TextView pill = text(countHint, 11f, MUTED, true);
            pill.setPadding(dp(8), dp(2), dp(8), dp(2));
            pill.setBackground(squircleOutline(0x1CFFFFFF, 0x24FFFFFF, 1f, 9f));
            head.addView(pill);
        }
        layout.addView(head);
    }
}

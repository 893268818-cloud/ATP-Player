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
import android.view.WindowManager;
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
    static final int SURFACE = 0xE01B202B;
    static final int SURFACE_GLASS = 0xCC161920;
    static final int SURFACE_ELEVATED = 0xFF2B303C;
    /** 弹窗与内联面板内部的按钮常态底色：与 DIALOG_BG 拉开柔和明度阶梯，无需描边即可分辨边界 */
    static final int SURFACE_IN_PANEL = 0xFF212735;
    /** 主操作按钮常态底色（略亮于常规按钮，自然传达主次层级） */
    static final int SURFACE_PRIMARY = 0xE6253345;
    /** 选中态极光冰蓝深玻璃底：3 米客厅距离无边框即可一眼分辨当前激活项 */
    static final int SURFACE_SELECTED = 0xE617394D;
    /** 输入显示栏与弹窗输入框的无框深槽/微提亮底色 */
    static final int INPUT_BG = 0xFF151923;
    static final int INPUT_IN_DIALOG_BG = 0xFF202736;
    static final int DIALOG_BG = 0xF7141923;
    static final int BADGE_BG = 0xCC0D121B;
    static final int SKELETON_BG = 0xFF161A23;
    /** 极光冰蓝强调色（#4AD8FF / #7CE8FF）：与暗夜剧照拉开高对比，用于评分、进度条、收藏星标与选集折角。 */
    static final int GOLD = 0xFF4AD8FF;
    static final int GOLD_BRIGHT = 0xFF7CE8FF;
    static final int GOLD_FILL = 0xFF1AA7E0;
    static final int BLUE_BADGE = 0xD91E55A6;
    /** 仅用于海报/剧照/推荐卡/演职员头像的图片卡片聚焦外环 */
    static final int FOCUS_RING = 0xF0E6F7FF;
    /** 全站按钮统一柔冰白实心聚焦底 + 深墨文字（3 米快速扫读清晰不刺眼，彻底告别杂乱边框） */
    static final int FOCUS_BG = 0xFFEEF6FA;
    static final int FOCUS_INK = 0xFF0E141C;
    static final int FOCUS_ACTIVE_INK = 0xFF086E9E;
    static final int INK = 0xFFF6F7F9;
    static final int INK_SOFT = 0xFFDADEE6;
    static final int MUTED = 0xFFAAAFBC;
    static final int SUBTLE = 0xFF7B8190;
    static final int DANGER = 0xFFE55B5B;
    /** 统一四级连续曲率圆角令牌：全站同类组件严格同 R 角，杜绝相邻按钮圆角不一。 */
    static final float RADIUS_BADGE = 6f;
    static final float RADIUS_BUTTON = 10f;
    static final float RADIUS_CARD = 12f;
    static final float RADIUS_PANEL = 16f;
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

    /** 尊重系统「移除动画」无障碍设置（ANIMATOR_DURATION_SCALE == 0 时关闭缩放与平移动画）。 */
    boolean reduceMotion() {
        try {
            float scale = android.provider.Settings.Global.getFloat(
                    context.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                    1.0f);
            return scale <= 0.01f;
        } catch (Exception ignored) {
            return false;
        }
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

    static boolean isDescendant(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        if (view == ancestor) return true;
        android.view.ViewParent p = view.getParent();
        while (p != null) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    /** 横向焦点锁定行：左右方向键严格限制在本行内部移动，到最左/最右端原地止步，绝不飞向顶栏历史记录或其它无关区域。 */
    LinearLayout horizontalFocusRow() {
        LinearLayout layout = new LinearLayout(context) {
            @Override
            public View focusSearch(View focused, int direction) {
                if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
                    View next = android.view.FocusFinder.getInstance().findNextFocus(this, focused, direction);
                    return (next != null && isDescendant(next, this)) ? next : focused;
                }
                return super.focusSearch(focused, direction);
            }
        };
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        return layout;
    }

    /** 横向片单 RecyclerView：先交由 RecyclerView 正常滚出屏外下一项，仅在真正抵达首/尾端时锁住左右边界，上下键照常跨栏切换。 */
    androidx.recyclerview.widget.RecyclerView horizontalRailRecyclerView() {
        return new androidx.recyclerview.widget.RecyclerView(context) {
            @Override
            public View focusSearch(View focused, int direction) {
                if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
                    View next = super.focusSearch(focused, direction);
                    return (next != null && isDescendant(next, this)) ? next : focused;
                }
                return super.focusSearch(focused, direction);
            }
        };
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

    /** 影院主操作聚焦背景：统一柔冰白实心浮起（无多余描边，靠实心高亮与投影区分焦点）。 */
    Drawable primaryFocusBackground(float radiusDp) {
        return squircle(FOCUS_BG, radiusDp);
    }

    /** 影院主操作常态背景：无边框微提亮冷灰玻璃底。 */
    Drawable primaryRestBackground(float radiusDp) {
        return squircle(SURFACE_PRIMARY, radiusDp);
    }

    /** 统一季标小徽章（供详情页/首页聚光灯的 ClearLogo 旁与无 Logo 文字标题旁复用，无多余边框）。 */
    TextView seasonBadge(CharSequence text, float textSp) {
        TextView badge = text(text, textSp, INK, true);
        badge.setSingleLine(true);
        badge.setPadding(dp(9), dp(2.5f), dp(9), dp(2.5f));
        badge.setBackground(squircle(BADGE_BG, RADIUS_BADGE));
        badge.setShadowLayer(dpf(4f), 0f, dpf(1f), 0x88000000);
        badge.setVisibility(View.GONE);
        return badge;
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

    /** 标准无边框熏黑玻璃连续曲率按钮（常态深色玻璃、选中态深冰蓝底托、落焦柔冰白实心浮起 + 投影）。 */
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
        button.setBackground(controlBackground(RADIUS_BUTTON));
        button.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}
        }, new int[]{FOCUS_INK, GOLD_BRIGHT, 0xE6F6F7F9}));
        attachFocusScale(button, 1.045f, 10f, null);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    /** 弹窗 / 抽屉 / 选线面板内部按钮：常态底色比面板容器亮一阶，完全无边框但边界清晰。 */
    Button panelButton(CharSequence label, Runnable action) {
        Button button = button(label, action);
        button.setBackground(panelControlBackground(RADIUS_BUTTON));
        return button;
    }

    /** Apple TV 顶栏导航胶囊（常态通透无框，选中微亮玻璃无框，落焦柔冰白浮起；绝不覆盖额外监听）。 */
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
        bg.addState(new int[]{android.R.attr.state_focused}, squircle(FOCUS_BG, RADIUS_BUTTON));
        bg.addState(new int[]{android.R.attr.state_selected}, squircle(0x28FFFFFF, RADIUS_BUTTON));
        bg.addState(new int[]{}, squircle(Color.TRANSPARENT, RADIUS_BUTTON));
        button.setBackground(bg);
        button.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}
        }, new int[]{FOCUS_INK, INK, 0xB8F6F7F9}));
        attachFocusScale(button, 1.055f, 10f, hook);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    /** 顶栏右上角统一矢量功能图标（纯几何等宽圆头线条，与详情页 IconActionButton 同源设计语言）。 */
    enum NavGlyph {
        SEARCH,
        FAVORITES,
        HISTORY
    }

    /** 顶栏右上角纯图标导航按钮（与左侧 navPill 同高 32dp、同 10dp R 角、同焦点浮起态，无文字更利落）。 */
    View navIconPill(NavGlyph glyph, CharSequence accessibilityLabel, Runnable action, FocusHook hook) {
        FrameLayout btn = new FrameLayout(context) {
            @Override
            public void setSelected(boolean selected) {
                super.setSelected(selected);
                if (getChildCount() > 0) getChildAt(0).invalidate();
            }
        };
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(true);
        btn.setClickable(true);
        btn.setClipChildren(false);
        btn.setClipToPadding(false);
        btn.setContentDescription(accessibilityLabel);

        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, squircle(FOCUS_BG, RADIUS_BUTTON));
        bg.addState(new int[]{android.R.attr.state_selected}, squircle(0x28FFFFFF, RADIUS_BUTTON));
        bg.addState(new int[]{}, squircle(Color.TRANSPARENT, RADIUS_BUTTON));
        btn.setBackground(bg);

        View iconView = new View(context) {
            private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();
            private final CornerPathEffect starCorner = new CornerPathEffect(dpf(0.85f));
            {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeCap(Paint.Cap.ROUND);
                stroke.setStrokeJoin(Paint.Join.ROUND);
                stroke.setStrokeWidth(dpf(1.75f));
            }

            @Override
            protected void onDraw(Canvas canvas) {
                float cx = getWidth() * 0.5f;
                float cy = getHeight() * 0.5f;
                if (cx <= 0f || cy <= 0f) return;
                boolean focused = btn.isFocused();
                boolean selected = btn.isSelected();
                stroke.setColor(focused ? FOCUS_INK : (selected ? INK : 0xCCF6F7F9));
                stroke.setPathEffect(null);

                switch (glyph) {
                    case SEARCH: {
                        float lcx = cx - dpf(1.25f);
                        float lcy = cy - dpf(1.25f);
                        float r = dpf(5.1f);
                        canvas.drawCircle(lcx, lcy, r, stroke);
                        canvas.drawLine(cx + dpf(2.4f), cy + dpf(2.4f), cx + dpf(6.2f), cy + dpf(6.2f), stroke);
                        break;
                    }
                    case FAVORITES: {
                        float outerR = dpf(7.3f);
                        float innerR = dpf(3.2f);
                        float oy = cy + dpf(0.45f);
                        path.reset();
                        for (int i = 0; i < 10; i++) {
                            double a = Math.toRadians(-90.0 + i * 36.0);
                            float rad = (i % 2 == 0) ? outerR : innerR;
                            float x = cx + (float) (Math.cos(a) * rad);
                            float y = oy + (float) (Math.sin(a) * rad);
                            if (i == 0) path.moveTo(x, y);
                            else path.lineTo(x, y);
                        }
                        path.close();
                        stroke.setPathEffect(starCorner);
                        canvas.drawPath(path, stroke);
                        stroke.setPathEffect(null);
                        break;
                    }
                    case HISTORY: {
                        canvas.drawCircle(cx, cy, dpf(6.7f), stroke);
                        path.reset();
                        path.moveTo(cx, cy - dpf(3.4f));
                        path.lineTo(cx, cy);
                        path.lineTo(cx + dpf(2.7f), cy + dpf(1.6f));
                        canvas.drawPath(path, stroke);
                        break;
                    }
                }
            }
        };
        btn.addView(iconView, new FrameLayout.LayoutParams(MATCH, MATCH));

        attachFocusScale(btn, 1.055f, 8f, (v, hasFocus) -> {
            iconView.invalidate();
            if (hook != null) hook.onFocusChanged(v, hasFocus);
        });
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    /** 影院主操作胶囊按钮（首页聚光灯 / 弹窗主按钮）：无边框微提亮常态底 + 柔冰白实心浮起聚焦态。 */
    Button primaryPill(CharSequence label, Runnable action) {
        Button button = button(label, action);
        sp(button, 14f);
        button.setMinHeight(dp(40));
        button.setMinimumHeight(dp(40));
        button.setPadding(dp(20), dp(7), dp(20), dp(7));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, primaryFocusBackground(RADIUS_BUTTON));
        bg.addState(new int[]{}, primaryRestBackground(RADIUS_BUTTON));
        button.setBackground(bg);
        button.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {}
        }, new int[]{FOCUS_INK, INK}));
        return button;
    }

    /**
     * 详情页主播放按钮：完全无边框连续曲率大按钮 + 内嵌极光冰蓝观看进度条，
     * 常态沉稳通透、落焦切换柔冰白实心浮起与清晰深墨文字，兼顾全站统一手感与进度可读性。
     */
    final class ProgressPlayButton extends FrameLayout {
        private final Squircle.ClipFrame clip;
        private final FrameLayout fillTrack;
        private final View fillEdgeLine;
        private final View fillBottomAccent;
        private final TextView labelView;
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
            clip = new Squircle.ClipFrame(context, dpf(RADIUS_BUTTON));
            clip.setBackground(primaryRestBackground(RADIUS_BUTTON));

            fillTrack = new FrameLayout(context);
            fillEdgeLine = new View(context);
            fillTrack.addView(fillEdgeLine, new LayoutParams(dp(1.5f), MATCH, Gravity.END));
            fillBottomAccent = new View(context);
            fillTrack.addView(fillBottomAccent, new LayoutParams(MATCH, dp(2.5f), Gravity.BOTTOM));
            applyProgressPalette(false);
            clip.addView(fillTrack, new LayoutParams(0, MATCH));

            labelView = text(text, 14.5f, INK, true);
            labelView.setSingleLine(true);
            labelView.setEllipsize(TextUtils.TruncateAt.END);
            labelView.setGravity(Gravity.CENTER);
            labelView.setPadding(dp(20), dp(9), dp(20), dp(9));
            labelView.setShadowLayer(dpf(4f), 0f, dpf(1f), 0x88000000);
            clip.addView(labelView, new LayoutParams(MATCH, btnH));

            addView(clip, new LayoutParams(MATCH, btnH));

            clip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateFillWidth(r - l));
            attachFocusScale(this, 1.04f, 12f, (v, hasFocus) -> {
                clip.setBackground(hasFocus
                        ? primaryFocusBackground(RADIUS_BUTTON)
                        : primaryRestBackground(RADIUS_BUTTON));
                applyProgressPalette(hasFocus);
                labelView.setTextColor(hasFocus ? FOCUS_INK : INK);
                if (hasFocus) {
                    labelView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
                } else {
                    labelView.setShadowLayer(dpf(4f), 0f, dpf(1f), 0x88000000);
                }
            });
            setOnClickListener(v -> onClick.run());
        }

        private void applyProgressPalette(boolean hasFocus) {
            if (hasFocus) {
                // 柔冰白实心聚焦底上的轻透冰蓝进度洗层 + 深冰蓝底轨，保持 12:1 以上文字可读性
                fillTrack.setBackground(new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0x2E1AA7E0, 0x4A1AA7E0}));
                fillEdgeLine.setBackgroundColor(0x991AA7E0);
                fillBottomAccent.setBackgroundColor(GOLD_FILL);
            } else {
                // 常态清晰通透的冰蓝渐变填充，暗室剧照上依然一眼可见进度
                fillTrack.setBackground(new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0x424AD8FF, 0x761AA7E0}));
                fillEdgeLine.setBackgroundColor(0xC27CE8FF);
                fillBottomAccent.setBackgroundColor(0xE04AD8FF);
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
                setBackground(primaryFocusBackground(RADIUS_BUTTON));
            } else if (active) {
                setBackground(squircle(SURFACE_SELECTED, RADIUS_BUTTON));
            } else {
                setBackground(squircle(0xCC1B202B, RADIUS_BUTTON));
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
                    ink = isActive ? FOCUS_ACTIVE_INK : FOCUS_INK;
                } else {
                    ink = isActive ? GOLD_BRIGHT : 0xECEEF5FA;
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
                    cutoutPaint.setColor(focused ? FOCUS_BG : 0xFF102838);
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
        bg.addState(new int[]{android.R.attr.state_selected}, squircle(SURFACE_SELECTED, radiusDp));
        bg.addState(new int[]{}, squircle(SURFACE, radiusDp));
        return bg;
    }

    StateListDrawable panelControlBackground(float radiusDp) {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, squircle(FOCUS_BG, radiusDp));
        bg.addState(new int[]{android.R.attr.state_selected}, squircle(SURFACE_SELECTED, radiusDp));
        bg.addState(new int[]{}, squircle(SURFACE_IN_PANEL, radiusDp));
        return bg;
    }

    /** 统一无边框暗室弹窗窗口配置：透明宿主 + 背景柔和压暗，让实底弹窗靠投影自然浮起。 */
    void styleDialogWindow(Dialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.68f);
        }
    }

    /** 统一焦点缩放 + 抬起阴影 + 轻脆音效 + 可选自定义回调（自动尊重系统移除动画设置）。 */
    void attachFocusScale(View target, float scale, float elevationDp, FocusHook hook) {
        target.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                FocusSound.playTick();
            }
            if (reduceMotion()) {
                v.animate().cancel();
                v.setScaleX(1f);
                v.setScaleY(1f);
            } else {
                v.animate()
                        .scaleX(hasFocus ? scale : 1f)
                        .scaleY(hasFocus ? scale : 1f)
                        .setDuration(140)
                        .setInterpolator(EASE)
                        .start();
            }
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

    /** 精致暗室二次确认弹窗（无边框深色浮层 + 背景压暗与投影）。 */
    void confirmDialog(String title, String message, String confirmLabel, boolean destructive, Runnable onConfirm) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column();
        card.setPadding(dp(26), dp(22), dp(26), dp(22));
        card.setBackground(squircle(DIALOG_BG, RADIUS_PANEL));
        card.setElevation(dpf(24f));
        card.setMinimumWidth(dp(360));

        card.addView(text(title, 18f, INK, true));
        gap(card, 8);
        TextView body = text(message, 13.5f, MUTED, false);
        body.setLineSpacing(dp(3), 1.15f);
        card.addView(body, new LinearLayout.LayoutParams(MATCH, WRAP));
        gap(card, 20);

        LinearLayout actions = row();
        actions.setGravity(Gravity.END);
        Button cancel = panelButton("取消", dialog::dismiss);
        actions.addView(cancel);
        hgap(actions, 10);
        Button ok = panelButton(confirmLabel, () -> {
            dialog.dismiss();
            onConfirm.run();
        });
        if (destructive) {
            StateListDrawable dbg = new StateListDrawable();
            dbg.addState(new int[]{android.R.attr.state_focused}, squircle(DANGER, RADIUS_BUTTON));
            dbg.addState(new int[]{}, squircle(0x33E55B5B, RADIUS_BUTTON));
            ok.setBackground(dbg);
            ok.setTextColor(new ColorStateList(new int[][]{
                    {android.R.attr.state_focused}, {}
            }, new int[]{INK, 0xFFFFB2B2}));
        }
        actions.addView(ok);
        card.addView(actions, new LinearLayout.LayoutParams(MATCH, WRAP));

        dialog.setContentView(card, new ViewGroup.LayoutParams(dp(410), WRAP));
        styleDialogWindow(dialog);
        dialog.show();
        cancel.post(cancel::requestFocus);
    }

    /** 长按或菜单键唤起的暗室操作面板（无边框层级实底 + 支持超长列表平滑滚动，绝不溢出裁切）。 */
    void actionMenuDialog(String title, List<DialogAction> items) {
        if (items == null || items.isEmpty()) return;
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column();
        card.setPadding(dp(22), dp(18), dp(22), dp(18));
        card.setBackground(squircle(DIALOG_BG, RADIUS_PANEL));
        card.setElevation(dpf(24f));
        card.setMinimumWidth(dp(310));

        TextView head = text(title, 16f, INK, true);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(head);
        gap(card, 12);

        LinearLayout listBox = column();
        boolean scrollable = items.size() > 7;
        listBox.setPadding(dp(10), dp(6), dp(scrollable ? 14 : 10), dp(8));
        Button first = null;
        for (int i = 0; i < items.size(); i++) {
            DialogAction item = items.get(i);
            Button b = panelButton(item.label(), () -> {
                dialog.dismiss();
                item.action().run();
            });
            attachFocusScale(b, 1.025f, 8f, null);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setPadding(dp(16), dp(9), dp(16), dp(9));
            if (item.destructive()) {
                StateListDrawable dbg = new StateListDrawable();
                dbg.addState(new int[]{android.R.attr.state_focused}, squircle(DANGER, RADIUS_BUTTON));
                dbg.addState(new int[]{}, squircle(0x2EE55B5B, RADIUS_BUTTON));
                b.setBackground(dbg);
                b.setTextColor(new ColorStateList(new int[][]{
                        {android.R.attr.state_focused}, {}
                }, new int[]{INK, 0xFFFFB8B8}));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, dp(42));
            if (i > 0) lp.topMargin = dp(8);
            listBox.addView(b, lp);
            if (first == null) first = b;
        }

        if (scrollable) {
            android.widget.ScrollView scroll = new android.widget.ScrollView(context);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.setScrollbarFadingEnabled(true);
            scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.addView(listBox, new ViewGroup.LayoutParams(MATCH, WRAP));
            card.addView(scroll, new LinearLayout.LayoutParams(MATCH, dp(360)));
        } else {
            card.addView(listBox, new LinearLayout.LayoutParams(MATCH, WRAP));
        }

        dialog.setContentView(card, new ViewGroup.LayoutParams(dp(340), WRAP));
        styleDialogWindow(dialog);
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

    /** 暗室简介全文阅读弹窗（无边框层级实底 + 支持长文本平滑滚动）。 */
    void textModal(String title, String content) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column();
        card.setPadding(dp(26), dp(22), dp(26), dp(22));
        card.setBackground(squircle(DIALOG_BG, RADIUS_PANEL));
        card.setElevation(dpf(24f));
        card.setMinimumWidth(dp(460));

        card.addView(text(title, 18f, INK, true));
        gap(card, 12);
        TextView body = text(content, 13.5f, INK_SOFT, false);
        body.setLineSpacing(dp(4), 1.2f);
        android.widget.ScrollView bodyScroll = new android.widget.ScrollView(context);
        bodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        bodyScroll.addView(body, new ViewGroup.LayoutParams(MATCH, WRAP));
        card.addView(bodyScroll, new LinearLayout.LayoutParams(dp(460), WRAP));
        gap(card, 18);

        Button close = primaryPill("关闭", dialog::dismiss);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(WRAP, WRAP);
        clp.gravity = Gravity.END;
        card.addView(close, clp);

        dialog.setContentView(card, new ViewGroup.LayoutParams(dp(512), WRAP));
        styleDialogWindow(dialog);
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
            pill.setBackground(squircle(0x1CFFFFFF, RADIUS_BADGE));
            head.addView(pill);
        }
        layout.addView(head);
    }

    /** 暗室骨架占位块（严格复用连续曲率圆角令牌，无多余描边）。 */
    View skeletonBlock(float radiusDp) {
        View v = new View(context);
        v.setBackground(squircle(SKELETON_BG, radiusDp));
        return v;
    }

    /** 全页骨架呼吸容器：仅做轻量硬件加速透明度脉动，尊重系统关闭动画设置，隐藏/脱离时自动停止动画。 */
    final class SkeletonOverlay extends FrameLayout {
        private android.animation.ObjectAnimator pulse;

        SkeletonOverlay() {
            super(context);
            setBackgroundColor(BASE);
            setClickable(true);
            setFocusable(false);
        }

        void startShimmer(View target) {
            stopShimmer();
            if (target == null || reduceMotion()) {
                if (target != null) target.setAlpha(0.85f);
                return;
            }
            pulse = android.animation.ObjectAnimator.ofFloat(target, View.ALPHA, 0.48f, 0.96f, 0.48f);
            pulse.setDuration(1250L);
            pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            pulse.setInterpolator(EASE);
            pulse.start();
        }

        void stopShimmer() {
            if (pulse != null) {
                pulse.cancel();
                pulse = null;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            stopShimmer();
            super.onDetachedFromWindow();
        }
    }
}

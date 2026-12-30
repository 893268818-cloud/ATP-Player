package app.atp.player.androidtv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.RecyclerView;

/**
 * 连续曲率平滑圆角（Squircle / Apple continuous corner）与纯正圆裁剪工具集。
 * 所有矩形界面元素统一走连续曲率路径，头像与圆点等纯正圆元素走严格正圆，绝不混用。
 */
final class Squircle {
    private Squircle() {}

    /**
     * 构造严格对称的 Apple / Figma 60% 连续曲率平滑圆角路径（G2 曲率连续，对齐 tvOS RoundedRectangle(.continuous)）。
     * - 每角由「入角三阶贝塞尔（曲率 0→1/r）+ 中心标准圆弧 + 镜像出角三阶贝塞尔（曲率 1/r→0）」三段组成；
     * - 所有控制点严格贴齐对应直边与圆弧切线，四向完全镜像对称，杜绝任何歪斜、鼓包或手绘感折弯；
     * - 当半径趋近半高（全胶囊按钮）时平滑系数自动收敛至 0，过渡为利落规整的标准胶囊。
     */
    static void buildPath(Path out, float left, float top, float right, float bottom, float radius) {
        out.reset();
        float w = right - left;
        float h = bottom - top;
        if (w <= 0f || h <= 0f) return;

        float maxHalf = Math.min(w, h) * 0.5f;
        float r = Math.max(0f, Math.min(radius, maxHalf));
        if (r <= 0.5f) {
            out.addRect(left, top, right, bottom, Path.Direction.CW);
            return;
        }

        // Figma / Apple 60% Corner Smoothing；接近全胶囊时自动收敛为纯圆弧胶囊
        float smoothing = Math.min(0.6f, Math.max(0f, (maxHalf / r) - 1f));
        if (smoothing < 0.005f) {
            out.addRoundRect(left, top, right, bottom, r, r, Path.Direction.CW);
            return;
        }

        float p = r * (1f + smoothing);
        double alpha = Math.PI * 0.25 * smoothing;
        double halfA = alpha * 0.5;
        double tanHalf = Math.tan(halfA);
        double cosHalf = Math.cos(halfA);

        float xI = (float) (r * (1.0 - tanHalf));
        float e = (float) (0.75 * r * tanHalf / (cosHalf * cosHalf));
        float x1 = Math.min(p, xI + e);
        float dxA = (float) (r * (1.0 - Math.sin(alpha)));
        float dyA = (float) (r * (1.0 - Math.cos(alpha)));
        float arcStartDeg = (float) Math.toDegrees(alpha);
        float arcSweepDeg = 90f - 2f * arcStartDeg;
        float d = 2f * r;

        // 上边 → 右上角
        out.moveTo(left + p, top);
        out.lineTo(right - p, top);
        out.cubicTo(right - x1, top, right - xI, top, right - dxA, top + dyA);
        out.arcTo(right - d, top, right, top + d, 270f + arcStartDeg, arcSweepDeg, false);
        out.cubicTo(right, top + xI, right, top + x1, right, top + p);

        // 右边 → 右下角
        out.lineTo(right, bottom - p);
        out.cubicTo(right, bottom - x1, right, bottom - xI, right - dyA, bottom - dxA);
        out.arcTo(right - d, bottom - d, right, bottom, arcStartDeg, arcSweepDeg, false);
        out.cubicTo(right - xI, bottom, right - x1, bottom, right - p, bottom);

        // 下边 → 左下角
        out.lineTo(left + p, bottom);
        out.cubicTo(left + x1, bottom, left + xI, bottom, left + dxA, bottom - dyA);
        out.arcTo(left, bottom - d, left + d, bottom, 90f + arcStartDeg, arcSweepDeg, false);
        out.cubicTo(left, bottom - xI, left, bottom - x1, left, bottom - p);

        // 左边 → 左上角
        out.lineTo(left, top + p);
        out.cubicTo(left, top + x1, left, top + xI, left + dyA, top + dxA);
        out.arcTo(left, top, left + d, top + d, 180f + arcStartDeg, arcSweepDeg, false);
        out.cubicTo(left + xI, top, left + x1, top, left + p, top);

        out.close();
    }

    /** 连续曲率圆角背景与描边 Drawable（支持纯色或双色渐变填充 + 抗锯齿内描边）。 */
    static final class ShapeDrawable extends android.graphics.drawable.Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path fillPath = new Path();
        private final Path strokePath = new Path();
        private final float radiusPx;
        private final int fillColor;
        private final int strokeColor;
        private final float strokeWidthPx;
        private final int[] gradientColors;
        private final boolean horizontalGradient;

        ShapeDrawable(int fillColor, float radiusPx) {
            this(fillColor, Color.TRANSPARENT, 0f, radiusPx, null, false);
        }

        ShapeDrawable(int fillColor, int strokeColor, float strokeWidthPx, float radiusPx) {
            this(fillColor, strokeColor, strokeWidthPx, radiusPx, null, false);
        }

        ShapeDrawable(int[] gradientColors, boolean horizontal, int strokeColor, float strokeWidthPx, float radiusPx) {
            this(Color.TRANSPARENT, strokeColor, strokeWidthPx, radiusPx, gradientColors, horizontal);
        }

        private ShapeDrawable(int fillColor, int strokeColor, float strokeWidthPx, float radiusPx,
                              int[] gradientColors, boolean horizontalGradient) {
            this.fillColor = fillColor;
            this.strokeColor = strokeColor;
            this.strokeWidthPx = Math.max(0f, strokeWidthPx);
            this.radiusPx = Math.max(0f, radiusPx);
            this.gradientColors = gradientColors;
            this.horizontalGradient = horizontalGradient;

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(fillColor);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(strokeColor);
            strokePaint.setStrokeWidth(this.strokeWidthPx);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            buildPath(fillPath, b.left, b.top, b.right, b.bottom, radiusPx);
            if (strokeWidthPx > 0f) {
                float half = strokeWidthPx * 0.5f;
                buildPath(strokePath, b.left + half, b.top + half, b.right - half, b.bottom - half,
                        Math.max(0f, radiusPx - half));
            }
            if (gradientColors != null && gradientColors.length >= 2 && b.width() > 0 && b.height() > 0) {
                fillPaint.setShader(horizontalGradient
                        ? new LinearGradient(b.left, b.top, b.right, b.top, gradientColors, null, Shader.TileMode.CLAMP)
                        : new LinearGradient(b.left, b.top, b.left, b.bottom, gradientColors, null, Shader.TileMode.CLAMP));
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (gradientColors != null || Color.alpha(fillColor) > 0) {
                canvas.drawPath(fillPath, fillPaint);
            }
            if (strokeWidthPx > 0f && Color.alpha(strokeColor) > 0) {
                canvas.drawPath(strokePath, strokePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float r = Math.min(radiusPx, Math.min(b.width(), b.height()) * 0.5f);
            outline.setRoundRect(b, r);
            if (gradientColors != null && gradientColors.length > 0) {
                outline.setAlpha(Color.alpha(gradientColors[0]) / 255f);
            } else {
                outline.setAlpha(Color.alpha(fillColor) / 255f);
            }
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** 将子视图（如海报、16:9 剧照、进度条）严格按连续曲率路径裁剪的容器，同时提供硬件阴影轮廓。 */
    static final class ClipFrame extends FrameLayout {
        private final Path clipPath = new Path();
        private float radiusPx;

        ClipFrame(Context context, float radiusPx) {
            super(context);
            this.radiusPx = Math.max(0f, radiusPx);
            setWillNotDraw(false);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w > 0 && h > 0) {
                        outline.setRoundRect(0, 0, w, h, Math.min(ClipFrame.this.radiusPx, Math.min(w, h) * 0.5f));
                    }
                }
            });
        }

        void setRadiusPx(float radiusPx) {
            this.radiusPx = Math.max(0f, radiusPx);
            buildPath(clipPath, 0f, 0f, getWidth(), getHeight(), this.radiusPx);
            invalidateOutline();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            buildPath(clipPath, 0f, 0f, w, h, radiusPx);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (getWidth() > 0 && getHeight() > 0 && radiusPx > 0.5f) {
                int save = canvas.save();
                canvas.clipPath(clipPath);
                super.dispatchDraw(canvas);
                canvas.restoreToCount(save);
            } else {
                super.dispatchDraw(canvas);
            }
        }
    }

    /** 严格纯正圆裁剪容器（仅用于演员头像、圆形播放徽标等纯圆元素）。 */
    static final class CircleFrame extends FrameLayout {
        private final Path ovalPath = new Path();

        CircleFrame(Context context) {
            super(context);
            setWillNotDraw(false);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w > 0 && h > 0) {
                        outline.setOval(0, 0, w, h);
                    }
                }
            });
            setClipToOutline(true);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            ovalPath.reset();
            ovalPath.addOval(0f, 0f, w, h, Path.Direction.CW);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (getWidth() > 0 && getHeight() > 0) {
                int save = canvas.save();
                canvas.clipPath(ovalPath);
                super.dispatchDraw(canvas);
                canvas.restoreToCount(save);
            } else {
                super.dispatchDraw(canvas);
            }
        }
    }

    /**
     * 对齐 Apple TV / Infuse 立体暖琥珀金未看折角（纯硬件加速 Canvas 绘制）：
     * - 底层：沿斜边向外羽化的柔和方向性投影，不依赖慢速软件阴影；
     * - 主体：三段暖琥珀金丝滑渐变（右上晨金高光 → 饱满琥珀 → 斜边焦糖暗部）；
     * - 质感层：右上柔光镜面过渡 + 裁剪在三角内侧的细亮折痕倒角，在深暗剧照与浅亮卡通图上皆有立体层次。
     */
    static final class UnwatchedCornerBadge extends View {
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bevelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shadowBand = new Path();
        private final Path tri = new Path();
        private final float shadowMarginPx;
        private final float density;
        private float x0;
        private float y1;

        UnwatchedCornerBadge(Context context) {
            this(context, 4f * context.getResources().getDisplayMetrics().density);
        }

        UnwatchedCornerBadge(Context context, float shadowMarginPx) {
            super(context);
            this.density = context.getResources().getDisplayMetrics().density;
            this.shadowMarginPx = Math.max(2f * density, shadowMarginPx);
            shadowPaint.setStyle(Paint.Style.FILL);
            fillPaint.setStyle(Paint.Style.FILL);
            sheenPaint.setStyle(Paint.Style.FILL);
            bevelPaint.setStyle(Paint.Style.STROKE);
            bevelPaint.setStrokeCap(Paint.Cap.BUTT);
            bevelPaint.setStrokeWidth(1.25f * density);
            bevelPaint.setColor(0x94D6F6FF);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(0.85f * density);
            rimPaint.setColor(0x5A0A4F73);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;

            float s = Math.min(shadowMarginPx, Math.min(w, h) * 0.24f);
            x0 = s;
            y1 = h - s;

            // 主折角严格紧贴右上角 (x0, 0) -> (w, 0) -> (w, y1)
            tri.reset();
            tri.moveTo(x0, 0f);
            tri.lineTo(w, 0f);
            tri.lineTo(w, y1);
            tri.close();

            // 沿斜边向下方/左侧羽化的柔和阴影带（纯 GPU 线性渐变，无锯齿）
            float dx = w - x0;
            float dy = y1;
            float len = (float) Math.hypot(dx, dy);
            float nx = len > 0.001f ? -dy / len : -0.707f;
            float ny = len > 0.001f ? dx / len : 0.707f;
            float shadowDist = s * 1.15f;

            shadowBand.reset();
            shadowBand.moveTo(x0, 0f);
            shadowBand.lineTo(w, y1);
            shadowBand.lineTo(w + nx * shadowDist, y1 + ny * shadowDist);
            shadowBand.lineTo(x0 + nx * shadowDist, ny * shadowDist);
            shadowBand.close();

            float midX = (x0 + w) * 0.5f;
            float midY = y1 * 0.5f;
            shadowPaint.setShader(new LinearGradient(
                    midX, midY,
                    midX + nx * shadowDist, midY + ny * shadowDist,
                    new int[]{0x66000000, 0x26000000, 0x00000000},
                    new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));

            // 明亮极光冰蓝丝带渐变（与全站曜石黑底 + 极光冰蓝强调色统一）
            fillPaint.setShader(new LinearGradient(
                    w, 0f,
                    midX, midY,
                    new int[]{0xFFA8F2FF, 0xFF4AD8FF, 0xFF1495D4},
                    new float[]{0f, 0.54f, 1f},
                    Shader.TileMode.CLAMP));

            // 右上清透冰光高光面
            sheenPaint.setShader(new LinearGradient(
                    w, 0f,
                    x0 + dx * 0.35f, y1 * 0.65f,
                    new int[]{0x66FFFFFF, 0x20CCF6FF, 0x00FFFFFF},
                    new float[]{0f, 0.42f, 1f},
                    Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            canvas.drawPath(shadowBand, shadowPaint);
            canvas.drawPath(tri, fillPaint);
            canvas.drawPath(tri, sheenPaint);

            // 裁剪在折角内侧的柔和亮金折痕与外沿微暗收边
            int save = canvas.save();
            canvas.clipPath(tri);
            float inset = 1.25f * density;
            canvas.drawLine(x0 + inset, 0f, getWidth(), y1 - inset, bevelPaint);
            canvas.drawLine(x0, 0f, getWidth(), y1, rimPaint);
            canvas.restoreToCount(save);
        }
    }

    /**
     * 对齐 Apple TV TVHorizontalShelfFadeController：
     * - 宿主横跨整屏宽，内部 RecyclerView 用侧边 padding 对齐正文安全区；
     * - 仅在对应方向仍可继续滚动时，以纯 GPU 7 阶 Smoothstep 透明遮罩（DST_IN）让滑入边缘留白区的邻卡
     *   自然融进背后的剧照/背景，杜绝实色黑条切开卡片的断层感；
     * - 视口安全区内的完整卡片与聚焦缩放保持 100% 不透明，零变暗、零切影。
     */
    static final class EdgeFadeHost extends FrameLayout {
        private static final float[] CURVE_T = {0.00f, 0.14f, 0.30f, 0.48f, 0.66f, 0.84f, 1.00f};
        private static final float[] CURVE_ALPHA = {1.00f, 0.78f, 0.54f, 0.32f, 0.15f, 0.04f, 0.00f};

        private final View scrollTarget;
        private final Paint leftMaskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rightMaskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int fadeWidthPx;
        private final float outerEdgePx;

        EdgeFadeHost(Context context, RecyclerView recyclerView, int fadeWidthPx, int ignoredBaseColor) {
            this(context, (View) recyclerView, fadeWidthPx);
            recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(RecyclerView rv, int dx, int dy) {
                    invalidate();
                }
            });
        }

        EdgeFadeHost(Context context, android.widget.HorizontalScrollView scrollView, int fadeWidthPx) {
            this(context, (View) scrollView, fadeWidthPx);
            scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> invalidate());
        }

        private EdgeFadeHost(Context context, View target, int fadeWidthPx) {
            super(context);
            this.scrollTarget = target;
            this.fadeWidthPx = Math.max(1, fadeWidthPx);
            this.outerEdgePx = Math.max(1f, 2f * context.getResources().getDisplayMetrics().density);
            setClipChildren(false);
            setClipToPadding(false);
            setWillNotDraw(false);
            PorterDuffXfermode dstIn = new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
            leftMaskPaint.setXfermode(dstIn);
            rightMaskPaint.setXfermode(dstIn);
            addView(target, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            target.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> invalidate());
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0) return;
            float leftInner = Math.min(w * 0.4f, Math.max(outerEdgePx + 8f, fadeWidthPx));
            int n = CURVE_T.length;
            int[] leftColors = new int[n];
            float[] leftStops = new float[n];
            for (int i = 0; i < n; i++) {
                int rev = n - 1 - i;
                int a = Math.round(CURVE_ALPHA[rev] * 255f);
                leftColors[i] = Color.argb(a, 0, 0, 0);
                leftStops[i] = 1f - CURVE_T[rev];
            }
            leftMaskPaint.setShader(new LinearGradient(
                    outerEdgePx, 0f, leftInner, 0f,
                    leftColors, leftStops, Shader.TileMode.CLAMP));

            float rightInner = Math.max(w * 0.6f, Math.min(w - outerEdgePx - 8f, w - fadeWidthPx));
            int[] rightColors = new int[n];
            float[] rightStops = new float[n];
            for (int i = 0; i < n; i++) {
                int a = Math.round(CURVE_ALPHA[i] * 255f);
                rightColors[i] = Color.argb(a, 0, 0, 0);
                rightStops[i] = CURVE_T[i];
            }
            rightMaskPaint.setShader(new LinearGradient(
                    rightInner, 0f, w - outerEdgePx, 0f,
                    rightColors, rightStops, Shader.TileMode.CLAMP));
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            boolean canLeft = scrollTarget.canScrollHorizontally(-1);
            boolean canRight = scrollTarget.canScrollHorizontally(1);
            if (w <= fadeWidthPx * 2 || h <= 0 || (!canLeft && !canRight)) {
                super.dispatchDraw(canvas);
                return;
            }
            int save = canvas.saveLayer(0f, 0f, w, h, null);
            super.dispatchDraw(canvas);
            if (canLeft) {
                canvas.drawRect(0f, 0f, fadeWidthPx, h, leftMaskPaint);
            }
            if (canRight) {
                canvas.drawRect(w - fadeWidthPx, 0f, w, h, rightMaskPaint);
            }
            canvas.restoreToCount(save);
        }
    }
}

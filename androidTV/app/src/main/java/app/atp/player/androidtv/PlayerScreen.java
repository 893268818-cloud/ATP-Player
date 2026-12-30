package app.atp.player.androidtv;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.SubtitleView;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 影院级全屏播放器（完整对齐 Apple TV LocalPlaybackScreen + PlaybackScreen 视觉与 TV 遥控器操作规范）：
 * - 彻底摒弃手机端 PlayerControlView（零画面居中大图标遮挡、零手机返回键、零重复齿轮）；
 * - 100% 电视标准遥控器交互：
 *   · 隐藏态：按 ← / → 立刻呼出 HUD 聚焦进度条并步进预览快退/快进（连按自动提速 ±15s → ±30s → ±60s，650ms 停顿自动跳转或按确认立即跳转）；
 *             按 ↑ / ↓ 呼出控制栏并落焦到进度条；按确认/播放暂停键立即切换暂停并保持控制栏常显；按返回键直接退出；
 *   · 进度条聚焦态：← / → 100% 稳定连续调节进度（永不跑焦），上方实时跟随亮白胶囊时间气泡，确认键立即跳转/暂停，↓ 落入下方精简功能栏，↑ 隐藏控制栏；
 *   · 底部精简功能栏：暂停/继续、-15s、+15s、线路切换、去广告/防跑马灯、音画字幕、连播开关、下一集；展开选项采用内联磨砂玻璃抽屉，绝不弹丑陋弹窗；
 *   · 返回键层级：抽屉展开先收抽屉 → 预览拖动先取消预览 → 播放中 HUD 显示先隐藏 HUD → 已暂停或隐藏态直接退出回到选集；
 *   · 播放中 5 秒无操作自动淡出 HUD，暂停与预览拖动期间永不自动隐藏。
 */
@OptIn(markerClass = UnstableApi.class)
final class PlayerScreen {
    private static final long[] MARQUEE_SAMPLE_DELAYS_MS = {900L, 2600L, 5500L, 10_500L, 18_500L};
    private static final long HUD_AUTO_HIDE_MS = 2200L;
    private static final long HUD_QUICK_HIDE_MS = 1200L;
    private static final long DRAWER_AUTO_HIDE_MS = 6500L;
    private static final long SCRUB_COMMIT_DELAY_MS = 650L;
    private static final long SCRUB_STREAK_WINDOW_MS = 750L;

    interface ProgressSink {
        void onProgress(long positionMs, long durationMs);
    }

    private enum DrawerType {
        NONE,
        LINES,
        SHIELD,
        TRACKS
    }

    private final Activity activity;
    private final TvUi ui;
    private final Catalog catalog;
    private final ExecutorService network;
    private final ExecutorService visionPool = Executors.newSingleThreadExecutor();
    private final AdShieldPrefs prefs;
    private final Runnable onClose;
    private final Runnable onNextEpisode;
    private final ProgressSink progressSink;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final FrameLayout root;
    private final AspectRatioFrameLayout aspectFrame;
    private final TextureView textureView;
    private final SubtitleView subtitleView;
    private final View marqueeMask;

    // 影院全屏 HUD 层（顶部信息 + 底部进度条、内联抽屉与精简按钮行）
    private final FrameLayout hudOverlay;
    private final View bottomScrim;
    private final TextView headerTitle;
    private final TextView headerLineBadge;
    private final TextView headerResBadge;
    private final TextView headerAdBadge;
    private final TextView headerNextHint;
    private final TextView headerHintPill;

    // 底部内联玻璃抽屉（线路 / 去广告与防跑马灯 / 音画字幕）
    private final LinearLayout drawerCard;
    private final TextView drawerTitleView;
    private final LinearLayout drawerItemsRow;

    // Apple TV 风格独占整行可聚焦进度条 + 实时时间行
    private final TvScrubberView scrubberView;
    private final TextView currentTimeView;
    private final TextView scrubHintView;
    private final TextView remainingTimeView;
    private final TextView totalTimeView;

    // 底部精简操作按钮行（6 个核心高频项，移除与进度条重复的 -15s/+15s）
    private final LinearLayout actionRow;
    private final Button playPauseBtn;
    private final Button lineBtn;
    private final Button shieldBtn;
    private final Button tracksBtn;
    private final Button autoNextBtn;
    private final Button nextEpBtn;

    // 中央加载胶囊 / 失败面板
    private final LinearLayout loadingPill;
    private final TextView loadingText;
    private final LinearLayout errorPanel;
    private final TextView errorMessageView;
    private final Button errorRetryBtn;

    // 右上角精致盾牌轻提示（对齐 Apple TV PlaybackScreen）
    private final TextView noticeToast;

    // 右下角 3 秒自动连播倒计时浮卡
    private final LinearLayout autoNextCard;
    private final TextView autoNextHeaderText;
    private final TextView autoNextEpText;
    private final Button autoNextPlayNowBtn;
    private final Button autoNextCancelBtn;

    private final Catalog.Title title;
    private final Catalog.Episode episode;
    private final Catalog.Episode upcomingEpisode;
    private final List<Catalog.Candidate> candidates;
    private final boolean automatic;
    private final long initialResumeMs;

    private ExoPlayer player;
    private int candidateIndex = 0;
    private int activeCandidatePos = 0;
    private boolean playbackStarted = false;
    private boolean fatalErrorVisible = false;
    private long lastObservedPosMs = 0L;
    private long lastObservedDurMs = 0L;
    private Catalog.Stream activeStream;
    private boolean activeUsingCleanProxy = false;
    private String activeLineName = "";
    private String activeAdSummary = "";
    private double activeMarqueeTopPct = 0.0;
    private MarqueeShield.Detection lastDetection;
    private int marqueeSampleStep = 0;
    private int marqueeSeekRechecks = 0;

    // HUD / 遥控器交互状态
    private boolean hudVisible = false;
    private DrawerType activeDrawer = DrawerType.NONE;
    private Long scrubPreviewMs = null;
    private long scrubDeltaPreviewMs = 0L;
    private int consecutiveScrubCount = 0;
    private long lastScrubTimestampMs = 0L;
    private int swallowUpKeyCode = KeyEvent.KEYCODE_UNKNOWN;

    private boolean autoNextActive = false;
    private int autoNextRemainingSec = 3;
    private boolean closed = false;
    private int sessionGen = 0;

    private Runnable pendingMarqueeTask;
    private Runnable pendingNoticeHide;
    private Runnable pendingCountdownTick;
    private Runnable pendingHudHide;
    private Runnable pendingSeekCommit;

    // 250ms 轻量 HUD 进度条刷新（仅 HUD 可见时运行）
    private final Runnable hudTick = new Runnable() {
        @Override
        public void run() {
            if (closed || player == null) return;
            if (hudVisible) {
                refreshHudPlaybackMetrics();
                main.postDelayed(this, 250L);
            }
        }
    };

    // 3 秒历史进度落盘与跑马灯重检
    private final Runnable progressTicker = new Runnable() {
        @Override
        public void run() {
            if (closed || player == null) return;
            long pos = Math.max(0L, player.getCurrentPosition());
            long dur = Math.max(0L, player.getDuration());
            if (dur > 10_000L && pos > 1000L) {
                if (playbackStarted && Math.abs(pos - lastObservedPosMs) >= 4000L
                        && prefs.getMarqueeMode() == MarqueeShield.Mode.AUTO
                        && (lastDetection == null || !lastDetection.detected())
                        && marqueeSeekRechecks < 3) {
                    marqueeSeekRechecks++;
                    scheduleMarqueeSampling(true, sessionGen);
                }
                lastObservedPosMs = pos;
                lastObservedDurMs = dur;
                if (progressSink != null) progressSink.onProgress(pos, dur);
            }
            main.postDelayed(this, 3000L);
        }
    };

    PlayerScreen(Activity activity, TvUi ui, Catalog catalog, ExecutorService network,
                 AdShieldPrefs prefs,
                 Catalog.Title title, Catalog.Episode episode, Catalog.Episode upcomingEpisode,
                 List<Catalog.Candidate> candidates, boolean automatic, long resumePositionMs,
                 ProgressSink progressSink, Runnable onNextEpisode, Runnable onClose) {
        this(activity, ui, catalog, network, prefs, title, "", episode, upcomingEpisode,
                candidates, automatic, resumePositionMs, progressSink, onNextEpisode, onClose);
    }

    PlayerScreen(Activity activity, TvUi ui, Catalog catalog, ExecutorService network,
                 AdShieldPrefs prefs,
                 Catalog.Title title, String seasonLabel, Catalog.Episode episode, Catalog.Episode upcomingEpisode,
                 List<Catalog.Candidate> candidates, boolean automatic, long resumePositionMs,
                 ProgressSink progressSink, Runnable onNextEpisode, Runnable onClose) {
        this.activity = activity;
        this.ui = ui;
        this.catalog = catalog;
        this.network = network;
        this.prefs = prefs;
        this.title = title;
        this.episode = episode;
        this.upcomingEpisode = upcomingEpisode;
        this.candidates = new ArrayList<>(candidates);
        this.automatic = automatic;
        this.initialResumeMs = Math.max(0L, resumePositionMs);
        this.progressSink = progressSink;
        this.onNextEpisode = onNextEpisode;
        this.onClose = onClose;

        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(ui.context());
        root.setBackgroundColor(Color.BLACK);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);

        // 1) 视频画幅容器（TextureView 支持硬件解码 + 极速帧采样供 MarqueeShield 自动识别）
        aspectFrame = new AspectRatioFrameLayout(ui.context());
        aspectFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        textureView = new TextureView(ui.context());
        aspectFrame.addView(textureView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        marqueeMask = new View(ui.context());
        marqueeMask.setBackgroundColor(Color.BLACK);
        marqueeMask.setVisibility(View.GONE);
        aspectFrame.addView(marqueeMask, new FrameLayout.LayoutParams(TvUi.MATCH, 0, Gravity.TOP));
        aspectFrame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateMarqueeMaskLayout());
        root.addView(aspectFrame, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH, Gravity.CENTER));

        // 2) 字幕渲染层
        subtitleView = new SubtitleView(ui.context());
        root.addView(subtitleView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 3) Apple TV 影院播放 HUD 浮层（全贴边渐隐遮罩 + 顶部信息 + 底部内联抽屉 / 进度条 / 精简按钮栏）
        hudOverlay = new FrameLayout(ui.context());
        hudOverlay.setVisibility(View.GONE);
        hudOverlay.setAlpha(0f);
        hudOverlay.setClipChildren(false);
        hudOverlay.setClipToPadding(false);

        View topScrim = new View(ui.context());
        topScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xD6000000, 0x8A000000, 0x2E000000, 0x00000000}));
        hudOverlay.addView(topScrim, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(170), Gravity.TOP));

        bottomScrim = new View(ui.context());
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0x45000000, 0xB5000000, 0xF2000000}));
        hudOverlay.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(250), Gravity.BOTTOM));

        // 3a) 顶部剧集信息栏（纯展示不抢焦点，完整对齐 Apple TV LocalPlaybackScreen + PlaybackEpisodeHeaderOverlayView）
        LinearLayout topHeader = ui.row();
        topHeader.setGravity(Gravity.TOP);
        topHeader.setPadding(ui.dp(48), ui.dp(28), ui.dp(48), ui.dp(16));

        LinearLayout titleCol = ui.column();
        String headLabel = formatHeadline(title.name(), seasonLabel, episode != null ? episode.name() : "");
        headerTitle = ui.text(headLabel, 21f, TvUi.INK, true);
        headerTitle.setSingleLine(true);
        headerTitle.setEllipsize(TextUtils.TruncateAt.END);
        headerTitle.setShadowLayer(ui.dpf(6f), 0f, ui.dpf(2f), 0xAA000000);
        titleCol.addView(headerTitle);

        ui.gap(titleCol, 6);
        LinearLayout metaBadges = ui.row();
        metaBadges.setGravity(Gravity.CENTER_VERTICAL);

        headerLineBadge = makeInfoBadge("", 0x85000000, 0xEBF6F7F9);
        headerLineBadge.setVisibility(View.GONE);
        metaBadges.addView(headerLineBadge);

        headerResBadge = makeInfoBadge("", 0x85000000, 0xEBF6F7F9);
        headerResBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        resLp.leftMargin = ui.dp(8);
        metaBadges.addView(headerResBadge, resLp);

        headerAdBadge = makeInfoBadge("", 0x990D2434, TvUi.GOLD_BRIGHT);
        headerAdBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        adLp.leftMargin = ui.dp(8);
        metaBadges.addView(headerAdBadge, adLp);

        headerNextHint = ui.text(
                upcomingEpisode != null ? "·  下一集 " + upcomingEpisode.name() : "",
                12f, 0xDCF6F7F9, true);
        headerNextHint.setSingleLine(true);
        headerNextHint.setEllipsize(TextUtils.TruncateAt.END);
        headerNextHint.setShadowLayer(ui.dpf(6f), 0f, ui.dpf(1.5f), 0xDD000000);
        headerNextHint.setVisibility(upcomingEpisode != null ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams nhLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        nhLp.leftMargin = ui.dp(10);
        metaBadges.addView(headerNextHint, nhLp);

        titleCol.addView(metaBadges);
        topHeader.addView(titleCol, new LinearLayout.LayoutParams(0, TvUi.WRAP, 1f));

        headerHintPill = ui.text("← → 调节进度 · ↓ 功能栏 · 返回隐藏", 11.5f, 0xCCF6F7F9, false);
        headerHintPill.setPadding(ui.dp(13), ui.dp(6), ui.dp(13), ui.dp(6));
        headerHintPill.setBackground(ui.squircle(0x88000000, TvUi.RADIUS_BUTTON));
        LinearLayout.LayoutParams hpLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        hpLp.leftMargin = ui.dp(18);
        hpLp.topMargin = ui.dp(2);
        topHeader.addView(headerHintPill, hpLp);

        hudOverlay.addView(topHeader, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP, Gravity.TOP));

        // 3b) 底部影院控制面板（内联玻璃抽屉 + 独占整行进度条 + 精简操作按钮行）
        LinearLayout bottomDeck = ui.column();
        bottomDeck.setPadding(ui.dp(48), ui.dp(12), ui.dp(48), ui.dp(28));

        // 内联磨砂玻璃抽屉（无边框深底 + 柔和投影，点击线路 / 去广告 / 音画字幕时原地展开）
        drawerCard = ui.column();
        drawerCard.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        drawerCard.setBackground(ui.squircle(TvUi.DIALOG_BG, TvUi.RADIUS_PANEL));
        drawerCard.setElevation(ui.dpf(16f));
        drawerCard.setVisibility(View.GONE);

        drawerTitleView = ui.text("", 13f, TvUi.INK, true);
        drawerCard.addView(drawerTitleView);
        ui.gap(drawerCard, 8);

        HorizontalScrollView drawerScroll = new HorizontalScrollView(ui.context());
        drawerScroll.setHorizontalScrollBarEnabled(false);
        drawerScroll.setClipChildren(true);
        drawerScroll.setClipToPadding(true);
        drawerItemsRow = ui.row();
        drawerItemsRow.setPadding(ui.dp(2), ui.dp(4), ui.dp(24), ui.dp(4));
        drawerScroll.addView(drawerItemsRow, new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        drawerCard.addView(new Squircle.EdgeFadeHost(ui.context(), drawerScroll, ui.dp(24)),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        LinearLayout.LayoutParams drawerLp = new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP);
        drawerLp.bottomMargin = ui.dp(10);
        bottomDeck.addView(drawerCard, drawerLp);

        // 原生独占整行可聚焦进度条（含顶部悬浮时间气泡 + 纯正圆游标）
        scrubberView = new TvScrubberView(ui.context());
        scrubberView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                FocusSound.playTick();
                resetAutoHideIfPlaying();
            }
            scrubberView.setScrubberFocused(hasFocus);
            refreshScrubHintText();
            refreshTopKeyHint();
        });
        scrubberView.setOnClickListener(v -> onScrubberConfirm());
        bottomDeck.addView(scrubberView, new LinearLayout.LayoutParams(TvUi.MATCH, ui.dp(50)));

        // 时间行（左：当前/预览时间 + 操作提示；右：剩余时间 / 总时长）
        LinearLayout timeRow = ui.row();
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        timeRow.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(10));

        currentTimeView = ui.text("00:00", 13.5f, TvUi.INK, true);
        currentTimeView.setFontFeatureSettings("tnum");
        timeRow.addView(currentTimeView);

        scrubHintView = ui.text("", 11.5f, 0xC4F6F7F9, false);
        scrubHintView.setPadding(ui.dp(10), 0, 0, 0);
        timeRow.addView(scrubHintView, new LinearLayout.LayoutParams(0, TvUi.WRAP, 1f));

        remainingTimeView = ui.text("-00:00", 13.5f, 0xD8F6F7F9, true);
        remainingTimeView.setFontFeatureSettings("tnum");
        timeRow.addView(remainingTimeView);

        totalTimeView = ui.text("", 11.5f, 0x8CF6F7F9, false);
        totalTimeView.setFontFeatureSettings("tnum");
        totalTimeView.setPadding(ui.dp(6), 0, 0, 0);
        timeRow.addView(totalTimeView);
        bottomDeck.addView(timeRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 底部精简操作按钮行（6 枚核心单色胶囊：暂停 / 线路 / 去广告 / 音画字幕 / 连播 / 下一集，快进快退由上方进度条直控）
        actionRow = ui.row();
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, ui.dp(2), 0, ui.dp(2));

        playPauseBtn = makeHudPill("❚❚  暂停", true, this::togglePauseFromControl);
        actionRow.addView(playPauseBtn);

        lineBtn = makeHudPill("线路", false, () -> toggleDrawer(DrawerType.LINES));
        addActionPill(lineBtn);

        shieldBtn = makeHudPill("去广告", false, () -> toggleDrawer(DrawerType.SHIELD));
        addActionPill(shieldBtn);

        tracksBtn = makeHudPill("≡  音画字幕", false, () -> toggleDrawer(DrawerType.TRACKS));
        addActionPill(tracksBtn);

        autoNextBtn = makeHudPill("", false, () -> {
            boolean next = !prefs.isAutoPlayNext();
            prefs.setAutoPlayNext(next);
            refreshActionButtonStates();
            showNotice(next ? "已开启自动播放下一集" : "已关闭自动播放下一集");
            resetAutoHideIfPlaying();
        });
        autoNextBtn.setVisibility(upcomingEpisode != null && onNextEpisode != null ? View.VISIBLE : View.GONE);
        addActionPill(autoNextBtn);

        nextEpBtn = makeHudPill("⏭  下一集", false, () -> {
            cancelAutoNext();
            if (onNextEpisode != null) onNextEpisode.run();
        });
        nextEpBtn.setVisibility(upcomingEpisode != null && onNextEpisode != null ? View.VISIBLE : View.GONE);
        addActionPill(nextEpBtn);

        bottomDeck.addView(actionRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        hudOverlay.addView(bottomDeck, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP, Gravity.BOTTOM));

        root.addView(hudOverlay, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 4) 右上角盾牌轻提示胶囊（无多余边框，靠深底与柔和投影浮起）
        noticeToast = ui.text("", 12.5f, TvUi.INK, true);
        noticeToast.setPadding(ui.dp(15), ui.dp(8), ui.dp(15), ui.dp(8));
        noticeToast.setBackground(ui.squircle(0xEB131822, TvUi.RADIUS_PANEL));
        noticeToast.setElevation(ui.dpf(12f));
        noticeToast.setVisibility(View.GONE);
        FrameLayout.LayoutParams nLp = new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.TOP | Gravity.END);
        nLp.setMargins(0, ui.dp(28), ui.dp(44), 0);
        root.addView(noticeToast, nLp);

        // 5) 中央 Apple TV 风格无边框加载胶囊
        loadingPill = ui.row();
        loadingPill.setGravity(Gravity.CENTER_VERTICAL);
        loadingPill.setPadding(ui.dp(22), ui.dp(14), ui.dp(24), ui.dp(14));
        loadingPill.setBackground(ui.squircle(0xEE131822, TvUi.RADIUS_PANEL));
        loadingPill.setElevation(ui.dpf(16f));
        ProgressBar spinner = new ProgressBar(ui.context());
        loadingPill.addView(spinner, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        ui.hgap(loadingPill, 12);
        loadingText = ui.text("正在测速选线并过滤广告…", 14f, TvUi.INK, true);
        loadingText.setSingleLine(true);
        loadingText.setMaxWidth(ui.dp(460));
        loadingPill.addView(loadingText, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        root.addView(loadingPill, new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.CENTER));

        // 6) 中央无边框错误面板（对齐 Apple TV PlaybackScreen 错误卡片）
        errorPanel = ui.column();
        errorPanel.setGravity(Gravity.CENTER_HORIZONTAL);
        errorPanel.setPadding(ui.dp(34), ui.dp(28), ui.dp(34), ui.dp(28));
        errorPanel.setBackground(ui.squircle(TvUi.DIALOG_BG, TvUi.RADIUS_PANEL));
        errorPanel.setElevation(ui.dpf(24f));
        errorPanel.setVisibility(View.GONE);
        TextView errTitle = ui.text(headLabel, 17f, TvUi.INK, true);
        errTitle.setGravity(Gravity.CENTER);
        errorPanel.addView(errTitle);
        ui.gap(errorPanel, 8);
        errorMessageView = ui.text("", 13.5f, TvUi.MUTED, false);
        errorMessageView.setGravity(Gravity.CENTER);
        errorMessageView.setMaxWidth(ui.dp(440));
        errorMessageView.setLineSpacing(ui.dp(3), 1.15f);
        errorPanel.addView(errorMessageView);
        ui.gap(errorPanel, 18);

        LinearLayout errBtns = ui.row();
        errBtns.setGravity(Gravity.CENTER);
        errorRetryBtn = ui.primaryPill("重试", () -> {
            candidateIndex = 0;
            tryNextCandidate();
        });
        errorRetryBtn.setFocusableInTouchMode(true);
        errBtns.addView(errorRetryBtn);
        if (upcomingEpisode != null && onNextEpisode != null) {
            ui.hgap(errBtns, 10);
            Button errNext = ui.panelButton("播放下一集", () -> {
                cancelAutoNext();
                onNextEpisode.run();
            });
            errNext.setFocusableInTouchMode(true);
            errBtns.addView(errNext);
        }
        ui.hgap(errBtns, 10);
        Button errBack = ui.panelButton("返回选集", this::close);
        errBack.setFocusableInTouchMode(true);
        errBtns.addView(errBack);
        errorPanel.addView(errBtns);
        root.addView(errorPanel, new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.CENTER));

        // 7) 右下角 Apple TV 风格 3 秒自动连播浮卡（无边框实底 + 柔和投影）
        autoNextCard = ui.column();
        autoNextCard.setPadding(ui.dp(22), ui.dp(18), ui.dp(22), ui.dp(16));
        autoNextCard.setBackground(ui.squircle(TvUi.DIALOG_BG, TvUi.RADIUS_PANEL));
        autoNextCard.setElevation(ui.dpf(24f));
        autoNextCard.setVisibility(View.GONE);
        autoNextHeaderText = ui.text("即将播放下一集 · 3 秒", 13.5f, TvUi.GOLD, true);
        autoNextCard.addView(autoNextHeaderText);
        ui.gap(autoNextCard, 6);
        autoNextEpText = ui.text(upcomingEpisode != null ? upcomingEpisode.name() : "", 15.5f, TvUi.INK, true);
        autoNextEpText.setSingleLine(true);
        autoNextEpText.setEllipsize(TextUtils.TruncateAt.END);
        autoNextCard.addView(autoNextEpText);
        ui.gap(autoNextCard, 12);
        LinearLayout anRow = ui.row();
        autoNextPlayNowBtn = ui.primaryPill("▶  立即播放", () -> {
            cancelAutoNext();
            if (onNextEpisode != null) onNextEpisode.run();
        });
        autoNextPlayNowBtn.setFocusableInTouchMode(true);
        autoNextPlayNowBtn.setMinHeight(ui.dp(36));
        autoNextPlayNowBtn.setMinimumHeight(ui.dp(36));
        anRow.addView(autoNextPlayNowBtn);
        ui.hgap(anRow, 8);
        autoNextCancelBtn = ui.panelButton("取消", this::cancelAutoNext);
        autoNextCancelBtn.setFocusableInTouchMode(true);
        autoNextCancelBtn.setMinHeight(ui.dp(36));
        autoNextCancelBtn.setMinimumHeight(ui.dp(36));
        anRow.addView(autoNextCancelBtn);
        autoNextCard.addView(anRow);
        ui.gap(autoNextCard, 8);
        autoNextCard.addView(ui.text("按返回键取消", 11f, TvUi.SUBTLE, false));

        FrameLayout.LayoutParams anLp = new FrameLayout.LayoutParams(ui.dp(300), TvUi.WRAP, Gravity.BOTTOM | Gravity.END);
        anLp.setMargins(0, 0, ui.dp(44), ui.dp(36));
        root.addView(autoNextCard, anLp);

        // 兼容触屏/空鼠点击画面唤醒或隐藏控制栏
        root.setOnClickListener(v -> {
            if (fatalErrorVisible || autoNextActive) return;
            if (!hudVisible) {
                revealHud(scrubberView, true);
            } else if (player != null && player.isPlaying() && activeDrawer == DrawerType.NONE) {
                hideHud();
            }
        });

        refreshActionButtonStates();
        initPlayer();
        applyMarqueePreferenceImmediate();
        tryNextCandidate();
    }

    View view() {
        return root;
    }

    // ==================== 标准 TV 遥控器按键引擎 ====================

    boolean handleKeyEvent(KeyEvent event) {
        if (closed) return false;
        int code = event.getKeyCode();
        int action = event.getAction();

        // 吞掉本类在 ACTION_DOWN 中已消费按键的配对 ACTION_UP，杜绝落焦切换后误触点击
        if (action == KeyEvent.ACTION_UP) {
            if (swallowUpKeyCode == code) {
                swallowUpKeyCode = KeyEvent.KEYCODE_UNKNOWN;
                return true;
            }
            return false;
        }
        if (action != KeyEvent.ACTION_DOWN) return false;

        // 致命错误页交由系统默认焦点在「重试 / 下一集 / 返回选集」之间导航，仅拦截返回键
        if (fatalErrorVisible) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                close();
                return true;
            }
            return false;
        }

        // 自动连播倒计时激活态：返回取消、播放暂停键立即切下一集
        if (autoNextActive) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                cancelAutoNext();
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY) {
                cancelAutoNext();
                if (onNextEpisode != null) onNextEpisode.run();
                return true;
            }
            return false;
        }

        // 1) 返回键（严格对齐 Apple TV LocalPlaybackScreen.handleExitCommand 分层退避）
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            swallowUpKeyCode = code;
            if (activeDrawer != DrawerType.NONE) {
                closeDrawer(true);
                return true;
            }
            if (scrubPreviewMs != null) {
                cancelScrubPreview();
                resetAutoHideIfPlaying();
                return true;
            }
            if (hudVisible) {
                if (isPlayerPaused()) {
                    close();
                } else {
                    hideHud();
                }
                return true;
            }
            close();
            return true;
        }

        // 2) 专用媒体键（播放/暂停、快进、快退、下一集）
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            swallowUpKeyCode = code;
            togglePauseFromRemote();
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY && player != null) {
            swallowUpKeyCode = code;
            player.play();
            refreshActionButtonStates();
            revealHud(scrubberView, true);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PAUSE && player != null) {
            swallowUpKeyCode = code;
            player.pause();
            refreshActionButtonStates();
            revealHud(playPauseBtn, false);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            swallowUpKeyCode = code;
            stepScrub(true, true);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_REWIND) {
            swallowUpKeyCode = code;
            stepScrub(false, true);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT && upcomingEpisode != null && onNextEpisode != null) {
            swallowUpKeyCode = code;
            cancelAutoNext();
            onNextEpisode.run();
            return true;
        }

        // 3) 菜单键：唤起 HUD 并展开屏蔽/设置抽屉
        if (code == KeyEvent.KEYCODE_MENU) {
            swallowUpKeyCode = code;
            if (!hudVisible) {
                revealHud(shieldBtn, true);
                openDrawer(DrawerType.SHIELD);
            } else {
                toggleDrawer(DrawerType.SHIELD);
            }
            return true;
        }

        // 4) HUD 隐藏态（纯净全屏观影态）标准 TV 交互
        if (!hudVisible) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                swallowUpKeyCode = code;
                stepScrub(code == KeyEvent.KEYCODE_DPAD_RIGHT, true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP) {
                swallowUpKeyCode = code;
                revealHud(scrubberView, true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                swallowUpKeyCode = code;
                togglePauseFromRemote();
                return true;
            }
            return false;
        }

        // 5) HUD 显示态：每次按键都重置 5 秒自动隐藏计时器
        resetAutoHideIfPlaying();
        View focused = activity.getCurrentFocus();

        // 5a) 焦点在进度条上：← → 100% 精准连续调进度，↓ 进按钮栏，↑ 进抽屉或收起 HUD，确认即刻跳转/暂停
        if (focused == scrubberView || focused == root || focused == null) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                swallowUpKeyCode = code;
                if (focused != scrubberView) scrubberView.requestFocus();
                stepScrub(code == KeyEvent.KEYCODE_DPAD_RIGHT, true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                swallowUpKeyCode = code;
                playPauseBtn.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                swallowUpKeyCode = code;
                if (activeDrawer != DrawerType.NONE) {
                    focusFirstDrawerItem();
                } else if (!isPlayerPaused()) {
                    hideHud();
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                swallowUpKeyCode = code;
                onScrubberConfirm();
                return true;
            }
            return false;
        }

        // 5b) 焦点在底部按钮栏内：确定性水平切换，↑ 稳定回进度条，↓ 锁在按钮栏，确认键直达点击
        if (isDescendantOf(focused, actionRow)) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                swallowUpKeyCode = code;
                scrubberView.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                swallowUpKeyCode = code;
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                swallowUpKeyCode = code;
                moveHorizontalFocus(actionRow, focused, code == KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                swallowUpKeyCode = code;
                focused.performClick();
                return true;
            }
            return false;
        }

        // 5c) 焦点在内联玻璃抽屉内：确定性水平切换，↓ 回进度条，↑ 锁在抽屉内，确认键直达点击
        if (isDescendantOf(focused, drawerCard)) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                swallowUpKeyCode = code;
                scrubberView.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                swallowUpKeyCode = code;
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                swallowUpKeyCode = code;
                moveHorizontalFocus(drawerItemsRow, focused, code == KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                swallowUpKeyCode = code;
                focused.performClick();
                return true;
            }
            return false;
        }

        return false;
    }

    private void onScrubberConfirm() {
        if (scrubPreviewMs != null) {
            commitSeekNow(scrubPreviewMs);
        } else {
            togglePauseFromControl();
        }
    }

    private void togglePauseFromRemote() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            refreshActionButtonStates();
            revealHud(playPauseBtn, false);
        } else {
            player.play();
            refreshActionButtonStates();
            revealHud(scrubberView, false);
            resetAutoHideIfPlaying(HUD_QUICK_HIDE_MS);
        }
    }

    private void togglePauseFromControl() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            cancelPendingHudHide();
        } else {
            player.play();
            resetAutoHideIfPlaying(HUD_QUICK_HIDE_MS);
        }
        refreshActionButtonStates();
        refreshHudPlaybackMetrics();
    }

    private void stepScrub(boolean forward, boolean focusScrubber) {
        if (player == null) return;
        long now = System.currentTimeMillis();
        if (now - lastScrubTimestampMs < SCRUB_STREAK_WINDOW_MS) {
            consecutiveScrubCount++;
        } else {
            consecutiveScrubCount = 1;
        }
        lastScrubTimestampMs = now;

        long deltaMs = computeScrubDeltaMs(consecutiveScrubCount, forward);
        long baseMs = scrubPreviewMs != null ? scrubPreviewMs : Math.max(0L, player.getCurrentPosition());
        long durationMs = Math.max(0L, player.getDuration());
        long targetMs = clampSeekTargetMs(baseMs + deltaMs, durationMs);

        scrubPreviewMs = targetMs;
        scrubDeltaPreviewMs = deltaMs;

        if (!hudVisible) {
            revealHud(focusScrubber ? scrubberView : null, false);
        } else if (focusScrubber && !scrubberView.hasFocus()) {
            scrubberView.requestFocus();
        }
        cancelPendingHudHide();
        refreshHudPlaybackMetrics();
        refreshScrubHintText();

        if (pendingSeekCommit != null) main.removeCallbacks(pendingSeekCommit);
        pendingSeekCommit = () -> {
            if (scrubPreviewMs != null) {
                commitSeekNow(scrubPreviewMs);
            }
        };
        main.postDelayed(pendingSeekCommit, SCRUB_COMMIT_DELAY_MS);
    }

    private void commitSeekNow(long targetMs) {
        if (pendingSeekCommit != null) {
            main.removeCallbacks(pendingSeekCommit);
            pendingSeekCommit = null;
        }
        if (player != null) {
            player.seekTo(Math.max(0L, targetMs));
        }
        scrubPreviewMs = null;
        scrubDeltaPreviewMs = 0L;
        consecutiveScrubCount = 0;
        refreshHudPlaybackMetrics();
        refreshScrubHintText();
        resetAutoHideIfPlaying(HUD_QUICK_HIDE_MS);
    }

    private void cancelScrubPreview() {
        if (pendingSeekCommit != null) {
            main.removeCallbacks(pendingSeekCommit);
            pendingSeekCommit = null;
        }
        scrubPreviewMs = null;
        scrubDeltaPreviewMs = 0L;
        consecutiveScrubCount = 0;
        refreshHudPlaybackMetrics();
        refreshScrubHintText();
    }

    // ==================== HUD 显隐与内联抽屉 ====================

    private void revealHud(View focusTarget, boolean autoHide) {
        if (closed || fatalErrorVisible || autoNextActive) return;
        boolean wasVisible = hudVisible;
        hudVisible = true;
        refreshActionButtonStates();
        refreshHudPlaybackMetrics();
        refreshScrubHintText();
        refreshTopKeyHint();
        syncNoticeToastOffset();

        if (!wasVisible) {
            hudOverlay.setVisibility(View.VISIBLE);
            hudOverlay.animate().cancel();
            hudOverlay.animate().alpha(1f).setDuration(180).start();
            main.removeCallbacks(hudTick);
            main.post(hudTick);
        }
        if (focusTarget != null) {
            focusTarget.post(focusTarget::requestFocus);
        }
        if (autoHide) {
            resetAutoHideIfPlaying();
        } else {
            cancelPendingHudHide();
        }
    }

    private void hideHud() {
        cancelPendingHudHide();
        if (!hudVisible) return;
        hudVisible = false;
        syncNoticeToastOffset();
        activeDrawer = DrawerType.NONE;
        drawerCard.setVisibility(View.GONE);
        updateBottomScrimHeight();
        cancelScrubPreview();
        main.removeCallbacks(hudTick);

        hudOverlay.animate().cancel();
        if (ui.reduceMotion()) {
            hudOverlay.setAlpha(0f);
            hudOverlay.setVisibility(View.GONE);
        } else {
            hudOverlay.animate().alpha(0f).setDuration(130)
                    .withEndAction(() -> {
                        if (!hudVisible) hudOverlay.setVisibility(View.GONE);
                    })
                    .start();
        }
        root.post(root::requestFocus);
    }

    private void resetAutoHideIfPlaying() {
        long delay = activeDrawer != DrawerType.NONE ? DRAWER_AUTO_HIDE_MS : HUD_AUTO_HIDE_MS;
        resetAutoHideIfPlaying(delay);
    }

    private void resetAutoHideIfPlaying(long customDelayMs) {
        cancelPendingHudHide();
        if (!hudVisible || isPlayerPaused() || scrubPreviewMs != null) return;
        pendingHudHide = () -> {
            if (!closed && hudVisible && !isPlayerPaused() && scrubPreviewMs == null) {
                hideHud();
            }
        };
        long delay = activeDrawer != DrawerType.NONE ? DRAWER_AUTO_HIDE_MS : customDelayMs;
        main.postDelayed(pendingHudHide, delay);
    }

    private void cancelPendingHudHide() {
        if (pendingHudHide != null) {
            main.removeCallbacks(pendingHudHide);
            pendingHudHide = null;
        }
    }

    private void toggleDrawer(DrawerType type) {
        if (activeDrawer == type) {
            closeDrawer(false);
        } else {
            openDrawer(type);
        }
    }

    private void openDrawer(DrawerType type) {
        activeDrawer = type;
        rebuildDrawerContent(type);
        drawerCard.setVisibility(View.VISIBLE);
        drawerCard.setAlpha(0f);
        drawerCard.animate().cancel();
        drawerCard.animate().alpha(1f).setDuration(150).start();
        updateBottomScrimHeight();
        refreshActionButtonStates();
        refreshTopKeyHint();
        focusFirstDrawerItem();
        resetAutoHideIfPlaying();
    }

    private void closeDrawer(boolean restoreButtonFocus) {
        DrawerType prev = activeDrawer;
        activeDrawer = DrawerType.NONE;
        drawerCard.setVisibility(View.GONE);
        updateBottomScrimHeight();
        refreshActionButtonStates();
        refreshTopKeyHint();
        if (restoreButtonFocus) {
            Button backTarget = switch (prev) {
                case LINES -> lineBtn;
                case SHIELD -> shieldBtn;
                case TRACKS -> tracksBtn;
                case NONE -> scrubberView != null ? null : playPauseBtn;
            };
            if (backTarget != null) backTarget.post(backTarget::requestFocus);
        }
        resetAutoHideIfPlaying();
    }

    private void updateBottomScrimHeight() {
        ViewGroup.LayoutParams lp = bottomScrim.getLayoutParams();
        int targetH = activeDrawer != DrawerType.NONE ? ui.dp(340) : ui.dp(250);
        if (lp.height != targetH) {
            lp.height = targetH;
            bottomScrim.setLayoutParams(lp);
        }
    }

    private void focusFirstDrawerItem() {
        if (drawerItemsRow.getChildCount() <= 0) return;
        View target = drawerItemsRow.getChildAt(0);
        for (int i = 0; i < drawerItemsRow.getChildCount(); i++) {
            View child = drawerItemsRow.getChildAt(i);
            if (child.isSelected()) {
                target = child;
                break;
            }
        }
        View finalTarget = target;
        finalTarget.post(finalTarget::requestFocus);
    }

    private void rebuildDrawerContent(DrawerType type) {
        drawerItemsRow.removeAllViews();
        if (type == DrawerType.LINES) {
            drawerTitleView.setText("切换播放线路（共 " + candidates.size() + " 条 · 保留当前播放进度）");
            for (int i = 0; i < candidates.size(); i++) {
                Catalog.Candidate cand = candidates.get(i);
                boolean selected = i == activeCandidatePos;
                final int idx = i;
                addDrawerPill((selected ? "✓  " : "") + cand.line(), selected, () -> {
                    if (idx == activeCandidatePos) {
                        closeDrawer(true);
                        return;
                    }
                    switchToCandidateIndex(idx);
                });
            }
        } else if (type == DrawerType.SHIELD) {
            drawerTitleView.setText("去广告与顶部跑马灯遮罩");
            boolean skipAds = prefs.isSkipHLSAds();
            addDrawerPill("跳过插播广告：" + (skipAds ? "开" : "关"), skipAds, () -> {
                toggleSkipHLSAdsLive();
                if (activeDrawer == DrawerType.SHIELD) rebuildDrawerContent(DrawerType.SHIELD);
            });
            MarqueeShield.Mode curMode = prefs.getMarqueeMode();
            for (MarqueeShield.Mode m : MarqueeShield.Mode.values()) {
                boolean selected = m == curMode;
                addDrawerPill((selected ? "✓  " : "") + "跑马灯：" + m.shortLabel, selected, () -> {
                    prefs.setMarqueeMode(m);
                    applyMarqueePreferenceImmediate();
                    if (m == MarqueeShield.Mode.AUTO && playbackStarted) {
                        lastDetection = null;
                        scheduleMarqueeSampling(true, sessionGen);
                    }
                    showNotice("顶部跑马灯遮罩：" + m.shortLabel);
                    rebuildDrawerContent(DrawerType.SHIELD);
                    resetAutoHideIfPlaying();
                });
            }
        } else if (type == DrawerType.TRACKS) {
            drawerTitleView.setText("画质、音轨与字幕");
            populateTrackDrawerPills();
        }
    }

    private void populateTrackDrawerPills() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        int added = 0;

        // 1) 视频画质选项（多清晰度时展示）
        List<TrackChoice> videoChoices = collectTrackChoices(tracks, C.TRACK_TYPE_VIDEO);
        if (videoChoices.size() > 1) {
            addDrawerPill("画质：自动", false, () -> {
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build());
                showNotice("画质：自动");
                rebuildDrawerContent(DrawerType.TRACKS);
            });
            for (TrackChoice tc : videoChoices) {
                addDrawerPill((tc.selected ? "✓  " : "") + "画质 · " + tc.label, tc.selected, () -> {
                    applyTrackChoice(C.TRACK_TYPE_VIDEO, tc);
                    rebuildDrawerContent(DrawerType.TRACKS);
                });
            }
            added += videoChoices.size();
        }

        // 2) 音轨选项
        List<TrackChoice> audioChoices = collectTrackChoices(tracks, C.TRACK_TYPE_AUDIO);
        if (audioChoices.size() > 1) {
            for (TrackChoice tc : audioChoices) {
                addDrawerPill((tc.selected ? "✓  " : "") + "音轨 · " + tc.label, tc.selected, () -> {
                    applyTrackChoice(C.TRACK_TYPE_AUDIO, tc);
                    rebuildDrawerContent(DrawerType.TRACKS);
                });
            }
            added += audioChoices.size();
        }

        // 3) 字幕选项
        List<TrackChoice> textChoices = collectTrackChoices(tracks, C.TRACK_TYPE_TEXT);
        boolean subDisabled = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        if (!textChoices.isEmpty()) {
            addDrawerPill((subDisabled ? "✓  " : "") + "关闭字幕", subDisabled, () -> {
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                showNotice("已关闭字幕");
                rebuildDrawerContent(DrawerType.TRACKS);
            });
            for (TrackChoice tc : textChoices) {
                boolean sel = !subDisabled && tc.selected;
                addDrawerPill((sel ? "✓  " : "") + "字幕 · " + tc.label, sel, () -> {
                    applyTrackChoice(C.TRACK_TYPE_TEXT, tc);
                    rebuildDrawerContent(DrawerType.TRACKS);
                });
            }
            added += textChoices.size();
        }

        if (added == 0) {
            TextView empty = ui.text("当前线路为单一高清流，无额外可切换音轨或外挂字幕", 12f, TvUi.MUTED, false);
            empty.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
            drawerItemsRow.addView(empty);
        }
    }

    private record TrackChoice(TrackGroup group, int trackIndex, String label, boolean selected) {}

    private List<TrackChoice> collectTrackChoices(Tracks tracks, int trackType) {
        List<TrackChoice> out = new ArrayList<>();
        int idx = 1;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != trackType) continue;
            TrackGroup mediaGroup = group.getMediaTrackGroup();
            for (int t = 0; t < group.length; t++) {
                if (!group.isTrackSupported(t)) continue;
                androidx.media3.common.Format fmt = group.getTrackFormat(t);
                String label;
                if (trackType == C.TRACK_TYPE_VIDEO) {
                    label = fmt.height > 0 ? fmt.height + "p" : "清晰度 " + idx;
                } else {
                    String lang = fmt.language != null ? fmt.language : "";
                    String name = fmt.label != null ? fmt.label : "";
                    label = !name.isEmpty() ? name : (!lang.isEmpty() ? lang : "轨道 " + idx);
                }
                out.add(new TrackChoice(mediaGroup, t, label, group.isTrackSelected(t)));
                idx++;
            }
        }
        return out;
    }

    private void applyTrackChoice(int trackType, TrackChoice tc) {
        if (player == null) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(trackType, false)
                .setOverrideForType(new TrackSelectionOverride(tc.group, tc.trackIndex))
                .build());
        showNotice("已切换：" + tc.label);
        resetAutoHideIfPlaying();
    }

    private void addDrawerPill(String label, boolean selected, Runnable action) {
        Button b = ui.panelButton(label, action);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        ui.sp(b, 12.5f);
        b.setMinHeight(ui.dp(34));
        b.setMinimumHeight(ui.dp(34));
        b.setPadding(ui.dp(14), ui.dp(5), ui.dp(14), ui.dp(5));
        b.setSelected(selected);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, ui.dp(34));
        if (drawerItemsRow.getChildCount() > 0) lp.leftMargin = ui.dp(8);
        drawerItemsRow.addView(b, lp);
    }

    private Button makeHudPill(String label, boolean primary, Runnable action) {
        Button b = ui.button(label, action);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        ui.sp(b, 12.5f);
        b.setMinHeight(ui.dp(36));
        b.setMinimumHeight(ui.dp(36));
        b.setPadding(ui.dp(14), ui.dp(5), ui.dp(14), ui.dp(5));
        if (primary) {
            android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
            bg.addState(new int[]{android.R.attr.state_focused}, ui.primaryFocusBackground(TvUi.RADIUS_BUTTON));
            bg.addState(new int[]{}, ui.primaryRestBackground(TvUi.RADIUS_BUTTON));
            b.setBackground(bg);
            b.setTextColor(new android.content.res.ColorStateList(new int[][]{
                    {android.R.attr.state_focused}, {}
            }, new int[]{TvUi.FOCUS_INK, TvUi.INK}));
        }
        View.OnFocusChangeListener prev = b.getOnFocusChangeListener();
        b.setOnFocusChangeListener((v, hasFocus) -> {
            if (prev != null) prev.onFocusChange(v, hasFocus);
            if (hasFocus) {
                refreshTopKeyHint();
                resetAutoHideIfPlaying();
            }
        });
        return b;
    }

    private void addActionPill(Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, ui.dp(36));
        lp.leftMargin = ui.dp(9);
        actionRow.addView(b, lp);
    }

    private TextView makeInfoBadge(String text, int bgColor, int textColor) {
        TextView tv = ui.text(text, 11f, textColor, true);
        tv.setSingleLine(true);
        tv.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        tv.setBackground(ui.squircle(bgColor, TvUi.RADIUS_BADGE));
        return tv;
    }

    private void refreshActionButtonStates() {
        boolean paused = isPlayerPaused();
        playPauseBtn.setText(paused ? "▶  继续播放" : "❚❚  暂停");

        String lineShort = activeLineName != null && !activeLineName.isEmpty() ? activeLineName : "自动";
        if (lineShort.length() > 8) lineShort = lineShort.substring(0, 8) + "…";
        lineBtn.setText(candidates.size() > 1 ? "◈  " + lineShort + " (" + candidates.size() + ")" : "◈  " + lineShort);
        lineBtn.setSelected(activeDrawer == DrawerType.LINES);

        boolean skipAds = prefs.isSkipHLSAds();
        MarqueeShield.Mode mm = prefs.getMarqueeMode();
        shieldBtn.setText("◎  去广告 · " + (skipAds || mm != MarqueeShield.Mode.OFF ? "开" : "关"));
        shieldBtn.setSelected(activeDrawer == DrawerType.SHIELD);

        tracksBtn.setSelected(activeDrawer == DrawerType.TRACKS);

        boolean autoNext = prefs.isAutoPlayNext();
        autoNextBtn.setText(autoNext ? "⟳  连播 · 开" : "⟳  连播 · 关");
        autoNextBtn.setSelected(autoNext);
    }

    private void refreshHudPlaybackMetrics() {
        if (player == null) return;
        long durMs = Math.max(0L, player.getDuration());
        if (durMs == C.TIME_UNSET) durMs = 0L;
        long posMs = scrubPreviewMs != null ? scrubPreviewMs : Math.max(0L, player.getCurrentPosition());
        long bufMs = Math.max(0L, player.getBufferedPosition());

        float progressRatio = durMs > 0 ? Math.min(1f, Math.max(0f, (float) posMs / durMs)) : 0f;
        float bufferedRatio = durMs > 0 ? Math.min(1f, Math.max(0f, (float) bufMs / durMs)) : 0f;

        String bubbleClock = formatPlaybackClock(posMs);
        if (scrubPreviewMs != null && scrubDeltaPreviewMs != 0L) {
            long sec = scrubDeltaPreviewMs / 1000L;
            bubbleClock = bubbleClock + "  " + (sec > 0 ? "+" + sec + "s" : sec + "s");
        }
        scrubberView.updateState(progressRatio, bufferedRatio, bubbleClock, scrubPreviewMs != null);
        scrubberView.setContentDescription("播放进度，当前 " + formatPlaybackClock(posMs)
                + (durMs > 0 ? "，总时长 " + formatPlaybackClock(durMs) : ""));

        currentTimeView.setText(formatPlaybackClock(posMs));
        currentTimeView.setTextColor((scrubberView.hasFocus() || scrubPreviewMs != null) ? TvUi.GOLD : TvUi.INK);

        long remMs = Math.max(0L, durMs - posMs);
        remainingTimeView.setText("-" + formatPlaybackClock(remMs));
        totalTimeView.setText(durMs > 0 ? "/ " + formatPlaybackClock(durMs) : "");
    }

    private void refreshScrubHintText() {
        if (scrubPreviewMs != null) {
            scrubHintView.setText("← → 调整后按确认立即跳转");
            scrubHintView.setTextColor(TvUi.GOLD);
        } else if (scrubberView.hasFocus()) {
            scrubHintView.setText("按 ← → 连续快退 / 快进");
            scrubHintView.setTextColor(0xC8F6F7F9);
        } else {
            scrubHintView.setText("");
        }
    }

    private void refreshTopKeyHint() {
        if (activeDrawer != DrawerType.NONE) {
            headerHintPill.setText("← → 切换选项 · 确认应用 · 返回收起");
        } else if (scrubberView.hasFocus()) {
            headerHintPill.setText("← → 调节进度 · ↓ 功能栏 · 返回隐藏");
        } else {
            headerHintPill.setText("↑ 返回进度条 · 返回隐藏");
        }
    }

    private boolean isPlayerPaused() {
        return player != null && !player.getPlayWhenReady();
    }

    private static boolean isDescendantOf(View view, ViewGroup ancestor) {
        if (view == null || ancestor == null) return false;
        android.view.ViewParent p = view.getParent();
        while (p != null) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    private static void moveHorizontalFocus(ViewGroup row, View current, boolean right) {
        List<View> visible = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE && c.isFocusable()) visible.add(c);
        }
        int idx = visible.indexOf(current);
        if (idx < 0) return;
        int next = right ? idx + 1 : idx - 1;
        if (next >= 0 && next < visible.size()) {
            visible.get(next).requestFocus();
        }
    }

    // ==================== 播放器内核、选线与去广告 ====================

    void close() {
        if (closed) return;
        closed = true;
        sessionGen++;
        cancelAutoNext();
        cancelMarqueeSampling();
        cancelPendingHudHide();
        if (pendingSeekCommit != null) main.removeCallbacks(pendingSeekCommit);
        main.removeCallbacks(hudTick);
        main.removeCallbacks(progressTicker);
        if (pendingNoticeHide != null) main.removeCallbacks(pendingNoticeHide);

        if (player != null) {
            long pos = Math.max(0L, player.getCurrentPosition());
            long dur = Math.max(0L, player.getDuration());
            if (dur > 10_000L && pos > 1000L && progressSink != null) {
                progressSink.onProgress(pos, dur);
            }
            player.release();
            player = null;
        }
        visionPool.shutdownNow();
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (onClose != null) onClose.run();
    }

    private void initPlayer() {
        player = new ExoPlayer.Builder(ui.context()).build();
        player.setVideoTextureView(textureView);
        player.addListener(new Player.Listener() {
            @Override
            public void onVideoSizeChanged(VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    float ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height;
                    aspectFrame.setAspectRatio(ratio);
                    updateMarqueeMaskLayout();
                    String resLabel = formatResolutionBadge(videoSize.width, videoSize.height);
                    if (!resLabel.isEmpty()) {
                        headerResBadge.setText(resLabel);
                        headerResBadge.setVisibility(View.VISIBLE);
                    }
                }
            }

            @Override
            public void onCues(androidx.media3.common.text.CueGroup cueGroup) {
                subtitleView.setCues(cueGroup.cues);
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (closed) return;
                refreshActionButtonStates();
                if (!isPlaying && playbackStarted && !fatalErrorVisible && !autoNextActive && isPlayerPaused()) {
                    revealHud(playPauseBtn, false);
                } else if (isPlaying && hudVisible && pendingHudHide == null) {
                    resetAutoHideIfPlaying(HUD_QUICK_HIDE_MS);
                }
            }

            @Override
            public void onRenderedFirstFrame() {
                if (closed) return;
                playbackStarted = true;
                loadingPill.setVisibility(View.GONE);
                hideHud();
                main.removeCallbacks(progressTicker);
                main.postDelayed(progressTicker, 3000L);
                if (prefs.getMarqueeMode() == MarqueeShield.Mode.AUTO) {
                    scheduleMarqueeSampling(true, sessionGen);
                }
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (closed) return;
                if (playbackState == Player.STATE_BUFFERING) {
                    if (!fatalErrorVisible) {
                        if (playbackStarted) loadingText.setText("正在缓冲…");
                        loadingPill.setVisibility(View.VISIBLE);
                    }
                } else if (playbackState == Player.STATE_READY) {
                    loadingPill.setVisibility(View.GONE);
                    if (hudVisible) refreshHudPlaybackMetrics();
                } else if (playbackState == Player.STATE_ENDED) {
                    loadingPill.setVisibility(View.GONE);
                    handleEpisodeEnded();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                if (closed) return;
                long cur = player != null ? Math.max(0L, player.getCurrentPosition()) : lastObservedPosMs;
                long dur = player != null ? Math.max(0L, player.getDuration()) : lastObservedDurMs;
                if (playbackStarted && isNearEnd(cur, lastObservedPosMs, dur)) {
                    handleEpisodeEnded();
                    return;
                }
                if (activeUsingCleanProxy && activeStream != null) {
                    activeUsingCleanProxy = false;
                    long seekTo = Math.max(0L, cur > 3000L ? cur : lastObservedPosMs);
                    showNotice("去广告播放异常，正在回退原流继续播放…");
                    startStream(new HLSAdFilter.PreparedStream(activeStream.uri(), activeStream.uri(), null, false), seekTo);
                    return;
                }
                if (automatic && candidateIndex < candidates.size()) {
                    showNotice("线路「" + activeLineName + "」异常，正在切换下一条线路…");
                    tryNextCandidate();
                } else {
                    showFatalError("当前线路无法播放，可重试或切换其它线路。");
                }
            }
        });
    }

    private void switchToCandidateIndex(int idx) {
        if (idx < 0 || idx >= candidates.size()) return;
        long savedPos = player != null ? Math.max(0L, player.getCurrentPosition()) : lastObservedPosMs;
        if (savedPos > 1000L) lastObservedPosMs = savedPos;
        candidateIndex = idx;
        closeDrawer(false);
        hideHud();
        tryNextCandidate();
    }

    private void tryNextCandidate() {
        if (closed) return;
        if (candidateIndex >= candidates.size()) {
            showFatalError(automatic ? "没有可继续播放的线路，可返回选集尝试其它线路。" : "当前线路无法播放，可返回使用自动选线。");
            return;
        }
        activeCandidatePos = candidateIndex;
        Catalog.Candidate cand = candidates.get(candidateIndex++);
        activeLineName = cand.line();
        activeAdSummary = "";
        int gen = ++sessionGen;
        playbackStarted = false;
        fatalErrorVisible = false;
        lastDetection = null;
        marqueeSeekRechecks = 0;
        cancelMarqueeSampling();
        applyMarqueePreferenceImmediate();

        hideHud();
        errorPanel.setVisibility(View.GONE);
        loadingPill.setVisibility(View.VISIBLE);
        loadingText.setText("正在连接「" + cand.line() + "」并分析去广告…");
        headerLineBadge.setText(cand.line());
        headerLineBadge.setVisibility(View.VISIBLE);
        headerAdBadge.setVisibility(View.GONE);
        refreshActionButtonStates();

        boolean wantSkipAds = prefs.isSkipHLSAds();
        network.execute(() -> {
            try {
                Catalog.Stream stream;
                if (EnglishSources.isDirectMediaEpisode(cand.episode())) {
                    URI u = cand.episode().address();
                    boolean isHls = u.getPath() != null && u.getPath().toLowerCase(Locale.ROOT).contains(".m3u8");
                    stream = new Catalog.Stream(cand.line(), u, isHls);
                } else {
                    stream = catalog.probe(cand);
                }
                HLSAdFilter.PreparedStream prepared = (wantSkipAds && stream.hls())
                        ? HLSAdFilter.prepareCleanStream(stream.uri(), true)
                        : new HLSAdFilter.PreparedStream(stream.uri(), stream.uri(), null, false);

                main.post(() -> {
                    if (closed || gen != sessionGen) return;
                    activeStream = stream;
                    long seekTo = lastObservedPosMs > 3000L ? lastObservedPosMs : initialResumeMs;
                    startStream(prepared, seekTo);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (closed || gen != sessionGen) return;
                    if (automatic && candidateIndex < candidates.size()) {
                        tryNextCandidate();
                    } else {
                        String reason = Catalog.friendlyErrorMessage(e);
                        showFatalError("线路「" + cand.line() + "」不可用：" + reason);
                    }
                });
            }
        });
    }

    private void startStream(HLSAdFilter.PreparedStream prepared, long seekMs) {
        if (closed || player == null) return;
        String playUrl = prepared.playURL().toString();
        activeUsingCleanProxy = playUrl.startsWith("http://127.0.0.1");
        boolean isHls = (activeStream != null && activeStream.hls())
                || playUrl.toLowerCase(Locale.ROOT).contains(".m3u8");

        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent(Catalog.USER_AGENT)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(10_000);
        // 即使清单来自本地 127.0.0.1 代理，ExoPlayer 仍复用此工厂请求远端 CDN 分片，必须保留 Referer。
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", Catalog.BASE.toString());
        httpFactory.setDefaultRequestProperties(headers);

        MediaItem mediaItem = MediaItem.fromUri(Uri.parse(playUrl));
        MediaSource source = isHls
                ? new HlsMediaSource.Factory(httpFactory).setAllowChunklessPreparation(true).createMediaSource(mediaItem)
                : new DefaultMediaSourceFactory(httpFactory).createMediaSource(mediaItem);

        player.setMediaSource(source);
        if (seekMs >= 3000L) {
            player.seekTo(seekMs);
        }
        loadingText.setText("正在缓冲影片…");
        player.prepare();
        player.setPlayWhenReady(true);

        headerLineBadge.setText(activeLineName);
        headerLineBadge.setVisibility(View.VISIBLE);
        if (prepared.adResult() != null && prepared.adResult().removedBlocks() > 0) {
            String summary = prepared.adResult().summaryText();
            if (summary != null && !summary.isEmpty()) {
                activeAdSummary = summary;
                showNotice(summary);
                headerAdBadge.setText(summary);
                headerAdBadge.setVisibility(View.VISIBLE);
            }
        } else {
            activeAdSummary = "";
            headerAdBadge.setVisibility(View.GONE);
        }
    }

    // ==================== 真实画面采样自动防跑马灯 ====================

    private void applyMarqueePreferenceImmediate() {
        MarqueeShield.Mode mode = prefs.getMarqueeMode();
        if (mode == MarqueeShield.Mode.OFF) {
            activeMarqueeTopPct = 0.0;
        } else if (mode.fixedTopPercent > 0.0) {
            activeMarqueeTopPct = mode.fixedTopPercent;
        } else {
            activeMarqueeTopPct = (lastDetection != null && lastDetection.detected())
                    ? lastDetection.topPct() : 0.0;
        }
        updateMarqueeMaskLayout();
    }

    private void updateMarqueeMaskLayout() {
        int h = aspectFrame.getHeight();
        if (activeMarqueeTopPct <= 0.005 || h <= 0) {
            marqueeMask.setVisibility(View.GONE);
            return;
        }
        int maskH = Math.max(ui.dp(12), (int) Math.round(h * activeMarqueeTopPct));
        ViewGroup.LayoutParams lp = marqueeMask.getLayoutParams();
        if (lp.height != maskH) {
            lp.height = maskH;
            marqueeMask.setLayoutParams(lp);
        }
        marqueeMask.setVisibility(View.VISIBLE);
    }

    private void cancelMarqueeSampling() {
        if (pendingMarqueeTask != null) {
            main.removeCallbacks(pendingMarqueeTask);
            pendingMarqueeTask = null;
        }
    }

    private void scheduleMarqueeSampling(boolean reset, int gen) {
        cancelMarqueeSampling();
        if (closed || gen != sessionGen || prefs.getMarqueeMode() != MarqueeShield.Mode.AUTO) return;
        if (reset) marqueeSampleStep = 0;
        if (marqueeSampleStep >= MARQUEE_SAMPLE_DELAYS_MS.length) return;
        long delay = MARQUEE_SAMPLE_DELAYS_MS[marqueeSampleStep];
        pendingMarqueeTask = () -> sampleFrameForMarquee(gen);
        main.postDelayed(pendingMarqueeTask, delay);
    }

    private void sampleFrameForMarquee(int gen) {
        if (closed || gen != sessionGen || prefs.getMarqueeMode() != MarqueeShield.Mode.AUTO) return;
        if (player == null || !textureView.isAvailable()) {
            marqueeSampleStep++;
            scheduleMarqueeSampling(false, gen);
            return;
        }
        Bitmap frame = textureView.getBitmap(320, 180);
        if (frame == null) {
            marqueeSampleStep++;
            scheduleMarqueeSampling(false, gen);
            return;
        }
        visionPool.execute(() -> {
            try {
                int w = frame.getWidth();
                int h = frame.getHeight();
                int[] pixels = new int[w * h];
                frame.getPixels(pixels, 0, w, 0, 0, w, h);
                frame.recycle();
                byte[] rgb = new byte[w * h * 3];
                for (int i = 0; i < pixels.length; i++) {
                    int px = pixels[i];
                    int off = i * 3;
                    rgb[off] = (byte) ((px >> 16) & 0xFF);
                    rgb[off + 1] = (byte) ((px >> 8) & 0xFF);
                    rgb[off + 2] = (byte) (px & 0xFF);
                }
                MarqueeShield.Detection det = MarqueeShield.detectTopMarqueeRGB(rgb, w, h);
                main.post(() -> {
                    if (closed || gen != sessionGen || prefs.getMarqueeMode() != MarqueeShield.Mode.AUTO) return;
                    if (det.detected()) {
                        MarqueeShield.Action act = MarqueeShield.computeAction(MarqueeShield.Mode.AUTO, det);
                        if (act.topPct() > 0.0) {
                            lastDetection = det;
                            activeMarqueeTopPct = act.topPct();
                            updateMarqueeMaskLayout();
                            showNotice("已自动遮盖顶部跑马灯（" + Math.round(act.topPct() * 100) + "%）");
                            return;
                        }
                    }
                    marqueeSampleStep++;
                    scheduleMarqueeSampling(false, gen);
                });
            } catch (Exception ignored) {
                try { frame.recycle(); } catch (Exception ignored2) {}
            }
        });
    }

    // ==================== 自动连播与实时去广告切换 ====================

    private void handleEpisodeEnded() {
        if (closed || autoNextActive) return;
        long dur = player != null ? Math.max(0L, player.getDuration()) : lastObservedDurMs;
        if (dur > 10_000L && progressSink != null) {
            progressSink.onProgress(dur, dur);
        }
        if (upcomingEpisode != null && onNextEpisode != null && prefs.isAutoPlayNext()) {
            startAutoNextCountdown();
        } else {
            revealHud(playPauseBtn, false);
        }
    }

    private void startAutoNextCountdown() {
        autoNextActive = true;
        autoNextRemainingSec = 3;
        hideHud();
        autoNextHeaderText.setText("即将播放下一集 · " + autoNextRemainingSec + " 秒");
        autoNextEpText.setText(upcomingEpisode.name());
        autoNextCard.setVisibility(View.VISIBLE);
        autoNextPlayNowBtn.post(autoNextPlayNowBtn::requestFocus);

        pendingCountdownTick = new Runnable() {
            @Override
            public void run() {
                if (closed || !autoNextActive) return;
                autoNextRemainingSec--;
                if (autoNextRemainingSec <= 0) {
                    cancelAutoNext();
                    if (onNextEpisode != null) onNextEpisode.run();
                } else {
                    autoNextHeaderText.setText("即将播放下一集 · " + autoNextRemainingSec + " 秒");
                    main.postDelayed(this, 1000L);
                }
            }
        };
        main.postDelayed(pendingCountdownTick, 1000L);
    }

    private void cancelAutoNext() {
        autoNextActive = false;
        if (pendingCountdownTick != null) {
            main.removeCallbacks(pendingCountdownTick);
            pendingCountdownTick = null;
        }
        autoNextCard.setVisibility(View.GONE);
    }

    private void toggleSkipHLSAdsLive() {
        boolean next = !prefs.isSkipHLSAds();
        prefs.setSkipHLSAds(next);
        refreshActionButtonStates();
        if (activeStream == null || !activeStream.hls()) {
            showNotice(next ? "已开启跳过插播广告" : "已关闭跳过插播广告");
            return;
        }
        long savedPos = player != null ? Math.max(0L, player.getCurrentPosition()) : lastObservedPosMs;
        int gen = ++sessionGen;
        showNotice(next ? "正在开启去广告并恢复播放…" : "正在切换回原始播放地址…");
        Catalog.Stream stream = activeStream;
        network.execute(() -> {
            HLSAdFilter.PreparedStream prepared = next
                    ? HLSAdFilter.prepareCleanStream(stream.uri(), true)
                    : new HLSAdFilter.PreparedStream(stream.uri(), stream.uri(), null, false);
            main.post(() -> {
                if (closed || gen != sessionGen) return;
                startStream(prepared, savedPos);
            });
        });
    }

    private void syncNoticeToastOffset() {
        ViewGroup.LayoutParams raw = noticeToast.getLayoutParams();
        if (raw instanceof FrameLayout.LayoutParams lp) {
            int wantTop = ui.dp(hudVisible ? 68 : 28);
            if (lp.topMargin != wantTop) {
                lp.topMargin = wantTop;
                noticeToast.setLayoutParams(lp);
            }
        }
    }

    private void showNotice(String message) {
        if (closed || message == null || message.isEmpty()) return;
        syncNoticeToastOffset();
        noticeToast.setText("✓  " + message);
        noticeToast.setVisibility(View.VISIBLE);
        noticeToast.setAlpha(0f);
        noticeToast.animate().cancel();
        noticeToast.animate().alpha(1f).setDuration(180).start();
        if (pendingNoticeHide != null) main.removeCallbacks(pendingNoticeHide);
        pendingNoticeHide = () -> noticeToast.animate().alpha(0f).setDuration(260)
                .withEndAction(() -> noticeToast.setVisibility(View.GONE)).start();
        main.postDelayed(pendingNoticeHide, 3400L);
    }

    private void showFatalError(String msg) {
        fatalErrorVisible = true;
        hideHud();
        loadingPill.setVisibility(View.GONE);
        String text = (msg == null || msg.trim().isEmpty())
                ? "当前视频暂时无法播放，请重试或返回选集切换线路。"
                : msg;
        errorMessageView.setText(text);
        errorPanel.setVisibility(View.VISIBLE);
        errorRetryBtn.post(errorRetryBtn::requestFocus);
    }

    // ==================== 纯逻辑工具方法（可单测） ====================

    static boolean isNearEnd(long currentMs, long lastObservedMs, long durationMs) {
        if (durationMs <= 15_000L) return false;
        long best = Math.max(currentMs, lastObservedMs);
        return best >= durationMs - 12_000L || ((double) best / durationMs) >= 0.97;
    }

    /** 连续快退/快进分级提速（对齐 Apple TV LocalPlaybackScreen: 1~3 次 ±15s，4~7 次 ±30s，8 次及以上 ±60s）。 */
    static long computeScrubDeltaMs(int consecutiveCount, boolean forward) {
        int mult = consecutiveCount >= 8 ? 4 : (consecutiveCount >= 4 ? 2 : 1);
        long base = 15_000L * mult;
        return forward ? base : -base;
    }

    static long clampSeekTargetMs(long targetMs, long durationMs) {
        long clamped = Math.max(0L, targetMs);
        if (durationMs > 1500L) {
            return Math.min(durationMs - 1000L, clamped);
        }
        return clamped;
    }

    static String formatPlaybackClock(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    static String formatHeadline(String showTitle, String epName) {
        return formatHeadline(showTitle, "", epName);
    }

    /** 播放器顶部标题：当片名未含季号（如《汪汪队之小砾与工程家族》《模范出租车》）且识别出多季季号时自动补显示「第 X 季」。 */
    static String formatHeadline(String showTitle, String seasonLabel, String epName) {
        String cleanTitle = showTitle != null ? showTitle.trim() : "";
        String cleanSeason = seasonLabel != null ? seasonLabel.trim() : "";
        String cleanEp = epName != null ? epName.trim() : "";
        String displayTitle = cleanTitle;
        if (!cleanSeason.isEmpty() && !cleanTitle.isEmpty()
                && OnlineMetadataEnricher.parseSeasonNumber(cleanTitle) == 0
                && !cleanTitle.contains(cleanSeason)) {
            displayTitle = cleanTitle + " · " + cleanSeason;
        }
        if (cleanEp.isEmpty() || "正片".equals(cleanEp) || cleanEp.equals(cleanTitle)) return displayTitle;
        if (cleanTitle.isEmpty() || cleanEp.startsWith(cleanTitle)) return cleanEp;
        return displayTitle + " · " + cleanEp;
    }

    static String formatResolutionBadge(int width, int height) {
        int maxDim = Math.max(width, height);
        int minDim = Math.min(width, height);
        if (maxDim >= 3800 || minDim >= 2100) return "4K";
        if (minDim >= 1000 || maxDim >= 1900) return "1080P";
        if (minDim >= 700 || maxDim >= 1200) return "720P";
        return "";
    }

    // ==================== Apple TV 风格自定义交互进度条（带悬浮时间气泡与纯正圆游标） ====================

    private final class TvScrubberView extends View {
        private final Paint trackBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bufferedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final RectF bufRect = new RectF();
        private final RectF progRect = new RectF();
        private final RectF bubbleRect = new RectF();

        private float progressRatio = 0f;
        private float bufferedRatio = 0f;
        private String bubbleText = "00:00";
        private boolean scrubbing = false;
        private boolean scrubberFocused = false;
        private int lastShaderW = -1;

        TvScrubberView(Context context) {
            super(context);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);

            trackBgPaint.setStyle(Paint.Style.FILL);

            bufferedPaint.setStyle(Paint.Style.FILL);
            bufferedPaint.setColor(0x46FFFFFF);

            progressPaint.setStyle(Paint.Style.FILL);

            thumbShadowPaint.setStyle(Paint.Style.FILL);
            thumbShadowPaint.setColor(0x66000000);
            thumbFillPaint.setStyle(Paint.Style.FILL);
            thumbFillPaint.setColor(Color.WHITE);

            bubbleShadowPaint.setStyle(Paint.Style.FILL);
            bubbleShadowPaint.setColor(0x55000000);
            bubbleFillPaint.setStyle(Paint.Style.FILL);
            bubbleFillPaint.setColor(Color.WHITE);
            bubbleTextPaint.setColor(0xFF0D0F14);
            bubbleTextPaint.setTextSize(ui.dpf(12.5f));
            bubbleTextPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            bubbleTextPaint.setFontFeatureSettings("tnum");
            bubbleTextPaint.setTextAlign(Paint.Align.CENTER);
        }

        void setScrubberFocused(boolean focused) {
            if (this.scrubberFocused != focused) {
                this.scrubberFocused = focused;
                invalidate();
            }
        }

        void updateState(float progress, float buffered, String bubbleLabel, boolean isScrubbing) {
            this.progressRatio = Math.min(1f, Math.max(0f, progress));
            this.bufferedRatio = Math.min(1f, Math.max(0f, buffered));
            this.bubbleText = bubbleLabel != null ? bubbleLabel : "00:00";
            this.scrubbing = isScrubbing;
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (player == null || player.getDuration() <= 0) return super.onTouchEvent(event);
            int action = event.getAction();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                float padX = ui.dpf(10f);
                float barW = Math.max(1f, getWidth() - padX * 2f);
                float ratio = Math.min(1f, Math.max(0f, (event.getX() - padX) / barW));
                long target = Math.round(player.getDuration() * ratio);
                if (action == MotionEvent.ACTION_UP) {
                    commitSeekNow(target);
                } else {
                    scrubPreviewMs = target;
                    scrubDeltaPreviewMs = 0L;
                    cancelPendingHudHide();
                    refreshHudPlaybackMetrics();
                }
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float padX = ui.dpf(10f);
            float barLeft = padX;
            float barRight = w - padX;
            float barW = Math.max(1f, barRight - barLeft);

            boolean active = scrubberFocused || scrubbing;
            float trackH = active ? ui.dpf(8.5f) : ui.dpf(5.5f);
            float trackCy = h - ui.dpf(13f);
            float trackTop = trackCy - trackH * 0.5f;
            float trackBottom = trackCy + trackH * 0.5f;
            float trackR = trackH * 0.5f;

            float thumbX = barLeft + barW * progressRatio;

            if (lastShaderW != w) {
                lastShaderW = w;
                progressPaint.setShader(new LinearGradient(
                        barLeft, trackCy, barRight, trackCy,
                        new int[]{TvUi.GOLD_BRIGHT, TvUi.GOLD_FILL},
                        null, Shader.TileMode.CLAMP));
            }

            // 1) 顶部悬浮时间胶囊气泡（聚焦或快进预览时实时跟随游标）
            if (active && bubbleText != null && !bubbleText.isEmpty()) {
                float textW = bubbleTextPaint.measureText(bubbleText);
                float bw = Math.max(ui.dpf(56f), textW + ui.dpf(20f));
                float bh = ui.dpf(22f);
                float bx = Math.min(Math.max(thumbX, barLeft + bw * 0.5f), barRight - bw * 0.5f);
                float bTop = Math.max(ui.dpf(1f), trackTop - bh - ui.dpf(8f));
                float br = bh * 0.5f;

                bubbleRect.set(bx - bw * 0.5f, bTop + ui.dpf(2f), bx + bw * 0.5f, bTop + bh + ui.dpf(2f));
                canvas.drawRoundRect(bubbleRect, br, br, bubbleShadowPaint);

                bubbleRect.set(bx - bw * 0.5f, bTop, bx + bw * 0.5f, bTop + bh);
                canvas.drawRoundRect(bubbleRect, br, br, bubbleFillPaint);

                Paint.FontMetrics fm = bubbleTextPaint.getFontMetrics();
                float textY = bubbleRect.centerY() - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(bubbleText, bx, textY, bubbleTextPaint);
            }

            // 2) 轨道底轨（胶囊纯圆弧，无多余描边）
            trackBgPaint.setColor(active ? 0x58FFFFFF : 0x3AFFFFFF);
            trackRect.set(barLeft, trackTop, barRight, trackBottom);
            canvas.drawRoundRect(trackRect, trackR, trackR, trackBgPaint);

            // 3) 缓冲轨道
            if (bufferedRatio > progressRatio + 0.005f) {
                float bufRight = Math.min(barRight, Math.max(barLeft + trackH, barLeft + barW * bufferedRatio));
                bufRect.set(barLeft, trackTop, bufRight, trackBottom);
                canvas.drawRoundRect(bufRect, trackR, trackR, bufferedPaint);
            }

            // 4) 极光冰蓝已播轨道
            if (progressRatio > 0.001f) {
                float progRight = Math.min(barRight, Math.max(barLeft + trackH, thumbX));
                progRect.set(barLeft, trackTop, progRight, trackBottom);
                canvas.drawRoundRect(progRect, trackR, trackR, progressPaint);
            }

            // 5) 纯正圆进度游标（无杂边、严禁压成方形超椭圆）
            float thumbR = active ? ui.dpf(9.5f) : ui.dpf(6f);
            float clampedThumbX = Math.min(Math.max(thumbX, barLeft + thumbR * 0.5f), barRight - thumbR * 0.5f);
            canvas.drawCircle(clampedThumbX, trackCy + ui.dpf(1.5f), thumbR + ui.dpf(1.5f), thumbShadowPaint);
            canvas.drawCircle(clampedThumbX, trackCy, thumbR, thumbFillPaint);
        }
    }
}

package app.atp.player.androidtv;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * 影院级影片详情页（像素级对齐 Apple TV DetailScreen.swift）：
 * - 全视口满幅 Fanart 固定背景 + 多段暗室渐变（彻底消除 410dp 截断断层）；
 * - 按钮内嵌暖金进度填充（ProgressPlayButton）+ 宽裕动作行零截断 + 原地更新绝不丢遥控器焦点；
 * - 16:9 剧照横栏（带右上角暖金未看折角 + 进度条 + 跨季集号对齐）与 6 列选集网格一键切换；
 * - 纯正圆演职员头像，点击可直接按该演员搜索作品。
 */
final class DetailPane {
    interface PlayRequest {
        void play(Catalog.Title title, Catalog.Detail detail, Catalog.Episode episode, int manualLineIndex);
    }

    private final TvUi ui;
    private final Catalog catalog;
    private final Images images;
    private final ExecutorService network;
    private final PlaybackHistory history;
    private final FavoritesStore favorites;
    private final OnlineMetadataEnricher enricher;
    private Catalog.Title title;
    private final boolean isShortDramaHint;
    private final String seriesKey;
    private final String seriesDisplayBaseName;
    private final List<Catalog.Title> knownSeasonTitles = new ArrayList<>();
    private List<ShortDramaSeriesGrouper.SeasonEntry> seasonEntries = new ArrayList<>();
    private boolean siblingDiscoveryStarted = false;
    private int detailLoadGeneration = 0;
    private final PlayRequest onPlay;
    private final Runnable onBack;
    private final Consumer<String> onSearchActor;
    private final Runnable onDataChanged;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final FrameLayout root;
    private final FrameLayout contentLayer;
    private final TvUi.SkeletonOverlay skeletonOverlay;
    private final LinearLayout skeletonContent;
    private final LinearLayout errorBox;
    private final TextView errorMessageView;
    private final Button errorRetryBtn;
    private final ImageView backdropView;
    private final ScrollView scrollView;
    private final LinearLayout content;

    // 顶部信息区（原地更新，绝不 removeAllViews 丢焦点）
    private final ImageView logoView;
    private final TextView seasonLogoBadge;
    private final LinearLayout titleLockup;
    private final TextView seasonTextBadge;
    private final TextView titleView;
    private final TextView ratingBadge;
    private final TextView metaLine;
    private final TextView episodeSubhead;
    private final TvUi.ProgressPlayButton primaryPlayBtn;
    private final TvUi.IconActionButton watchedBtn;
    private final TvUi.IconActionButton favBtn;
    private final TvUi.IconActionButton lineToggleBtn;
    private final TextView actionHintView;
    private final LinearLayout linePickerPanel;
    private final TextView statusBanner;
    private final TextView synopsisView;

    // 短剧多季切换栏
    private final LinearLayout seasonSection;
    private final TextView seasonSectionTitle;
    private final android.widget.HorizontalScrollView seasonScroll;
    private final LinearLayout seasonPillRow;
    private final java.util.Map<Long, Button> seasonButtons = new java.util.LinkedHashMap<>();

    // 选集区
    private static final int GRID_PAGE_SIZE = 30;
    private final LinearLayout episodeSection;
    private final TextView episodeHeaderTitle;
    private final Button stillsTabBtn;
    private final Button gridTabBtn;
    private final android.widget.HorizontalScrollView gridRangeScroll;
    private final LinearLayout gridRangeBar;
    private final FrameLayout episodeBodyHost;
    private final Squircle.EdgeFadeHost stillsRailHost;
    private final RecyclerView stillsRecycler;
    private final StillsAdapter stillsAdapter;
    private final RecyclerView gridRecycler;
    private final EpisodeGridAdapter gridAdapter;

    // 演职员区
    private final LinearLayout castSection;
    private final CastAdapter castAdapter;
    private final List<OnlineMetadataEnricher.CastMember> castItems = new ArrayList<>();

    private Catalog.Detail detail;
    private OnlineMetadataEnricher.Metadata metadata;
    private int selectedLineIndex = -1; // -1 表示自动选线
    private boolean linePickerOpen = false;
    private boolean stillsMode = true;
    private boolean userToggledMode = false;
    private int gridRangePage = 0;
    private List<Catalog.Episode> displayedEpisodes = new ArrayList<>();
    private int minEpNumInLine = 1;
    private boolean destroyed = false;

    DetailPane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
               PlaybackHistory history, FavoritesStore favorites,
               OnlineMetadataEnricher enricher, Catalog.Title title,
               PlayRequest onPlay, Runnable onBack,
               Consumer<String> onSearchActor, Runnable onDataChanged) {
        this(ui, catalog, images, network, history, favorites, enricher, title,
                java.util.Collections.emptyList(), false,
                onPlay, onBack, onSearchActor, onDataChanged);
    }

    DetailPane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
               PlaybackHistory history, FavoritesStore favorites,
               OnlineMetadataEnricher enricher, Catalog.Title title,
               List<Catalog.Title> initialSeasons, boolean isShortDramaHint,
               PlayRequest onPlay, Runnable onBack,
               Consumer<String> onSearchActor, Runnable onDataChanged) {
        this.ui = ui;
        this.catalog = catalog;
        this.images = images;
        this.network = network;
        this.history = history;
        this.favorites = favorites;
        this.enricher = enricher;
        this.title = title;
        this.isShortDramaHint = isShortDramaHint;
        ShortDramaSeriesGrouper.ParsedTitle parsedTitle = ShortDramaSeriesGrouper.parse(title.name());
        this.seriesKey = parsedTitle.seriesKey();
        this.seriesDisplayBaseName = parsedTitle.displayBaseName();
        if (initialSeasons != null && !initialSeasons.isEmpty()) {
            this.knownSeasonTitles.addAll(initialSeasons);
        }
        this.knownSeasonTitles.add(title);
        this.seasonEntries = ShortDramaSeriesGrouper.mergeAndSortSeasons(
                this.knownSeasonTitles, this.seriesKey, title.id());
        this.onPlay = onPlay;
        this.onBack = onBack;
        this.onSearchActor = onSearchActor;
        this.onDataChanged = onDataChanged;

        root = new FrameLayout(ui.context());
        root.setBackgroundColor(TvUi.BASE);

        // 内容整层在原子加载完成前隐藏，杜绝先露出半成品/旧背景/加载中文案再二次跳变
        contentLayer = new FrameLayout(ui.context());
        contentLayer.setVisibility(View.INVISIBLE);
        contentLayer.setAlpha(0f);

        // 1) 全视口固定 Fanart 背景 + 影院多段暗幕（无 410dp 截断断层）
        backdropView = new ImageView(ui.context());
        backdropView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        contentLayer.addView(backdropView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        View leftScrim = new View(ui.context());
        leftScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF408090A, 0xDF08090A, 0xA808090A, 0x4508090A, 0x1808090A}));
        contentLayer.addView(leftScrim, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        View bottomScrim = new View(ui.context());
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x4008090A, 0x7A08090A, 0xEA08090A, TvUi.BASE}));
        contentLayer.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 2) 可纵向滚动主体
        scrollView = new ScrollView(ui.context());
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scrollView.setClipChildren(false);
        scrollView.setClipToPadding(false);

        content = ui.column();
        content.setPadding(0, ui.dp(16), 0, ui.dp(32));

        // 顶行：返回按钮 + 英文标签
        LinearLayout topRow = ui.row();
        topRow.setPadding(ui.dp(40), 0, ui.dp(40), 0);
        Button backBtn = ui.button("返回", onBack);
        backBtn.setMinHeight(ui.dp(34));
        backBtn.setMinimumHeight(ui.dp(34));
        backBtn.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(4));
        topRow.addView(backBtn);

        if (title.isEnglish()) {
            ui.hgap(topRow, 10);
            TextView enTag = ui.text("英文原声", 11f, TvUi.INK, true);
            enTag.setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3));
            enTag.setBackground(ui.squircle(TvUi.BLUE_BADGE, TvUi.RADIUS_BADGE));
            topRow.addView(enTag);
        }
        content.addView(topRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(content, 12);

        // Hero 信息列（宽 540dp，充裕排布绝不截断）
        LinearLayout heroCol = ui.column();
        heroCol.setPadding(ui.dp(40), 0, ui.dp(40), 0);

        FrameLayout logoSlot = new FrameLayout(ui.context());
        LinearLayout logoLockup = ui.row();
        logoLockup.setGravity(Gravity.START | Gravity.BOTTOM);
        logoView = new ImageView(ui.context());
        logoView.setScaleType(ImageView.ScaleType.FIT_XY);
        logoView.setVisibility(View.GONE);
        logoLockup.addView(logoView, new LinearLayout.LayoutParams(ui.dp(420), ui.dp(90)));

        // TMDB ClearLogo 通常只有系列主名不含季号，替换文字标题后紧贴 Logo 补显示季标（如「第 10 季」）
        seasonLogoBadge = ui.seasonBadge("", 13.5f);
        LinearLayout.LayoutParams slbLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        slbLp.leftMargin = ui.dp(12);
        slbLp.bottomMargin = ui.dp(6);
        logoLockup.addView(seasonLogoBadge, slbLp);

        logoSlot.addView(logoLockup, new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.START | Gravity.BOTTOM));

        titleLockup = ui.row();
        titleLockup.setGravity(Gravity.START | Gravity.BOTTOM);
        titleView = ui.text(title.name(), 29f, TvUi.INK, true);
        titleView.setMaxLines(2);
        titleView.setMaxWidth(ui.dp(460));
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setShadowLayer(ui.dpf(8f), 0f, ui.dpf(2f), 0xBB000000);
        titleLockup.addView(titleView, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));

        // 无 ClearLogo 或 Logo 加载失败时，对未写明季号的多季剧同样紧贴文字标题补显示季标
        seasonTextBadge = ui.seasonBadge("", 12.5f);
        LinearLayout.LayoutParams stbLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        stbLp.leftMargin = ui.dp(10);
        stbLp.bottomMargin = ui.dp(5);
        titleLockup.addView(seasonTextBadge, stbLp);

        logoSlot.addView(titleLockup, new FrameLayout.LayoutParams(ui.dp(560), TvUi.WRAP, Gravity.START | Gravity.BOTTOM));
        heroCol.addView(logoSlot, new LinearLayout.LayoutParams(ui.dp(560), TvUi.WRAP));

        ui.gap(heroCol, 7);

        LinearLayout metaRow = ui.row();
        ratingBadge = ui.text("", 11.5f, TvUi.GOLD, true);
        ratingBadge.setPadding(ui.dp(8), ui.dp(2.5f), ui.dp(8), ui.dp(2.5f));
        ratingBadge.setBackground(ui.squircle(TvUi.BADGE_BG, TvUi.RADIUS_BADGE));
        ratingBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        rlp.rightMargin = ui.dp(10);
        metaRow.addView(ratingBadge, rlp);

        metaLine = ui.text(title.subtitle(), 12.5f, 0xD4F6F7F9, true);
        metaLine.setSingleLine(true);
        metaLine.setEllipsize(TextUtils.TruncateAt.END);
        metaRow.addView(metaLine, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        heroCol.addView(metaRow, new LinearLayout.LayoutParams(ui.dp(560), TvUi.WRAP));

        episodeSubhead = ui.text("", 12f, TvUi.GOLD, true);
        episodeSubhead.setPadding(0, ui.dp(4), 0, 0);
        episodeSubhead.setVisibility(View.GONE);
        heroCol.addView(episodeSubhead, new LinearLayout.LayoutParams(ui.dp(560), TvUi.WRAP));

        ui.gap(heroCol, 10);

        // 单排影院操作栏：主播放按钮 + 3 枚同高同曲率矢量小图标（已看 / 收藏 / 选线）+ 聚焦即时文案提示
        LinearLayout actionRow = ui.horizontalFocusRow();
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setClipChildren(false);
        actionRow.setClipToPadding(false);

        int btnH = ui.dp(44);
        primaryPlayBtn = ui.new ProgressPlayButton("▶  正在加载线路…", 0.0, this::triggerPrimaryPlay);
        actionRow.addView(primaryPlayBtn, new LinearLayout.LayoutParams(ui.dp(256), btnH));
        ui.hgap(actionRow, 12);

        watchedBtn = ui.new IconActionButton(TvUi.ActionGlyph.WATCHED, "标为已看",
                this::onTogglePrimaryWatched, this::onActionIconFocusChanged);
        actionRow.addView(watchedBtn, new LinearLayout.LayoutParams(btnH, btnH));
        ui.hgap(actionRow, 10);

        favBtn = ui.new IconActionButton(TvUi.ActionGlyph.FAVORITE, "收藏",
                this::onToggleFavorite, this::onActionIconFocusChanged);
        actionRow.addView(favBtn, new LinearLayout.LayoutParams(btnH, btnH));
        ui.hgap(actionRow, 10);

        lineToggleBtn = ui.new IconActionButton(TvUi.ActionGlyph.LINES, "自动选线",
                this::onToggleLinePicker, this::onActionIconFocusChanged);
        actionRow.addView(lineToggleBtn, new LinearLayout.LayoutParams(btnH, btnH));
        ui.hgap(actionRow, 12);

        actionHintView = ui.text("", 12f, 0xDCF6F7F9, true);
        actionHintView.setSingleLine(true);
        actionHintView.setEllipsize(TextUtils.TruncateAt.END);
        actionHintView.setShadowLayer(ui.dpf(6f), 0f, ui.dpf(1.5f), 0xBB000000);
        actionHintView.setAlpha(0f);
        actionRow.addView(actionHintView, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));

        heroCol.addView(actionRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 展开式 6 列选线面板（无边框深色浮层 + 阴影）
        linePickerPanel = ui.column();
        linePickerPanel.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        linePickerPanel.setBackground(ui.squircle(TvUi.DIALOG_BG, TvUi.RADIUS_PANEL));
        linePickerPanel.setElevation(ui.dpf(16f));
        linePickerPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpp = new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP);
        lpp.topMargin = ui.dp(12);
        heroCol.addView(linePickerPanel, lpp);

        ui.gap(heroCol, 8);

        statusBanner = ui.text("正在获取播放线路与选集…", 12.5f, TvUi.MUTED, false);
        heroCol.addView(statusBanner);

        // 简介（可点击弹出全文）
        synopsisView = ui.text("", 13f, TvUi.INK_SOFT, false);
        synopsisView.setMaxLines(3);
        synopsisView.setEllipsize(TextUtils.TruncateAt.END);
        synopsisView.setLineSpacing(ui.dp(3f), 1.12f);
        synopsisView.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        synopsisView.setFocusable(true);
        synopsisView.setClickable(true);
        synopsisView.setVisibility(View.GONE);
        ui.attachFocusScale(synopsisView, 1.01f, 4f, (v, hasFocus) ->
                v.setBackground(hasFocus ? ui.squircle(0x22FFFFFF, TvUi.RADIUS_BUTTON) : null));
        synopsisView.setOnClickListener(v -> {
            String full = resolveSynopsis();
            if (!full.isEmpty()) ui.textModal(title.name() + " · 简介", full);
        });
        LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(ui.dp(600), TvUi.WRAP);
        synLp.topMargin = ui.dp(4);
        heroCol.addView(synopsisView, synLp);

        content.addView(heroCol, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(content, 10);

        // 2.5) 短剧多季切换栏（独立于选集区，避免单集合集季隐藏选季入口；无边框连续曲率胶囊 + 横向锁边）
        seasonSection = ui.row();
        seasonSection.setGravity(Gravity.CENTER_VERTICAL);
        seasonSection.setPadding(ui.dp(40), 0, ui.dp(40), ui.dp(10));
        seasonSection.setVisibility(View.GONE);

        seasonSectionTitle = ui.text("选季", 14.5f, TvUi.INK, true);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        stLp.rightMargin = ui.dp(12);
        seasonSection.addView(seasonSectionTitle, stLp);

        seasonScroll = new android.widget.HorizontalScrollView(ui.context());
        seasonScroll.setHorizontalScrollBarEnabled(false);
        seasonScroll.setClipChildren(true);
        seasonScroll.setClipToPadding(true);
        seasonPillRow = ui.horizontalFocusRow();
        seasonPillRow.setPadding(ui.dp(2), ui.dp(4), ui.dp(24), ui.dp(4));
        seasonScroll.addView(seasonPillRow, new ViewGroup.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        seasonSection.addView(new Squircle.EdgeFadeHost(ui.context(), seasonScroll, ui.dp(24)),
                new LinearLayout.LayoutParams(0, TvUi.WRAP, 1f));
        content.addView(seasonSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 3) 选集区（剧照 / 网格 一键切换）
        episodeSection = ui.column();
        episodeSection.setVisibility(View.GONE);

        LinearLayout epHead = ui.horizontalFocusRow();
        epHead.setPadding(ui.dp(40), 0, ui.dp(40), 0);
        episodeHeaderTitle = ui.text("选集", 17f, TvUi.INK, true);
        epHead.addView(episodeHeaderTitle);
        ui.hgap(epHead, 14);

        stillsTabBtn = ui.button("剧照", () -> switchEpisodeMode(true));
        ui.sp(stillsTabBtn, 12f);
        stillsTabBtn.setMinHeight(ui.dp(30));
        stillsTabBtn.setMinimumHeight(ui.dp(30));
        stillsTabBtn.setPadding(ui.dp(12), ui.dp(3), ui.dp(12), ui.dp(3));
        epHead.addView(stillsTabBtn);
        ui.hgap(epHead, 6);

        gridTabBtn = ui.button("网格", () -> switchEpisodeMode(false));
        ui.sp(gridTabBtn, 12f);
        gridTabBtn.setMinHeight(ui.dp(30));
        gridTabBtn.setMinimumHeight(ui.dp(30));
        gridTabBtn.setPadding(ui.dp(12), ui.dp(3), ui.dp(12), ui.dp(3));
        epHead.addView(gridTabBtn);
        episodeSection.addView(epHead, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 长剧集（>30 集）网格分段栏，避免 ScrollView 内一次性挂载 200+ 网格卡片造成卡顿
        gridRangeScroll = new android.widget.HorizontalScrollView(ui.context());
        gridRangeScroll.setHorizontalScrollBarEnabled(false);
        gridRangeScroll.setClipChildren(true);
        gridRangeScroll.setClipToPadding(true);
        gridRangeScroll.setVisibility(View.GONE);
        gridRangeBar = ui.horizontalFocusRow();
        gridRangeBar.setPadding(ui.dp(40), ui.dp(6), ui.dp(40), ui.dp(4));
        gridRangeScroll.addView(gridRangeBar, new ViewGroup.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        episodeSection.addView(gridRangeScroll, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(episodeSection, 4);

        episodeBodyHost = new FrameLayout(ui.context());
        episodeBodyHost.setClipChildren(false);
        episodeBodyHost.setClipToPadding(false);

        // 剧照横向渐隐列表（全宽通栏 + 40dp 侧边安全区，横向锁边界）
        stillsRecycler = ui.horizontalRailRecyclerView();
        stillsRecycler.setClipChildren(false);
        stillsRecycler.setClipToPadding(false);
        stillsRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        stillsRecycler.setItemAnimator(null);
        stillsRecycler.setPadding(ui.dp(40), ui.dp(14), ui.dp(40), ui.dp(14));
        stillsRecycler.setLayoutManager(new LinearLayoutManager(ui.context(), LinearLayoutManager.HORIZONTAL, false));
        stillsRecycler.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view,
                                       RecyclerView parent, RecyclerView.State state) {
                if (parent.getChildAdapterPosition(view) > 0) outRect.left = ui.dp(14);
            }
        });
        stillsAdapter = new StillsAdapter();
        stillsRecycler.setAdapter(stillsAdapter);
        stillsRailHost = new Squircle.EdgeFadeHost(ui.context(), stillsRecycler, ui.dp(38), TvUi.BASE);
        episodeBodyHost.addView(stillsRailHost, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 6 列紧凑选集网格（左右边缘锁在选集网格内）
        gridRecycler = ui.horizontalRailRecyclerView();
        gridRecycler.setClipChildren(false);
        gridRecycler.setClipToPadding(false);
        gridRecycler.setNestedScrollingEnabled(false);
        gridRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        gridRecycler.setItemAnimator(null);
        gridRecycler.setPadding(ui.dp(40), ui.dp(6), ui.dp(40), ui.dp(8));
        gridRecycler.setLayoutManager(new GridLayoutManager(ui.context(), 6));
        gridRecycler.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view,
                                       RecyclerView parent, RecyclerView.State state) {
                int pos = parent.getChildAdapterPosition(view);
                if (pos < 0) return;
                if (pos % 6 > 0) outRect.left = ui.dp(10);
                outRect.bottom = ui.dp(10);
            }
        });
        gridAdapter = new EpisodeGridAdapter();
        gridRecycler.setAdapter(gridAdapter);
        gridRecycler.setVisibility(View.GONE);
        episodeBodyHost.addView(gridRecycler, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        episodeSection.addView(episodeBodyHost, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        content.addView(episodeSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(content, 24);

        // 4) 演职员横栏（纯正圆头像 + 点击可直达搜索，全宽通栏 + 真实透明渐隐）
        castSection = ui.column();
        castSection.setVisibility(View.GONE);
        LinearLayout castHead = ui.row();
        castHead.setPadding(ui.dp(40), 0, ui.dp(40), 0);
        ui.sectionHeading(castHead, "演职员", null);
        castSection.addView(castHead, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(castSection, 10);
        RecyclerView castRecycler = ui.horizontalRailRecyclerView();
        castRecycler.setClipChildren(false);
        castRecycler.setClipToPadding(false);
        castRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        castRecycler.setItemAnimator(null);
        castRecycler.setPadding(ui.dp(40), ui.dp(10), ui.dp(40), ui.dp(12));
        castRecycler.setLayoutManager(new LinearLayoutManager(ui.context(), LinearLayoutManager.HORIZONTAL, false));
        castRecycler.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view,
                                       RecyclerView parent, RecyclerView.State state) {
                if (parent.getChildAdapterPosition(view) > 0) outRect.left = ui.dp(16);
            }
        });
        castAdapter = new CastAdapter();
        castRecycler.setAdapter(castAdapter);
        castSection.addView(new Squircle.EdgeFadeHost(ui.context(), castRecycler, ui.dp(38), TvUi.BASE),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        content.addView(castSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        scrollView.addView(content, new ViewGroup.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        contentLayer.addView(scrollView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        root.addView(contentLayer, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 5) 全页详情骨架屏（线路、TMDB 分季元数据、Logo 与背景图齐备前覆盖整页，绝不出现局部补刷）
        skeletonOverlay = ui.new SkeletonOverlay();
        skeletonContent = buildDetailSkeleton();
        skeletonOverlay.addView(skeletonContent, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        skeletonOverlay.startShimmer(skeletonContent);
        root.addView(skeletonOverlay, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 6) 加载失败居中错误面板
        errorBox = ui.column();
        errorBox.setGravity(Gravity.CENTER);
        errorBox.setPadding(ui.dp(36), ui.dp(36), ui.dp(36), ui.dp(36));
        errorBox.setVisibility(View.GONE);
        errorMessageView = ui.text("", 15f, TvUi.MUTED, false);
        errorMessageView.setGravity(Gravity.CENTER);
        errorBox.addView(errorMessageView);
        ui.gap(errorBox, 16);
        LinearLayout errRow = ui.row();
        errorRetryBtn = ui.primaryPill("重新加载", () -> loadDetail(true));
        errRow.addView(errorRetryBtn);
        ui.hgap(errRow, 10);
        errRow.addView(ui.button("返回", onBack));
        errorBox.addView(errRow, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        root.addView(errorBox, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP, Gravity.CENTER));

        rebuildSeasonBar(false);
        loadDetail(true);
    }

    private LinearLayout buildDetailSkeleton() {
        LinearLayout col = ui.column();
        col.setPadding(ui.dp(40), ui.dp(16), ui.dp(40), ui.dp(24));

        col.addView(ui.skeletonBlock(TvUi.RADIUS_BUTTON), new LinearLayout.LayoutParams(ui.dp(74), ui.dp(34)));
        ui.gap(col, 16);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_CARD), new LinearLayout.LayoutParams(ui.dp(300), ui.dp(72)));
        ui.gap(col, 10);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(240), ui.dp(18)));
        ui.gap(col, 14);

        LinearLayout acts = ui.row();
        acts.addView(ui.skeletonBlock(TvUi.RADIUS_BUTTON), new LinearLayout.LayoutParams(ui.dp(256), ui.dp(44)));
        for (int i = 0; i < 3; i++) {
            ui.hgap(acts, 10);
            acts.addView(ui.skeletonBlock(TvUi.RADIUS_BUTTON), new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        }
        col.addView(acts, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        ui.gap(col, 14);

        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(540), ui.dp(14)));
        ui.gap(col, 8);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(480), ui.dp(14)));
        ui.gap(col, 8);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(340), ui.dp(14)));
        ui.gap(col, 24);

        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(148), ui.dp(22)));
        ui.gap(col, 14);

        LinearLayout stills = ui.row();
        for (int i = 0; i < 4; i++) {
            if (i > 0) ui.hgap(stills, 14);
            stills.addView(ui.skeletonBlock(TvUi.RADIUS_CARD), new LinearLayout.LayoutParams(ui.dp(202), ui.dp(114)));
        }
        col.addView(stills, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        return col;
    }

    View view() {
        return root;
    }

    Catalog.Title title() {
        return title;
    }

    Catalog.Detail detail() {
        return detail;
    }

    int selectedLineIndex() {
        return selectedLineIndex;
    }

    String resolvedSeasonLabel() {
        String badge = resolveSeasonBadgeText(title.name(), metadata);
        if (!badge.isEmpty()) return badge;
        if (seasonEntries.size() >= 2) {
            for (ShortDramaSeriesGrouper.SeasonEntry e : seasonEntries) {
                if (e.title().id() == title.id()) {
                    return e.badgeLabel();
                }
            }
        }
        return "";
    }

    void refreshPlaybackState() {
        syncActionStatesInPlace();
        stillsAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
    }

    void focusPrimary() {
        primaryPlayBtn.post(primaryPlayBtn::requestFocus);
    }

    /** 分层返回：若选线面板处于展开态，先收起选线面板并归还焦点，不直接退出详情页。 */
    boolean handleBack() {
        if (linePickerOpen) {
            linePickerOpen = false;
            linePickerPanel.setVisibility(View.GONE);
            syncActionStatesInPlace();
            lineToggleBtn.post(lineToggleBtn::requestFocus);
            return true;
        }
        return false;
    }

    void destroy() {
        destroyed = true;
        skeletonOverlay.stopShimmer();
    }

    private void rebuildSeasonBar(boolean scrollActiveIntoView) {
        long focusedId = -1L;
        if (seasonPillRow.hasFocus()) {
            View focused = seasonPillRow.findFocus();
            if (focused != null && focused.getTag() instanceof Long id) {
                focusedId = id;
            }
        }
        seasonPillRow.removeAllViews();
        seasonButtons.clear();
        if (seasonEntries.size() < 2) {
            seasonSection.setVisibility(View.GONE);
            return;
        }
        seasonSectionTitle.setText("选季");
        for (int i = 0; i < seasonEntries.size(); i++) {
            ShortDramaSeriesGrouper.SeasonEntry entry = seasonEntries.get(i);
            Button pill = ui.button(entry.pillLabel(), () -> switchSeason(entry));
            pill.setTag(entry.title().id());
            ui.sp(pill, 12.5f);
            pill.setMinHeight(ui.dp(32));
            pill.setMinimumHeight(ui.dp(32));
            pill.setPadding(ui.dp(13), ui.dp(4), ui.dp(13), ui.dp(4));
            pill.setSelected(entry.title().id() == title.id());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            if (i > 0) lp.leftMargin = ui.dp(8);
            seasonPillRow.addView(pill, lp);
            seasonButtons.put(entry.title().id(), pill);
        }
        seasonSection.setVisibility(View.VISIBLE);
        if (focusedId > 0) {
            Button restore = seasonButtons.get(focusedId);
            if (restore != null) restore.requestFocus();
        }
        if (scrollActiveIntoView) {
            scrollActiveSeasonIntoView();
        }
    }

    private void syncSeasonPillSelection() {
        for (java.util.Map.Entry<Long, Button> e : seasonButtons.entrySet()) {
            e.getValue().setSelected(e.getKey() == title.id());
        }
        scrollActiveSeasonIntoView();
    }

    private void scrollActiveSeasonIntoView() {
        Button active = seasonButtons.get(title.id());
        if (active == null) return;
        Runnable align = () -> {
            if (destroyed) return;
            int scrollW = seasonScroll.getWidth();
            int pillW = active.getWidth();
            if (scrollW <= 0 || pillW <= 0) return;
            int targetX = Math.max(0, active.getLeft() - Math.max(0, (scrollW - pillW) / 3));
            if (ui.reduceMotion()) {
                seasonScroll.scrollTo(targetX, 0);
            } else {
                seasonScroll.smoothScrollTo(targetX, 0);
            }
        };
        seasonScroll.post(align);
        seasonScroll.postDelayed(align, 80L);
    }

    /** 详情页内原地切季：保留选季栏与当前焦点，不闪烁全屏骨架，不退出详情页。 */
    private void switchSeason(ShortDramaSeriesGrouper.SeasonEntry nextSeason) {
        if (nextSeason == null || nextSeason.title() == null) return;
        if (nextSeason.title().id() == this.title.id() && this.detail != null) {
            return;
        }
        this.title = nextSeason.title();
        this.detail = null;
        this.metadata = null;
        this.selectedLineIndex = -1;
        this.gridRangePage = 0;
        if (linePickerOpen) {
            linePickerOpen = false;
            linePickerPanel.setVisibility(View.GONE);
        }
        syncSeasonPillSelection();
        titleView.setText(title.name());
        statusBanner.setText("正在切换至 " + nextSeason.pillLabel() + "…");
        statusBanner.setVisibility(View.VISIBLE);
        primaryPlayBtn.update("▶  正在加载线路…", 0.0);
        loadDetail(false);
    }

    /** 后台补全同系列短剧的其余季（从首页/收藏/历史/第1页进入时也能一次列出全部分季）。 */
    private void discoverShortDramaSeasonsIfNeeded() {
        if (siblingDiscoveryStarted || destroyed) return;
        if (title.sourceRef() != null && !title.sourceRef().isEmpty()) return;
        if (seriesKey.isEmpty() || seriesDisplayBaseName.length() < 2) return;
        siblingDiscoveryStarted = true;
        String baseQuery = seriesDisplayBaseName;
        String wantKey = seriesKey;

        network.execute(() -> {
            java.util.function.Consumer<List<Catalog.Title>> applyDiscovered = discovered -> {
                if (discovered == null || discovered.isEmpty()) return;
                main.post(() -> {
                    if (destroyed) return;
                    knownSeasonTitles.addAll(discovered);
                    List<ShortDramaSeriesGrouper.SeasonEntry> merged =
                            ShortDramaSeriesGrouper.mergeAndSortSeasons(knownSeasonTitles, wantKey, title.id());
                    if (merged.size() < 2) return;
                    boolean changed = merged.size() != seasonEntries.size();
                    if (!changed) {
                        for (int i = 0; i < merged.size(); i++) {
                            if (merged.get(i).title().id() != seasonEntries.get(i).title().id()) {
                                changed = true;
                                break;
                            }
                        }
                    }
                    if (changed) {
                        seasonEntries = merged;
                        rebuildSeasonBar(true);
                        if (detail != null) {
                            episodeHeaderTitle.setText(formatCurrentEpisodeSectionTitle(displayedEpisodes.size()));
                        }
                    }
                });
            };
            try {
                List<Catalog.Title> full = catalog.searchShortDramaSiblings(baseQuery, network, applyDiscovered);
                applyDiscovered.accept(full);
            } catch (Exception ignored) {
            }
        });
    }

    private void loadDetail(boolean initialReveal) {
        final int gen = ++detailLoadGeneration;
        final Catalog.Title targetTitle = this.title;
        if (initialReveal) {
            errorBox.setVisibility(View.GONE);
            contentLayer.setVisibility(View.INVISIBLE);
            contentLayer.setAlpha(0f);
            skeletonOverlay.setVisibility(View.VISIBLE);
            skeletonOverlay.setAlpha(1f);
            skeletonOverlay.startShimmer(skeletonContent);
        }

        network.execute(() -> {
            // 1) TMDB 查询走独立 enricher 线程池；短剧默认不收录于 TMDB，直接 0ms 复用缓存不阻塞 2.8 秒，显著加速开页与切季
            boolean preKnownShort = isShortDramaHint || catalog.isShortDrama(targetTitle.id());
            java.util.concurrent.Future<OnlineMetadataEnricher.Metadata> metaFuture = preKnownShort
                    ? null
                    : enricher.submitFetch(targetTitle, null, true);

            Catalog.Detail loaded;
            try {
                if (targetTitle.sourceRef() != null && !targetTitle.sourceRef().isEmpty()) {
                    loaded = EnglishSources.loadDetail(targetTitle);
                } else {
                    loaded = catalog.detail(targetTitle);
                }
            } catch (Exception e) {
                if (metaFuture != null) metaFuture.cancel(true);
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                String msg = Catalog.friendlyErrorMessage(cause);
                main.post(() -> {
                    if (destroyed || gen != detailLoadGeneration) return;
                    if (initialReveal) {
                        skeletonOverlay.stopShimmer();
                        skeletonOverlay.setVisibility(View.GONE);
                        errorMessageView.setText("影片详情加载失败：" + msg);
                        errorBox.setVisibility(View.VISIBLE);
                        errorRetryBtn.post(errorRetryBtn::requestFocus);
                    } else {
                        statusBanner.setText("切换失败：" + msg + "，可点击播放键重试或选择其他季");
                        statusBanner.setVisibility(View.VISIBLE);
                        primaryPlayBtn.update("↻  重试加载本季", 0.0);
                    }
                });
                return;
            }

            boolean shortDramaContext = preKnownShort || loaded.isShortDrama() || catalog.isShortDrama(targetTitle.id());
            OnlineMetadataEnricher.Metadata meta = null;
            if (shortDramaContext) {
                if (metaFuture != null) {
                    if (metaFuture.isDone()) {
                        try { meta = metaFuture.get(); } catch (Exception ignored) {}
                    } else {
                        metaFuture.cancel(true);
                    }
                }
                if (meta == null) meta = enricher.peekCache(targetTitle.id());
            } else if (metaFuture != null) {
                try {
                    meta = metaFuture.get(2800L, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    metaFuture.cancel(true);
                    meta = enricher.peekCache(targetTitle.id());
                }
            }

            // 若初始标题缺少分季/集数/年份线索导致误判为同名电影或年份错配，使用已拉回的完整 detail 上下文强制修正一次
            if (!shortDramaContext && OnlineMetadataEnricher.needsDetailRefinement(targetTitle, loaded, meta)) {
                OnlineMetadataEnricher.Metadata refined = enricher.fetchSyncWithDetail(targetTitle, loaded);
                if (refined != null) meta = refined;
            }

            // 2) 首屏揭示前预解码背景图与 ClearLogo；原地切季时背景由 loadBackdrop 异步平滑切换，不卡住选集秒出
            final OnlineMetadataEnricher.Metadata finalMeta = meta;
            if (initialReveal) {
                String bgUrl = (finalMeta != null && !finalMeta.backdropUrl().isEmpty())
                        ? finalMeta.backdropUrl() : targetTitle.poster();
                String logoUrl = finalMeta != null ? finalMeta.logoUrl() : "";

                images.preloadBackdrop(bgUrl, targetTitle.poster(), shortDramaContext ? 700L : 1500L);
                if (!logoUrl.isEmpty()) {
                    images.preloadLogo(logoUrl, 1200L);
                }
            }

            // 3) 单次原子绑定全部区域并淡出骨架屏（切季时原地丝滑更新，不抢走当前焦点）
            main.post(() -> {
                if (destroyed || gen != detailLoadGeneration) return;
                this.detail = loaded;
                this.metadata = finalMeta;
                if (initialReveal) {
                    onDetailLoadedAtomic();
                } else {
                    onSeasonSwitchedInPlace();
                }
                if (shortDramaContext) {
                    discoverShortDramaSeasonsIfNeeded();
                }
            });
        });
    }

    private void onDetailLoadedAtomic() {
        statusBanner.setVisibility(View.GONE);
        errorBox.setVisibility(View.GONE);
        applyMetadataVisuals();
        refreshDisplayedEpisodes();
        buildLinePickerGrid();
        syncActionStatesInPlace();
        syncEpisodeModeViews();
        scrollActiveSeasonIntoView();

        contentLayer.setVisibility(View.VISIBLE);
        contentLayer.setAlpha(1f);
        if (ui.reduceMotion()) {
            skeletonOverlay.stopShimmer();
            skeletonOverlay.setVisibility(View.GONE);
        } else {
            skeletonOverlay.animate()
                    .alpha(0f)
                    .setDuration(160L)
                    .setInterpolator(TvUi.EASE)
                    .withEndAction(() -> {
                        skeletonOverlay.stopShimmer();
                        skeletonOverlay.setVisibility(View.GONE);
                    })
                    .start();
        }
        focusPrimary();
    }

    private void onSeasonSwitchedInPlace() {
        statusBanner.setVisibility(View.GONE);
        errorBox.setVisibility(View.GONE);
        applyMetadataVisuals();
        refreshDisplayedEpisodes();
        buildLinePickerGrid();
        syncActionStatesInPlace();
        syncEpisodeModeViews();
        stillsRecycler.scrollToPosition(0);
        gridRecycler.scrollToPosition(0);
    }

    private String formatCurrentEpisodeSectionTitle(int episodeCount) {
        String seasonLabel = resolvedSeasonLabel();
        if (!seasonLabel.isEmpty()) {
            return seasonLabel + " · 选集（共 " + episodeCount + " 集）";
        }
        return "选集（共 " + episodeCount + " 集）";
    }

    private void refreshDisplayedEpisodes() {
        displayedEpisodes = new ArrayList<>();
        if (detail != null && !detail.lines().isEmpty()) {
            int idx = (selectedLineIndex >= 0 && selectedLineIndex < detail.lines().size()) ? selectedLineIndex : 0;
            displayedEpisodes.addAll(detail.lines().get(idx).episodes());
        }
        int minNum = Integer.MAX_VALUE;
        for (Catalog.Episode ep : displayedEpisodes) {
            int n = OnlineMetadataEnricher.extractEpisodeNumber(ep.name());
            if (n > 0 && n < minNum) minNum = n;
        }
        minEpNumInLine = minNum == Integer.MAX_VALUE ? 1 : minNum;

        if (!userToggledMode) {
            // 详情页默认始终使用剧照视图（无单集 TMDB 剧照时自动回退剧集背景/海报，用户可手动切到网格）
            stillsMode = true;
        }
        episodeSection.setVisibility(displayedEpisodes.size() > 1 ? View.VISIBLE : View.GONE);
        episodeHeaderTitle.setText(formatCurrentEpisodeSectionTitle(displayedEpisodes.size()));
        int maxPage = Math.max(0, (displayedEpisodes.size() - 1) / GRID_PAGE_SIZE);
        if (gridRangePage > maxPage) gridRangePage = 0;
        rebuildGridRangeBar();
        syncEpisodeModeViews();
        stillsAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
    }

    private void rebuildGridRangeBar() {
        gridRangeBar.removeAllViews();
        int total = displayedEpisodes.size();
        if (total <= GRID_PAGE_SIZE) return;
        int pages = (total + GRID_PAGE_SIZE - 1) / GRID_PAGE_SIZE;
        for (int p = 0; p < pages; p++) {
            int start = p * GRID_PAGE_SIZE + 1;
            int end = Math.min(total, (p + 1) * GRID_PAGE_SIZE);
            final int pageIdx = p;
            Button pill = ui.button(start + "-" + end, () -> {
                if (gridRangePage != pageIdx) {
                    gridRangePage = pageIdx;
                    rebuildGridRangeBar();
                    gridAdapter.notifyDataSetChanged();
                }
            });
            ui.sp(pill, 11f);
            pill.setMinHeight(ui.dp(28));
            pill.setMinimumHeight(ui.dp(28));
            pill.setPadding(ui.dp(11), ui.dp(2), ui.dp(11), ui.dp(2));
            pill.setSelected(p == gridRangePage);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            if (p > 0) lp.leftMargin = ui.dp(8);
            gridRangeBar.addView(pill, lp);
        }
    }

    private void switchEpisodeMode(boolean toStills) {
        userToggledMode = true;
        stillsMode = toStills;
        syncEpisodeModeViews();
    }

    private void syncEpisodeModeViews() {
        stillsTabBtn.setSelected(stillsMode);
        gridTabBtn.setSelected(!stillsMode);
        stillsRailHost.setVisibility(stillsMode ? View.VISIBLE : View.GONE);
        gridRecycler.setVisibility(stillsMode ? View.GONE : View.VISIBLE);
        boolean showRange = !stillsMode && displayedEpisodes.size() > GRID_PAGE_SIZE;
        gridRangeScroll.setVisibility(showRange ? View.VISIBLE : View.GONE);
    }

    /** 原地更新主播放按钮、已看、收藏、选线按钮文案与状态，绝不重建视图或丢失焦点！ */
    private void syncActionStatesInPlace() {
        Catalog.Episode target = targetPrimaryEpisode();
        PlaybackHistory.Entry latest = target != null ? history.findEpisode(title.id(), target) : history.latestForTitle(title.id());
        boolean watched = target != null && history.isWatched(title.id(), target);

        if (detail == null) {
            primaryPlayBtn.update("▶  正在加载线路…", 0.0);
        } else if (target == null) {
            primaryPlayBtn.update("暂无可播线路", 0.0);
        } else if (!watched && latest != null && latest.isInProgress()) {
            primaryPlayBtn.update("▶  继续 " + target.name() + " · " + PlaybackHistory.formatTime(latest.position()), latest.progress());
        } else if (watched && displayedEpisodes.size() > 1) {
            primaryPlayBtn.update("▶  重播 " + target.name(), 0.0);
        } else if (displayedEpisodes.size() > 1) {
            primaryPlayBtn.update("▶  播放 " + target.name(), 0.0);
        } else {
            primaryPlayBtn.update(watched ? "▶  重新播放" : "▶  立即播放",
                    (!watched && latest != null && !latest.isFinished()) ? latest.progress() : 0.0);
        }

        if (target != null && displayedEpisodes.size() > 1) {
            int epNum = OnlineMetadataEnricher.extractEpisodeNumber(target.name());
            OnlineMetadataEnricher.EpisodeArt art = (metadata != null && epNum > 0)
                    ? metadata.resolvedEpisodeArtwork(epNum, minEpNumInLine) : null;
            String sub = formatEpisodeLabel(target.name(), art != null ? art.name() : "", title.name());
            if (watched) sub += "（已看完）";
            else if (latest != null && latest.isInProgress()) sub += "（已看 " + Math.round(latest.progress() * 100) + "%）";
            episodeSubhead.setText(sub);
            episodeSubhead.setVisibility(View.VISIBLE);
        } else {
            episodeSubhead.setVisibility(View.GONE);
        }

        watchedBtn.setActive(watched);
        watchedBtn.setHintText(watched ? "已看完" : "标为已看");

        boolean fav = favorites.isFavorited(title.id());
        favBtn.setActive(fav);
        favBtn.setHintText(fav ? "已收藏" : "收藏");

        if (detail != null && !detail.lines().isEmpty()) {
            if (selectedLineIndex < 0) {
                lineToggleBtn.setHintText("自动选线 · 共 " + detail.lines().size() + " 条");
            } else {
                lineToggleBtn.setHintText("当前线路 · " + detail.lines().get(selectedLineIndex).name());
            }
            lineToggleBtn.setActive(linePickerOpen || selectedLineIndex >= 0);
        } else {
            lineToggleBtn.setHintText("自动选线");
            lineToggleBtn.setActive(false);
        }
        refreshFocusedActionHint();
    }

    private void onActionIconFocusChanged(TvUi.IconActionButton btn, boolean hasFocus) {
        if (hasFocus) {
            actionHintView.setText(btn.hintText());
            actionHintView.animate().cancel();
            actionHintView.animate().alpha(1f).setDuration(140).start();
        } else {
            main.post(this::refreshFocusedActionHint);
        }
    }

    private void refreshFocusedActionHint() {
        TvUi.IconActionButton focused = null;
        if (watchedBtn.isFocused()) focused = watchedBtn;
        else if (favBtn.isFocused()) focused = favBtn;
        else if (lineToggleBtn.isFocused()) focused = lineToggleBtn;

        actionHintView.animate().cancel();
        if (focused != null) {
            actionHintView.setText(focused.hintText());
            actionHintView.animate().alpha(1f).setDuration(120).start();
        } else {
            actionHintView.animate().alpha(0f).setDuration(120).start();
        }
    }

    private String resolveSiblingFallbackPoster() {
        String own = title.poster() != null ? title.poster().trim() : "";
        for (Catalog.Title sibling : knownSeasonTitles) {
            if (sibling != null && sibling.poster() != null) {
                String p = sibling.poster().trim();
                if (!p.isEmpty() && !p.equals(own)) return p;
            }
        }
        return own;
    }

    private void applyMetadataVisuals() {
        String siblingPoster = resolveSiblingFallbackPoster();
        String ownPoster = (title.poster() != null && !title.poster().trim().isEmpty())
                ? title.poster().trim() : siblingPoster;
        String bg = (metadata != null && !metadata.backdropUrl().isEmpty())
                ? metadata.backdropUrl() : ownPoster;
        images.loadBackdrop(backdropView, bg, siblingPoster, false, false, null);

        String seasonLabel = resolvedSeasonLabel();
        boolean showBesideText = shouldShowSeasonBesideText(title.name(), seasonLabel)
                && !ShortDramaSeriesGrouper.parse(title.name()).explicitSeason();
        seasonLogoBadge.setText(seasonLabel);
        seasonLogoBadge.setVisibility(View.GONE);
        seasonTextBadge.setText(seasonLabel);
        seasonTextBadge.setVisibility(showBesideText ? View.VISIBLE : View.GONE);
        if (metadata != null && !metadata.logoUrl().isEmpty()) {
            titleView.setText(title.name());
            titleLockup.setVisibility(View.VISIBLE);
            logoView.setVisibility(View.VISIBLE);
            images.loadLogoFitted(logoView, metadata.logoUrl(), ui.dp(420), ui.dp(90), () -> {
                if (!destroyed) {
                    titleLockup.setVisibility(View.GONE);
                    seasonLogoBadge.setVisibility(seasonLabel.isEmpty() ? View.GONE : View.VISIBLE);
                }
            });
        } else {
            logoView.setVisibility(View.GONE);
            titleView.setText(title.name());
            titleLockup.setVisibility(View.VISIBLE);
        }

        String score = !title.rating().isEmpty() ? title.rating()
                : (metadata != null && !metadata.rating().isEmpty() ? metadata.rating() : "");
        if (!score.isEmpty()) {
            ratingBadge.setText("★ " + score);
            ratingBadge.setVisibility(View.VISIBLE);
        } else {
            ratingBadge.setVisibility(View.GONE);
        }

        metaLine.setText(buildMetaLine(metadata, detail, title.subtitle(), title.name()));

        String syn = resolveSynopsis();
        if (!syn.isEmpty()) {
            synopsisView.setText(syn);
            synopsisView.setVisibility(View.VISIBLE);
        } else {
            synopsisView.setVisibility(View.GONE);
        }

        if (metadata != null && !metadata.cast().isEmpty()) {
            castItems.clear();
            castItems.addAll(metadata.cast());
            castAdapter.notifyDataSetChanged();
            castSection.setVisibility(View.VISIBLE);
        } else {
            castSection.setVisibility(View.GONE);
        }
    }

    private String resolveSynopsis() {
        if (metadata != null && !metadata.overview().isEmpty()) return metadata.overview();
        if (detail != null && !detail.description().isEmpty()) return detail.description();
        return "";
    }

    /** 从片名提取季标签（如「第 10 季」）；无明确季号时返回空串。 */
    static String resolveSeasonBadgeText(String titleName) {
        return resolveSeasonBadgeText(titleName, null);
    }

    /** 统一季标提取：优先采用片名显式季号，其次采用 TMDB 多季剧集识别出的季号（如未写「第一季」的《汪汪队之小砾与工程家族》《模范出租车》）。 */
    static String resolveSeasonBadgeText(String titleName, OnlineMetadataEnricher.Metadata meta) {
        int seasonNum = OnlineMetadataEnricher.parseSeasonNumber(titleName);
        if (seasonNum <= 0 && meta != null && meta.seasonNumber() > 0) {
            seasonNum = meta.seasonNumber();
        }
        return seasonNum > 0 ? "第 " + seasonNum + " 季" : "";
    }

    /** 无 ClearLogo 时仅当片名本身未含显式季号（如《汪汪队之小砾与工程家族》《模范出租车3》）才在文字标题旁补徽标，避免重复。 */
    static boolean shouldShowSeasonBesideText(String titleName, String seasonLabel) {
        return seasonLabel != null && !seasonLabel.isEmpty()
                && OnlineMetadataEnricher.parseSeasonNumber(titleName) == 0;
    }

    /** 选集区标题：多季剧集显式带出季数，方便下滑选集时仍清楚当前是第几季。 */
    static String formatEpisodeSectionTitle(String titleName, int episodeCount) {
        return formatEpisodeSectionTitle(titleName, null, episodeCount);
    }

    static String formatEpisodeSectionTitle(String titleName, OnlineMetadataEnricher.Metadata meta, int episodeCount) {
        String seasonLabel = resolveSeasonBadgeText(titleName, meta);
        if (!seasonLabel.isEmpty()) {
            return seasonLabel + " · 选集（共 " + episodeCount + " 集）";
        }
        return "选集（共 " + episodeCount + " 集）";
    }

    /** 合并片源集名与 TMDB 单集标题，自动过滤 TMDB 默认占位集名（如“第 1 集”“Episode 1”）及重复集号前缀。 */
    static String formatEpisodeLabel(String episodeName, String artworkTitle, String seriesTitle) {
        String base = episodeName != null ? episodeName.trim() : "";
        String art = artworkTitle != null ? artworkTitle.trim() : "";
        if (base.isEmpty()) return art;
        if (art.isEmpty()) return base;

        String series = seriesTitle != null ? seriesTitle.trim() : "";
        if (!series.isEmpty() && compactEpisodeText(art).equals(compactEpisodeText(series))) {
            return base;
        }
        if (isGenericEpisodePlaceholder(art)) {
            return base;
        }
        String baseCompact = compactEpisodeText(base);
        String artCompact = compactEpisodeText(art);
        if (artCompact.isEmpty() || artCompact.equals(baseCompact)) {
            return base;
        }
        int baseNum = OnlineMetadataEnricher.extractEpisodeNumber(base);
        String cleanedArt = stripRedundantEpisodePrefix(art, base, baseNum);
        if (cleanedArt.isEmpty() || isGenericEpisodePlaceholder(cleanedArt)
                || compactEpisodeText(cleanedArt).equals(baseCompact)) {
            return base;
        }
        return base + " · " + cleanedArt;
    }

    private static String compactEpisodeText(String text) {
        if (text == null) return "";
        String norm = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
                .toLowerCase(java.util.Locale.ROOT);
        return norm.replaceAll("[\\s\\p{Z}·•\\-_:：.,。!！?？()（）\\[\\]【】]+", "");
    }

    private static boolean isGenericEpisodePlaceholder(String raw) {
        if (raw == null) return true;
        String norm = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
                .trim().toLowerCase(java.util.Locale.ROOT);
        if (norm.isEmpty()) return true;
        if (norm.matches("第\\s*[0-9一二三四五六七八九十百零两]+\\s*[集话話回期]?")) return true;
        if (norm.matches("(?:s\\s*\\d{1,2}\\s*)?(?:episode|ep\\.?|e)\\s*0*\\d{1,4}")) return true;
        return norm.matches("0*\\d{1,4}");
    }

    private static String stripRedundantEpisodePrefix(String raw, String baseLabel, int expectedEpNum) {
        String trimmed = raw.trim();
        if (baseLabel != null && !baseLabel.isEmpty()) {
            String baseTrim = baseLabel.trim();
            if (!baseTrim.isEmpty() && trimmed.length() > baseTrim.length()
                    && trimmed.regionMatches(true, 0, baseTrim, 0, baseTrim.length())) {
                String tail = trimmed.substring(baseTrim.length());
                if (tail.matches("^\\s*[:：\\-·•—–|/].+")) {
                    return tail.replaceFirst("^\\s*[:：\\-·•—–|/\\s]+", "").trim();
                }
                if (tail.matches("^\\s+.+")) {
                    String afterSpace = tail.trim();
                    if (!afterSpace.matches("^(?:[上中下前后]|[（(][上中下前后][）)])$")) {
                        return afterSpace;
                    }
                }
            }
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^(?:第\\s*([0-9０-９一二三四五六七八九十百零两]+)\\s*[集话話回期](?:[上中下前后]|\\s*[（(][上中下前后][）)])?|(?:s\\d{1,2}\\s*)?(?:episode|ep\\.?|e)\\s*0*(\\d{1,4}))(?:\\s*[:：\\-·•—–|/]\\s*|\\s+)(.+)$",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(trimmed);
        if (m.matches()) {
            String tok = m.group(1) != null ? m.group(1) : m.group(2);
            String tokNorm = java.text.Normalizer.normalize(tok, java.text.Normalizer.Form.NFKC);
            int prefNum = OnlineMetadataEnricher.parseChineseOrArabicNumber(tokNorm);
            String remainder = m.group(3).trim();
            if ((expectedEpNum <= 0 || prefNum == expectedEpNum)
                    && !remainder.matches("^(?:[上中下前后]|[（(][上中下前后][）)])$")) {
                return remainder;
            }
        }
        return trimmed;
    }

    /** 合并 TMDB 元数据与片源标签，自动清理乱码占位符、英文类型名、片名重复、近义重复标签及超长 SEO 词条。 */
    static String buildMetaLine(OnlineMetadataEnricher.Metadata meta, Catalog.Detail detail, String fallbackSubtitle) {
        return buildMetaLine(meta, detail, fallbackSubtitle, "");
    }

    static String buildMetaLine(OnlineMetadataEnricher.Metadata meta, Catalog.Detail detail,
                                String fallbackSubtitle, String titleName) {
        List<String> sourceTokens = new ArrayList<>();
        String sourceYear = "";
        if (detail != null && detail.tags() != null && !detail.tags().isEmpty()) {
            for (String raw : detail.tags().split("\\s*[·|/]\\s*")) {
                String tok = raw.trim();
                if (tok.isEmpty()) continue;
                if (tok.matches("(?:19|20)\\d{2}")) {
                    if (sourceYear.isEmpty()) sourceYear = tok;
                } else {
                    sourceTokens.add(tok);
                }
            }
        }
        String tmdbYear = (meta != null && meta.year() != null) ? meta.year().trim() : "";
        String chosenYear = !sourceYear.isEmpty() ? sourceYear : tmdbYear;

        List<String> out = new ArrayList<>();
        if (!chosenYear.isEmpty()) out.add(chosenYear);

        String tmdbGenres = (meta != null && meta.genres() != null)
                ? OnlineMetadataEnricher.localizeGenres(meta.genres()) : "";
        if (!tmdbGenres.isEmpty()) out.add(tmdbGenres);

        String titleCompact = titleName != null ? SearchResultSorter.compact(titleName) : "";
        Set<String> seenConcepts = new java.util.HashSet<>();
        if (!tmdbGenres.isEmpty()) {
            for (String part : tmdbGenres.split("\\s*/\\s*")) {
                addMetaConcept(seenConcepts, part.trim());
            }
        }

        int extraAdded = 0;
        int charBudget = 0;
        for (String s : out) charBudget += s.length();
        for (String tok : sourceTokens) {
            if (isJunkMetaToken(tok)) continue;
            if (!titleCompact.isEmpty() && SearchResultSorter.compact(tok).equals(titleCompact)) continue;
            if (isRedundantMetaToken(tok, seenConcepts)) continue;
            // 控制单行整洁观感：已有年份+类型时最多再追加 4 项关键地区/题材标签，防止 10+ SEO 标签挤爆顶栏
            if (extraAdded >= 4 || (charBudget > 0 && charBudget + tok.length() + 5 > 52 && extraAdded >= 2)) {
                break;
            }
            out.add(tok);
            addMetaConcept(seenConcepts, tok);
            extraAdded++;
            charBudget += tok.length() + 5;
        }
        if (out.isEmpty() && fallbackSubtitle != null && !fallbackSubtitle.isEmpty()) {
            out.add(fallbackSubtitle);
        }
        return String.join("  ·  ", out);
    }

    private static boolean isJunkMetaToken(String tok) {
        if (tok == null) return true;
        String t = tok.trim();
        if (t.isEmpty()) return true;
        if (t.matches("^[.…\\-_~·•/|\\\\]+$") || t.contains("...") || t.contains("……")) return true;
        String lower = t.toLowerCase(java.util.Locale.ROOT);
        return lower.equals("未知") || lower.equals("暂无") || lower.equals("null")
                || lower.equals("none") || lower.equals("undefined");
    }

    private static void addMetaConcept(Set<String> seen, String raw) {
        if (raw == null || raw.isEmpty()) return;
        String t = raw.trim();
        seen.add(t);
        if (t.equals("记录片") || t.equals("纪录片") || t.equals("纪录")) {
            seen.add("纪录"); seen.add("纪录片"); seen.add("记录片");
        }
        if (t.contains("动画") || t.contains("动漫")) {
            seen.add("动画"); seen.add("动漫");
        }
        if (t.equals("动作冒险")) {
            seen.add("动作"); seen.add("冒险");
        }
        if (t.endsWith("片") && t.length() >= 3) {
            seen.add(t.substring(0, t.length() - 1));
        }
        if (t.equals("中国大陆") || t.equals("内地")) {
            seen.add("国产"); seen.add("国产剧"); seen.add("内地剧"); seen.add("中国动漫");
        } else if (t.equals("美国") || t.equals("英国") || t.equals("加拿大") || t.equals("法国")) {
            seen.add("欧美"); seen.add("欧美剧"); seen.add("欧美动漫");
        } else if (t.equals("日本")) {
            seen.add("日本剧"); seen.add("日剧"); seen.add("日韩动漫");
        } else if (t.equals("韩国")) {
            seen.add("韩国剧"); seen.add("韩剧"); seen.add("日韩动漫");
        } else if (t.equals("泰国")) {
            seen.add("泰国剧"); seen.add("泰剧");
        } else if (t.equals("中国香港")) {
            seen.add("香港剧"); seen.add("港剧");
        } else if (t.equals("中国台湾")) {
            seen.add("台湾剧"); seen.add("台剧");
        } else if (!t.equals("其它") && !t.equals("其他") && t.length() >= 2 && seen.contains("__has_country__")) {
            seen.add("海外"); seen.add("海外剧");
        }
        if (t.equals("中国大陆") || t.equals("美国") || t.equals("英国") || t.equals("日本") || t.equals("韩国")
                || t.equals("泰国") || t.equals("法国") || t.equals("加拿大") || t.equals("中国香港")
                || t.equals("中国台湾") || t.equals("印度尼西亚") || t.equals("德国") || t.equals("西班牙")
                || t.equals("意大利") || t.equals("澳大利亚") || t.equals("印度") || t.equals("俄罗斯")
                || t.equals("瑞典") || t.equals("挪威") || t.equals("丹麦")) {
            seen.add("__has_country__");
            if (!t.equals("中国大陆")) {
                seen.add("海外"); seen.add("海外剧");
            }
        }
    }

    private static boolean isRedundantMetaToken(String tok, Set<String> seen) {
        if (seen.contains(tok)) return true;
        if (tok.endsWith("片") && tok.length() >= 3 && seen.contains(tok.substring(0, tok.length() - 1))) {
            return true;
        }
        if ((tok.equals("记录片") || tok.equals("纪录片")) && seen.contains("纪录")) return true;
        if ((tok.contains("动漫") || tok.contains("动画")) && seen.contains("动画")) return true;
        if ((tok.equals("连续剧") || tok.equals("电视剧") || tok.equals("电影")) && !seen.isEmpty()) return true;
        return (tok.equals("其它") || tok.equals("其他")) && seen.contains("__has_country__");
    }

    private Catalog.Episode targetPrimaryEpisode() {
        if (displayedEpisodes.isEmpty()) return null;
        PlaybackHistory.Entry latest = history.latestForTitle(title.id());
        if (latest != null) {
            for (int i = 0; i < displayedEpisodes.size(); i++) {
                Catalog.Episode ep = displayedEpisodes.get(i);
                if (ep.identity().equals(latest.episode().identity())) {
                    if (history.isWatched(title.id(), ep) && displayedEpisodes.size() > 1) {
                        Catalog.Episode next = MainActivity.findNextEpisode(detail, ep, selectedLineIndex);
                        if (next != null) {
                            for (Catalog.Episode cand : displayedEpisodes) {
                                if (cand.identity().equals(next.identity())) {
                                    return cand;
                                }
                            }
                        }
                    }
                    return ep;
                }
            }
        }
        return displayedEpisodes.get(0);
    }

    private void triggerPrimaryPlay() {
        if (detail == null) {
            loadDetail(contentLayer.getVisibility() != View.VISIBLE);
            return;
        }
        Catalog.Episode ep = targetPrimaryEpisode();
        if (ep != null) {
            onPlay.play(title, detail, ep, selectedLineIndex);
        }
    }

    private void onTogglePrimaryWatched() {
        Catalog.Episode ep = targetPrimaryEpisode();
        if (ep == null) return;
        history.toggleWatched(title.id(), ep);
        syncActionStatesInPlace();
        stillsAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        if (onDataChanged != null) onDataChanged.run();
    }

    private void onToggleFavorite() {
        favorites.toggle(title, title.subtitle());
        syncActionStatesInPlace();
        if (onDataChanged != null) onDataChanged.run();
    }

    private void onToggleLinePicker() {
        if (detail == null || detail.lines().isEmpty()) return;
        linePickerOpen = !linePickerOpen;
        linePickerPanel.setVisibility(linePickerOpen ? View.VISIBLE : View.GONE);
        syncActionStatesInPlace();
    }

    private void buildLinePickerGrid() {
        linePickerPanel.removeAllViews();
        if (detail == null || detail.lines().isEmpty()) return;

        linePickerPanel.addView(ui.text("选择播放线路（自动选线会按序优先可播线路并自动去广告）", 12f, TvUi.MUTED, false));
        ui.gap(linePickerPanel, 10);

        List<String> labels = new ArrayList<>();
        labels.add("自动选线");
        for (Catalog.Line l : detail.lines()) {
            labels.add(l.name() + " (" + l.episodes().size() + ")");
        }

        int cols = 6;
        LinearLayout currentRow = null;
        for (int i = 0; i < labels.size(); i++) {
            if (i % cols == 0) {
                currentRow = ui.row();
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP);
                if (i > 0) rlp.topMargin = ui.dp(8);
                linePickerPanel.addView(currentRow, rlp);
            }
            int lineIdx = i - 1; // -1 = 自动
            Button b = ui.panelButton(labels.get(i), () -> {
                selectedLineIndex = lineIdx;
                linePickerOpen = false;
                linePickerPanel.setVisibility(View.GONE);
                buildLinePickerGrid();
                refreshDisplayedEpisodes();
                syncActionStatesInPlace();
                lineToggleBtn.requestFocus();
            });
            ui.sp(b, 11.5f);
            b.setMinHeight(ui.dp(34));
            b.setMinimumHeight(ui.dp(34));
            b.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
            b.setSelected(selectedLineIndex == lineIdx);
            ui.cell(currentRow, b, 1f);
        }
        int rem = labels.size() % cols;
        if (rem != 0 && currentRow != null) {
            for (int k = rem; k < cols; k++) {
                ui.cell(currentRow, new View(ui.context()), 1f);
            }
        }
    }

    private void openEpisodeContextMenu(Catalog.Episode ep) {
        boolean watched = history.isWatched(title.id(), ep);
        ui.actionMenuDialog(ep.name(), List.of(
                new TvUi.DialogAction("播放 " + ep.name(), false, () -> {
                    if (detail != null) onPlay.play(title, detail, ep, selectedLineIndex);
                }),
                new TvUi.DialogAction(watched ? "标为未看" : "标为已看", false, () -> {
                    history.markWatched(title.id(), ep, !watched);
                    syncActionStatesInPlace();
                    stillsAdapter.notifyDataSetChanged();
                    gridAdapter.notifyDataSetChanged();
                    if (onDataChanged != null) onDataChanged.run();
                })
        ));
    }

    // ==================== 16:9 剧照选集 Adapter ====================

    private final class StillHolder extends RecyclerView.ViewHolder {
        final Squircle.ClipFrame artFrame;
        final ImageView stillImage;
        final View unwatchedCorner;
        final FrameLayout progressHost;
        final View focusRing;
        final TextView titleTv;
        final TextView subTv;

        StillHolder(LinearLayout container, Squircle.ClipFrame artFrame, ImageView stillImage,
                    View unwatchedCorner, FrameLayout progressHost, View focusRing,
                    TextView titleTv, TextView subTv) {
            super(container);
            this.artFrame = artFrame;
            this.stillImage = stillImage;
            this.unwatchedCorner = unwatchedCorner;
            this.progressHost = progressHost;
            this.focusRing = focusRing;
            this.titleTv = titleTv;
            this.subTv = subTv;
        }
    }

    private final class StillsAdapter extends RecyclerView.Adapter<StillHolder> {
        @Override
        public StillHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            int w = ui.dp(198);
            int h = ui.dp(111);
            LinearLayout col = ui.column();
            col.setFocusable(true);
            col.setFocusableInTouchMode(true);
            col.setClickable(true);
            col.setLongClickable(true);
            col.setLayoutParams(new ViewGroup.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT));

            Squircle.ClipFrame artFrame = new Squircle.ClipFrame(ui.context(), ui.dpf(TvUi.RADIUS_CARD));
            artFrame.setBackground(ui.squircle(TvUi.SURFACE, TvUi.RADIUS_CARD));

            ImageView img = new ImageView(ui.context());
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artFrame.addView(img, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            View bottomScrim = new View(ui.context());
            bottomScrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x00000000, 0x9908090A}));
            artFrame.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(42), Gravity.BOTTOM));

            Squircle.UnwatchedCornerBadge corner = new Squircle.UnwatchedCornerBadge(ui.context(), ui.dpf(4f));
            artFrame.addView(corner, new FrameLayout.LayoutParams(ui.dp(30), ui.dp(30), Gravity.TOP | Gravity.END));

            FrameLayout prog = new FrameLayout(ui.context());
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(3.5f), Gravity.BOTTOM);
            plp.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(7));
            artFrame.addView(prog, plp);

            View ring = new View(ui.context());
            ring.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_RING, 2.5f, TvUi.RADIUS_CARD));
            ring.setAlpha(0f);
            artFrame.addView(ring, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            col.addView(artFrame, new LinearLayout.LayoutParams(w, h));

            TextView tTv = ui.text("", 12f, TvUi.INK_SOFT, true);
            tTv.setSingleLine(true);
            tTv.setEllipsize(TextUtils.TruncateAt.END);
            tTv.setPadding(ui.dp(2), ui.dp(6), ui.dp(2), 0);
            col.addView(tTv, new LinearLayout.LayoutParams(w, TvUi.WRAP));

            TextView sTv = ui.text("", 10.5f, TvUi.SUBTLE, false);
            sTv.setSingleLine(true);
            sTv.setEllipsize(TextUtils.TruncateAt.END);
            sTv.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), 0);
            col.addView(sTv, new LinearLayout.LayoutParams(w, TvUi.WRAP));

            col.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) FocusSound.playTick();
                if (ui.reduceMotion()) {
                    artFrame.animate().cancel();
                    artFrame.setScaleX(1f);
                    artFrame.setScaleY(1f);
                    ring.animate().cancel();
                    ring.setAlpha(hasFocus ? 1f : 0f);
                    tTv.animate().cancel();
                    tTv.setTranslationY(0f);
                    sTv.animate().cancel();
                    sTv.setTranslationY(0f);
                } else {
                    artFrame.animate().scaleX(hasFocus ? 1.06f : 1f).scaleY(hasFocus ? 1.06f : 1f)
                            .setDuration(150).setInterpolator(TvUi.EASE).start();
                    ring.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
                    tTv.animate().translationY(hasFocus ? ui.dpf(3f) : 0f).setDuration(150).start();
                    sTv.animate().translationY(hasFocus ? ui.dpf(3f) : 0f).setDuration(150).start();
                }
                artFrame.setElevation(hasFocus ? ui.dpf(12f) : 0f);
                tTv.setTextColor(hasFocus ? TvUi.INK : TvUi.INK_SOFT);
                col.setZ(hasFocus ? ui.dpf(6f) : 0f);
            });

            return new StillHolder(col, artFrame, img, corner, prog, ring, tTv, sTv);
        }

        @Override
        public void onBindViewHolder(StillHolder h, int position) {
            Catalog.Episode ep = displayedEpisodes.get(position);
            int epNum = OnlineMetadataEnricher.extractEpisodeNumber(ep.name());
            OnlineMetadataEnricher.EpisodeArt art = (metadata != null && epNum > 0)
                    ? metadata.resolvedEpisodeArtwork(epNum, minEpNumInLine) : null;
            PlaybackHistory.Entry rec = history.findEpisode(title.id(), ep);
            boolean watched = history.isWatched(title.id(), ep);

            String label = formatEpisodeLabel(ep.name(), art != null ? art.name() : "", title.name());
            h.titleTv.setText(label);

            List<String> subs = new ArrayList<>();
            if (art != null && art.runtimeMin() > 0) subs.add(art.runtimeMin() + " 分钟");
            if (watched) subs.add("已看完");
            else if (rec != null && rec.isInProgress()) subs.add("已看 " + Math.round(rec.progress() * 100) + "%");
            else subs.add("未看");
            h.subTv.setText(String.join(" · ", subs));
            h.itemView.setContentDescription(label + "，" + String.join("，", subs));

            h.unwatchedCorner.setVisibility(watched ? View.GONE : View.VISIBLE);

            h.progressHost.removeAllViews();
            if (rec != null && rec.progress() > 0.01 && !watched) {
                h.progressHost.setVisibility(View.VISIBLE);
                h.progressHost.addView(ui.progressBar(rec.progress()), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
            } else {
                h.progressHost.setVisibility(View.GONE);
            }

            boolean hasUniqueStill = art != null && !art.stillUrl().isEmpty();
            String siblingPoster = resolveSiblingFallbackPoster();
            String ownPoster = (title.poster() != null && !title.poster().trim().isEmpty())
                    ? title.poster().trim() : siblingPoster;
            String backdropFallback = (metadata != null && !metadata.backdropUrl().isEmpty())
                    ? metadata.backdropUrl() : ownPoster;
            String imgUrl = hasUniqueStill ? art.stillUrl() : backdropFallback;
            String secondaryFallback = hasUniqueStill ? backdropFallback : siblingPoster;
            Object prevTag = h.stillImage.getTag();
            boolean upgradingFromPoster = hasUniqueStill && prevTag instanceof String s
                    && !ownPoster.isEmpty() && s.startsWith(ownPoster + "@");
            images.loadStillWithFallback(h.stillImage, imgUrl, secondaryFallback, upgradingFromPoster, null);

            h.itemView.setOnClickListener(v -> {
                if (detail != null) onPlay.play(title, detail, ep, selectedLineIndex);
            });
            h.itemView.setOnLongClickListener(v -> {
                openEpisodeContextMenu(ep);
                return true;
            });
            h.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
                    openEpisodeContextMenu(ep);
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            return displayedEpisodes.size();
        }
    }

    // ==================== 6 列紧凑选集网格 Adapter ====================

    private final class GridHolder extends RecyclerView.ViewHolder {
        final Squircle.ClipFrame cardClip;
        final TextView labelTv;
        final TextView stateTv;
        final View unwatchedCorner;
        final FrameLayout progHost;

        GridHolder(FrameLayout outer, Squircle.ClipFrame cardClip, TextView labelTv,
                   TextView stateTv, View unwatchedCorner, FrameLayout progHost) {
            super(outer);
            this.cardClip = cardClip;
            this.labelTv = labelTv;
            this.stateTv = stateTv;
            this.unwatchedCorner = unwatchedCorner;
            this.progHost = progHost;
        }
    }

    private final class EpisodeGridAdapter extends RecyclerView.Adapter<GridHolder> {
        @Override
        public GridHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            FrameLayout outer = new FrameLayout(ui.context());
            outer.setFocusable(true);
            outer.setFocusableInTouchMode(true);
            outer.setClickable(true);
            outer.setLongClickable(true);
            outer.setClipChildren(false);
            outer.setClipToPadding(false);
            outer.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)));

            Squircle.ClipFrame clip = new Squircle.ClipFrame(ui.context(), ui.dpf(TvUi.RADIUS_BUTTON));
            clip.setBackground(ui.squircle(TvUi.SURFACE, TvUi.RADIUS_BUTTON));

            LinearLayout textCol = ui.column();
            textCol.setGravity(Gravity.CENTER);
            textCol.setPadding(ui.dp(10), ui.dp(4), ui.dp(16), ui.dp(6));

            TextView labelTv = ui.text("", 12.5f, TvUi.INK, true);
            labelTv.setSingleLine(true);
            labelTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(labelTv);

            TextView stateTv = ui.text("", 9.5f, TvUi.MUTED, false);
            stateTv.setSingleLine(true);
            textCol.addView(stateTv);
            clip.addView(textCol, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            Squircle.UnwatchedCornerBadge corner = new Squircle.UnwatchedCornerBadge(ui.context(), ui.dpf(3f));
            clip.addView(corner, new FrameLayout.LayoutParams(ui.dp(21), ui.dp(21), Gravity.TOP | Gravity.END));

            FrameLayout prog = new FrameLayout(ui.context());
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(3), Gravity.BOTTOM);
            plp.setMargins(ui.dp(6), 0, ui.dp(6), ui.dp(3));
            clip.addView(prog, plp);

            outer.addView(clip, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            ui.attachFocusScale(outer, 1.05f, 10f, (v, hasFocus) -> {
                clip.setBackground(hasFocus
                        ? ui.primaryFocusBackground(TvUi.RADIUS_BUTTON)
                        : ui.squircle(TvUi.SURFACE, TvUi.RADIUS_BUTTON));
                labelTv.setTextColor(hasFocus ? TvUi.FOCUS_INK : TvUi.INK);
                stateTv.setTextColor(hasFocus ? 0xFF3E4B5E : TvUi.MUTED);
            });

            return new GridHolder(outer, clip, labelTv, stateTv, corner, prog);
        }

        @Override
        public void onBindViewHolder(GridHolder h, int position) {
            int realIndex = gridRangePage * GRID_PAGE_SIZE + position;
            Catalog.Episode ep = displayedEpisodes.get(realIndex);
            PlaybackHistory.Entry rec = history.findEpisode(title.id(), ep);
            boolean watched = history.isWatched(title.id(), ep);

            h.labelTv.setText(ep.name());
            String stateDesc = "未看";
            if (watched) {
                h.stateTv.setText("已看完");
                h.stateTv.setVisibility(View.VISIBLE);
                stateDesc = "已看完";
            } else if (rec != null && rec.isInProgress()) {
                stateDesc = "已看 " + Math.round(rec.progress() * 100) + "%";
                h.stateTv.setText(stateDesc);
                h.stateTv.setVisibility(View.VISIBLE);
            } else {
                h.stateTv.setVisibility(View.GONE);
            }
            h.itemView.setContentDescription(ep.name() + "，" + stateDesc);

            h.unwatchedCorner.setVisibility(watched ? View.GONE : View.VISIBLE);

            h.progHost.removeAllViews();
            if (rec != null && rec.progress() > 0.01 && !watched) {
                h.progHost.setVisibility(View.VISIBLE);
                h.progHost.addView(ui.progressBar(rec.progress()), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
            } else {
                h.progHost.setVisibility(View.GONE);
            }

            h.itemView.setOnClickListener(v -> {
                if (detail != null) onPlay.play(title, detail, ep, selectedLineIndex);
            });
            h.itemView.setOnLongClickListener(v -> {
                openEpisodeContextMenu(ep);
                return true;
            });
            h.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
                    openEpisodeContextMenu(ep);
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            int start = gridRangePage * GRID_PAGE_SIZE;
            if (start >= displayedEpisodes.size()) return 0;
            return Math.min(GRID_PAGE_SIZE, displayedEpisodes.size() - start);
        }
    }

    // ==================== 演职员纯正圆头像 Adapter ====================

    private final class CastHolder extends RecyclerView.ViewHolder {
        final Squircle.CircleFrame avatarCircle;
        final ImageView avatarImg;
        final TextView initialsTv;
        final View focusRing;
        final TextView nameTv;
        final TextView roleTv;

        CastHolder(LinearLayout col, Squircle.CircleFrame avatarCircle, ImageView avatarImg,
                   TextView initialsTv, View focusRing, TextView nameTv, TextView roleTv) {
            super(col);
            this.avatarCircle = avatarCircle;
            this.avatarImg = avatarImg;
            this.initialsTv = initialsTv;
            this.focusRing = focusRing;
            this.nameTv = nameTv;
            this.roleTv = roleTv;
        }
    }

    private final class CastAdapter extends RecyclerView.Adapter<CastHolder> {
        @Override
        public CastHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            int w = ui.dp(82);
            int d = ui.dp(62);
            LinearLayout col = ui.column();
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setFocusable(true);
            col.setFocusableInTouchMode(true);
            col.setClickable(true);
            col.setLayoutParams(new ViewGroup.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 严格纯正圆容器（绝不把圆形头像压成 Squircle，未聚焦无多余边框）
            Squircle.CircleFrame circle = new Squircle.CircleFrame(ui.context());
            circle.setBackground(ui.circle(TvUi.SURFACE, Color.TRANSPARENT, 0f));

            ImageView img = new ImageView(ui.context());
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            circle.addView(img, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            TextView initials = ui.text("", 18f, TvUi.MUTED, true);
            initials.setGravity(Gravity.CENTER);
            circle.addView(initials, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            View ring = new View(ui.context());
            ring.setBackground(ui.circle(Color.TRANSPARENT, TvUi.FOCUS_RING, 2.5f));
            ring.setAlpha(0f);
            circle.addView(ring, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            col.addView(circle, new LinearLayout.LayoutParams(d, d));

            TextView name = ui.text("", 11f, TvUi.INK_SOFT, true);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(0, ui.dp(6), 0, 0);
            col.addView(name, new LinearLayout.LayoutParams(w, TvUi.WRAP));

            TextView role = ui.text("", 9.5f, TvUi.SUBTLE, false);
            role.setGravity(Gravity.CENTER);
            role.setSingleLine(true);
            role.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(role, new LinearLayout.LayoutParams(w, TvUi.WRAP));

            col.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) FocusSound.playTick();
                if (ui.reduceMotion()) {
                    circle.animate().cancel();
                    circle.setScaleX(1f);
                    circle.setScaleY(1f);
                    ring.animate().cancel();
                    ring.setAlpha(hasFocus ? 1f : 0f);
                } else {
                    circle.animate().scaleX(hasFocus ? 1.09f : 1f).scaleY(hasFocus ? 1.09f : 1f)
                            .setDuration(140).setInterpolator(TvUi.EASE).start();
                    ring.animate().alpha(hasFocus ? 1f : 0f).setDuration(120).start();
                }
                circle.setElevation(hasFocus ? ui.dpf(10f) : 0f);
                name.setTextColor(hasFocus ? TvUi.INK : TvUi.INK_SOFT);
            });

            return new CastHolder(col, circle, img, initials, ring, name, role);
        }

        @Override
        public void onBindViewHolder(CastHolder h, int position) {
            OnlineMetadataEnricher.CastMember c = castItems.get(position);
            h.nameTv.setText(c.name());
            h.roleTv.setText(c.character());
            h.itemView.setContentDescription("演职员 " + c.name()
                    + (c.character().isEmpty() ? "" : "，饰 " + c.character()) + "，点击搜索相关作品");
            h.initialsTv.setText(c.name().isEmpty() ? "" : c.name().substring(0, 1));
            if (!c.avatarUrl().isEmpty()) {
                h.initialsTv.setVisibility(View.VISIBLE);
                images.loadAvatar(h.avatarImg, c.avatarUrl(), () -> h.initialsTv.setVisibility(View.GONE));
            } else {
                h.avatarImg.setImageDrawable(null);
                h.initialsTv.setVisibility(View.VISIBLE);
            }
            h.itemView.setOnClickListener(v -> {
                if (onSearchActor != null) onSearchActor.accept(c.name());
            });
        }

        @Override
        public int getItemCount() {
            return castItems.size();
        }
    }
}

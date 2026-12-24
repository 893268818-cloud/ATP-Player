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
    private final Catalog.Title title;
    private final PlayRequest onPlay;
    private final Runnable onBack;
    private final Consumer<String> onSearchActor;
    private final Runnable onDataChanged;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final FrameLayout root;
    private final ImageView backdropView;
    private final ScrollView scrollView;
    private final LinearLayout content;

    // 顶部信息区（原地更新，绝不 removeAllViews 丢焦点）
    private final ImageView logoView;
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

    // 选集区
    private final LinearLayout episodeSection;
    private final TextView episodeHeaderTitle;
    private final Button stillsTabBtn;
    private final Button gridTabBtn;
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
    private List<Catalog.Episode> displayedEpisodes = new ArrayList<>();
    private int minEpNumInLine = 1;
    private boolean destroyed = false;

    DetailPane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
               PlaybackHistory history, FavoritesStore favorites,
               OnlineMetadataEnricher enricher, Catalog.Title title,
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
        this.onPlay = onPlay;
        this.onBack = onBack;
        this.onSearchActor = onSearchActor;
        this.onDataChanged = onDataChanged;

        root = new FrameLayout(ui.context());
        root.setBackgroundColor(TvUi.BASE);

        // 1) 全视口固定 Fanart 背景 + 影院多段暗幕（无 410dp 截断断层）
        backdropView = new ImageView(ui.context());
        backdropView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(backdropView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        View leftScrim = new View(ui.context());
        leftScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF408090A, 0xDF08090A, 0xA808090A, 0x4508090A, 0x1808090A}));
        root.addView(leftScrim, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        View bottomScrim = new View(ui.context());
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x4008090A, 0x7A08090A, 0xEA08090A, TvUi.BASE}));
        root.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 2) 可纵向滚动主体
        scrollView = new ScrollView(ui.context());
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scrollView.setClipChildren(false);
        scrollView.setClipToPadding(false);

        content = ui.column();
        content.setPadding(0, ui.dp(24), 0, ui.dp(36));

        // 顶行：返回按钮 + 英文标签
        LinearLayout topRow = ui.row();
        topRow.setPadding(ui.dp(40), 0, ui.dp(40), 0);
        Button backBtn = ui.button("‹  返回", onBack);
        backBtn.setMinHeight(ui.dp(34));
        backBtn.setMinimumHeight(ui.dp(34));
        backBtn.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4));
        topRow.addView(backBtn);

        if (title.isEnglish()) {
            ui.hgap(topRow, 10);
            TextView enTag = ui.text("英文原声", 11f, TvUi.INK, true);
            enTag.setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3));
            enTag.setBackground(ui.squircle(TvUi.BLUE_BADGE, 8f));
            topRow.addView(enTag);
        }
        content.addView(topRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(content, 20);

        // Hero 信息列（宽 540dp，充裕排布绝不截断）
        LinearLayout heroCol = ui.column();
        heroCol.setPadding(ui.dp(40), 0, ui.dp(40), 0);

        FrameLayout logoSlot = new FrameLayout(ui.context());
        logoView = new ImageView(ui.context());
        logoView.setScaleType(ImageView.ScaleType.FIT_START);
        logoView.setAdjustViewBounds(true);
        logoView.setVisibility(View.GONE);
        logoSlot.addView(logoView, new FrameLayout.LayoutParams(ui.dp(300), ui.dp(56), Gravity.START | Gravity.BOTTOM));

        titleView = ui.text(title.name(), 28f, TvUi.INK, true);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setShadowLayer(ui.dpf(8f), 0f, ui.dpf(2f), 0xBB000000);
        logoSlot.addView(titleView, new FrameLayout.LayoutParams(ui.dp(540), TvUi.WRAP, Gravity.START | Gravity.BOTTOM));
        heroCol.addView(logoSlot, new LinearLayout.LayoutParams(ui.dp(540), TvUi.WRAP));

        ui.gap(heroCol, 8);

        LinearLayout metaRow = ui.row();
        ratingBadge = ui.text("", 11.5f, TvUi.GOLD, true);
        ratingBadge.setPadding(ui.dp(8), ui.dp(2.5f), ui.dp(8), ui.dp(2.5f));
        ratingBadge.setBackground(ui.squircleOutline(0xCC11141B, 0x48F5B857, 1f, 8f));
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
        episodeSubhead.setPadding(0, ui.dp(6), 0, 0);
        episodeSubhead.setVisibility(View.GONE);
        heroCol.addView(episodeSubhead, new LinearLayout.LayoutParams(ui.dp(560), TvUi.WRAP));

        ui.gap(heroCol, 14);

        // 单排影院操作栏：主播放按钮 + 3 枚同高同曲率矢量小图标（已看 / 收藏 / 选线）+ 聚焦即时文案提示
        LinearLayout actionRow = ui.row();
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

        // 展开式 6 列选线面板
        linePickerPanel = ui.column();
        linePickerPanel.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        linePickerPanel.setBackground(ui.squircleOutline(0xE813161E, 0x2EFFFFFF, 1f, 14f));
        linePickerPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpp = new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP);
        lpp.topMargin = ui.dp(12);
        heroCol.addView(linePickerPanel, lpp);

        ui.gap(heroCol, 12);

        statusBanner = ui.text("正在获取播放线路与选集…", 12.5f, TvUi.MUTED, false);
        heroCol.addView(statusBanner);

        // 简介（可点击弹出全文）
        synopsisView = ui.text("", 13f, TvUi.INK_SOFT, false);
        synopsisView.setMaxLines(3);
        synopsisView.setEllipsize(TextUtils.TruncateAt.END);
        synopsisView.setLineSpacing(ui.dp(3.5f), 1.15f);
        synopsisView.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        synopsisView.setFocusable(true);
        synopsisView.setClickable(true);
        synopsisView.setVisibility(View.GONE);
        ui.attachFocusScale(synopsisView, 1.01f, 4f, (v, hasFocus) ->
                v.setBackground(hasFocus ? ui.squircleOutline(0x28FFFFFF, 0x55FFFFFF, 1f, 10f) : null));
        synopsisView.setOnClickListener(v -> {
            String full = resolveSynopsis();
            if (!full.isEmpty()) ui.textModal(title.name() + " · 简介", full);
        });
        LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(ui.dp(600), TvUi.WRAP);
        synLp.topMargin = ui.dp(8);
        heroCol.addView(synopsisView, synLp);

        content.addView(heroCol, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(content, 22);

        // 3) 选集区（剧照 / 网格 一键切换）
        episodeSection = ui.column();
        episodeSection.setVisibility(View.GONE);

        LinearLayout epHead = ui.row();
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

        ui.gap(episodeSection, 10);

        episodeBodyHost = new FrameLayout(ui.context());
        episodeBodyHost.setClipChildren(false);
        episodeBodyHost.setClipToPadding(false);

        // 剧照横向渐隐列表（全宽通栏 + 40dp 侧边安全区，滑入左/右边缘留白时平滑透明融入背景）
        stillsRecycler = new RecyclerView(ui.context());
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

        // 6 列紧凑选集网格
        gridRecycler = new RecyclerView(ui.context());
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
        RecyclerView castRecycler = new RecyclerView(ui.context());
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
        root.addView(scrollView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 立即用已有海报/首页预热缓存先铺背景，随后拉取详情与完整 TMDB 剧照
        OnlineMetadataEnricher.Metadata pre = enricher.peekCache(title.id());
        if (pre != null) {
            this.metadata = pre;
            applyMetadataVisuals();
        } else {
            images.loadBackdrop(backdropView, title.poster(), false, null);
        }
        syncActionStatesInPlace();
        loadDetail();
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

    void refreshPlaybackState() {
        syncActionStatesInPlace();
        stillsAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
    }

    void focusPrimary() {
        primaryPlayBtn.post(primaryPlayBtn::requestFocus);
    }

    void destroy() {
        destroyed = true;
    }

    private void loadDetail() {
        network.execute(() -> {
            try {
                Catalog.Detail loaded;
                if (title.sourceRef() != null && !title.sourceRef().isEmpty()) {
                    loaded = EnglishSources.loadDetail(title);
                } else {
                    loaded = catalog.detail(title);
                }
                main.post(() -> {
                    if (destroyed) return;
                    this.detail = loaded;
                    onDetailLoaded();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (destroyed) return;
                    statusBanner.setText("线路加载失败：" + e.getMessage());
                    statusBanner.setVisibility(View.VISIBLE);
                    primaryPlayBtn.update("重新加载线路", 0.0);
                });
            }
        });
    }

    private void onDetailLoaded() {
        statusBanner.setVisibility(View.GONE);
        refreshDisplayedEpisodes();
        buildLinePickerGrid();
        syncActionStatesInPlace();
        applyMetadataVisuals();
        focusPrimary();

        // 详情拿到后再以完整上下文向 TMDB 拉取季集剧照与演职员（默认始终保持剧照视图，除非用户手动切换网格）
        enricher.enrich(title, detail, meta -> main.post(() -> {
            if (destroyed || meta == null) return;
            this.metadata = meta;
            applyMetadataVisuals();
            syncActionStatesInPlace();
            syncEpisodeModeViews();
            stillsAdapter.notifyDataSetChanged();
        }));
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
        episodeHeaderTitle.setText("选集（共 " + displayedEpisodes.size() + " 集）");
        syncEpisodeModeViews();
        stillsAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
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
    }

    /** 原地更新主播放按钮、已看、收藏、选线按钮文案与状态，绝不重建视图或丢失焦点！ */
    private void syncActionStatesInPlace() {
        Catalog.Episode target = targetPrimaryEpisode();
        PlaybackHistory.Entry latest = target != null ? history.findEpisode(title.id(), target) : history.latestForTitle(title.id());

        if (detail == null) {
            primaryPlayBtn.update("▶  正在加载线路…", 0.0);
        } else if (target == null) {
            primaryPlayBtn.update("暂无可播线路", 0.0);
        } else if (latest != null && latest.isInProgress()) {
            primaryPlayBtn.update("▶  继续 " + target.name() + " · " + PlaybackHistory.formatTime(latest.position()), latest.progress());
        } else if (displayedEpisodes.size() > 1) {
            primaryPlayBtn.update("▶  播放 " + target.name(), 0.0);
        } else {
            primaryPlayBtn.update("▶  立即播放", latest != null && !latest.isFinished() ? latest.progress() : 0.0);
        }

        if (target != null && displayedEpisodes.size() > 1) {
            int epNum = OnlineMetadataEnricher.extractEpisodeNumber(target.name());
            OnlineMetadataEnricher.EpisodeArt art = (metadata != null && epNum > 0)
                    ? metadata.resolvedEpisodeArtwork(epNum, minEpNumInLine) : null;
            String sub = target.name();
            if (art != null && !art.name().isEmpty()) sub += " · " + art.name();
            if (latest != null && latest.isInProgress()) sub += "（已看 " + Math.round(latest.progress() * 100) + "%）";
            episodeSubhead.setText(sub);
            episodeSubhead.setVisibility(View.VISIBLE);
        } else {
            episodeSubhead.setVisibility(View.GONE);
        }

        boolean watched = target != null && history.isWatched(title.id(), target);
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

    private void applyMetadataVisuals() {
        String bg = (metadata != null && !metadata.backdropUrl().isEmpty())
                ? metadata.backdropUrl() : title.poster();
        images.loadBackdrop(backdropView, bg, title.poster(), true, null);

        if (metadata != null && !metadata.logoUrl().isEmpty()) {
            logoView.setVisibility(View.VISIBLE);
            images.loadLogo(logoView, metadata.logoUrl(), () -> {
                if (!destroyed) titleView.setVisibility(View.GONE);
            });
        } else {
            logoView.setVisibility(View.GONE);
            titleView.setVisibility(View.VISIBLE);
        }

        String score = !title.rating().isEmpty() ? title.rating()
                : (metadata != null && !metadata.rating().isEmpty() ? metadata.rating() : "");
        if (!score.isEmpty()) {
            ratingBadge.setText("★ " + score);
            ratingBadge.setVisibility(View.VISIBLE);
        } else {
            ratingBadge.setVisibility(View.GONE);
        }

        List<String> parts = new ArrayList<>();
        if (metadata != null && !metadata.year().isEmpty()) parts.add(metadata.year());
        if (metadata != null && !metadata.genres().isEmpty()) parts.add(metadata.genres());
        if (detail != null && !detail.tags().isEmpty()) parts.add(detail.tags());
        else if (!title.subtitle().isEmpty()) parts.add(title.subtitle());
        metaLine.setText(String.join("  ·  ", parts));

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

    private Catalog.Episode targetPrimaryEpisode() {
        if (displayedEpisodes.isEmpty()) return null;
        PlaybackHistory.Entry latest = history.latestForTitle(title.id());
        if (latest != null) {
            for (Catalog.Episode ep : displayedEpisodes) {
                if (ep.identity().equals(latest.episode().identity())) {
                    return ep;
                }
            }
        }
        return displayedEpisodes.get(0);
    }

    private void triggerPrimaryPlay() {
        if (detail == null) {
            loadDetail();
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

        linePickerPanel.addView(ui.text("选择播放线路（自动选线会并发测速并自动去广告）", 12f, TvUi.MUTED, false));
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
            Button b = ui.button(labels.get(i), () -> {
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

            Squircle.ClipFrame artFrame = new Squircle.ClipFrame(ui.context(), ui.dpf(11f));
            artFrame.setBackground(ui.squircleOutline(TvUi.SURFACE, 0x22FFFFFF, 1f, 11f));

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
            ring.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_BG, 2.5f, 11f));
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
                artFrame.animate().scaleX(hasFocus ? 1.06f : 1f).scaleY(hasFocus ? 1.06f : 1f)
                        .setDuration(150).setInterpolator(TvUi.EASE).start();
                artFrame.setElevation(hasFocus ? ui.dpf(12f) : 0f);
                ring.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
                tTv.animate().translationY(hasFocus ? ui.dpf(3f) : 0f).setDuration(150).start();
                sTv.animate().translationY(hasFocus ? ui.dpf(3f) : 0f).setDuration(150).start();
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

            String label = ep.name();
            if (art != null && !art.name().isEmpty()) label += " · " + art.name();
            h.titleTv.setText(label);

            List<String> subs = new ArrayList<>();
            if (art != null && art.runtimeMin() > 0) subs.add(art.runtimeMin() + " 分钟");
            if (watched) subs.add("已看完");
            else if (rec != null && rec.isInProgress()) subs.add("已看 " + Math.round(rec.progress() * 100) + "%");
            else subs.add("未看");
            h.subTv.setText(String.join(" · ", subs));

            h.unwatchedCorner.setVisibility(watched ? View.GONE : View.VISIBLE);

            h.progressHost.removeAllViews();
            if (rec != null && rec.progress() > 0.01 && !watched) {
                h.progressHost.setVisibility(View.VISIBLE);
                h.progressHost.addView(ui.progressBar(rec.progress()), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
            } else {
                h.progressHost.setVisibility(View.GONE);
            }

            boolean hasUniqueStill = art != null && !art.stillUrl().isEmpty();
            String imgUrl = hasUniqueStill ? art.stillUrl()
                    : (metadata != null && !metadata.backdropUrl().isEmpty() ? metadata.backdropUrl() : title.poster());
            Object prevTag = h.stillImage.getTag();
            boolean upgradingFromPoster = hasUniqueStill && prevTag instanceof String s
                    && !title.poster().isEmpty() && s.startsWith(title.poster() + "@");
            images.loadStillWithFallback(h.stillImage, imgUrl, title.poster(), upgradingFromPoster, null);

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

            Squircle.ClipFrame clip = new Squircle.ClipFrame(ui.context(), ui.dpf(10f));
            clip.setBackground(ui.squircleOutline(TvUi.SURFACE, TvUi.OUTLINE, 1f, 10f));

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
                        ? ui.squircle(TvUi.FOCUS_BG, 10f)
                        : ui.squircleOutline(TvUi.SURFACE, TvUi.OUTLINE, 1f, 10f));
                labelTv.setTextColor(hasFocus ? TvUi.FOCUS_INK : TvUi.INK);
                stateTv.setTextColor(hasFocus ? 0xFF424650 : TvUi.MUTED);
            });

            return new GridHolder(outer, clip, labelTv, stateTv, corner, prog);
        }

        @Override
        public void onBindViewHolder(GridHolder h, int position) {
            Catalog.Episode ep = displayedEpisodes.get(position);
            PlaybackHistory.Entry rec = history.findEpisode(title.id(), ep);
            boolean watched = history.isWatched(title.id(), ep);

            h.labelTv.setText(ep.name());
            if (watched) {
                h.stateTv.setText("已看完");
                h.stateTv.setVisibility(View.VISIBLE);
            } else if (rec != null && rec.isInProgress()) {
                h.stateTv.setText("已看 " + Math.round(rec.progress() * 100) + "%");
                h.stateTv.setVisibility(View.VISIBLE);
            } else {
                h.stateTv.setVisibility(View.GONE);
            }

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
            return displayedEpisodes.size();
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

            // 严格纯正圆容器（绝不把圆形头像压成 Squircle）
            Squircle.CircleFrame circle = new Squircle.CircleFrame(ui.context());
            circle.setBackground(ui.circle(TvUi.SURFACE, 0x2AFFFFFF, 1f));

            ImageView img = new ImageView(ui.context());
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            circle.addView(img, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            TextView initials = ui.text("", 18f, TvUi.MUTED, true);
            initials.setGravity(Gravity.CENTER);
            circle.addView(initials, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

            View ring = new View(ui.context());
            ring.setBackground(ui.circle(Color.TRANSPARENT, TvUi.FOCUS_BG, 2.5f));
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
                circle.animate().scaleX(hasFocus ? 1.09f : 1f).scaleY(hasFocus ? 1.09f : 1f)
                        .setDuration(140).setInterpolator(TvUi.EASE).start();
                circle.setElevation(hasFocus ? ui.dpf(10f) : 0f);
                ring.animate().alpha(hasFocus ? 1f : 0f).setDuration(120).start();
                name.setTextColor(hasFocus ? TvUi.INK : TvUi.INK_SOFT);
            });

            return new CastHolder(col, circle, img, initials, ring, name, role);
        }

        @Override
        public void onBindViewHolder(CastHolder h, int position) {
            OnlineMetadataEnricher.CastMember c = castItems.get(position);
            h.nameTv.setText(c.name());
            h.roleTv.setText(c.character());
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

package app.atp.player.androidtv;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 安卓电视端主入口（像素级对齐 Apple TV 线上影院外壳 ATPTVApp.swift）：
 * - 顶部悬浮通透导航栏：首页 / 电影 / 电视剧 / 动漫 / 综艺·纪录 / 短剧 | 搜索 / 收藏 / 记录，960dp 宽幅充裕排布不拥挤；
 * - 持久保活页面切换：各频道与功能页常驻视图容器内，切换绝不销毁滚动位置，聚焦顶栏不抢夺焦点；
 * - 全屏覆盖详情页与影院播放器，返回后自动局部同步继续观看与收藏状态；
 * - 智能识别倒序线路的下一集算法，兼容升序（1..26）与倒序（26..1）选集。
 */
public final class MainActivity extends Activity {
    private enum Tab {
        HOME, MOVIES, SERIES, ANIMATION, VARIETY, SHORTS, SEARCH, FAVORITES, HISTORY
    }

    private TvUi ui;
    private Catalog catalog;
    private Images images;
    private SearchIndex searchIndex;
    private PlaybackHistory history;
    private FavoritesStore favorites;
    private AdShieldPrefs adShieldPrefs;
    private OnlineMetadataEnricher enricher;
    private ExecutorService network;
    private final Handler main = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private FrameLayout mainShell;
    private FrameLayout tabHost;
    private LinearLayout topBar;
    private final Map<Tab, View> tabButtons = new LinkedHashMap<>();
    private final Map<Tab, View> tabViews = new LinkedHashMap<>();

    private OnlineHomePane homePane;
    private final Map<Catalog.Channel, ChannelPane> channelPanes = new EnumMap<>(Catalog.Channel.class);
    private SearchPane searchPane;
    private FavoritesPane favoritesPane;
    private HistoryPane historyPane;

    private DetailPane activeDetail;
    private PlayerScreen activePlayer;
    private java.lang.ref.WeakReference<View> lastFocusedBeforeDetail;
    private java.lang.ref.WeakReference<View> lastFocusedBeforeMenu;
    private long lastDetailTitleId = -1L;
    private Tab lastDetailSourceTab;
    private Tab currentTab = Tab.HOME;
    private boolean topBarHidden = false;
    private boolean activityResumed = false;
    private Runnable pendingTabPreview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FocusSound.init(this);

        ui = new TvUi(this);
        network = Executors.newFixedThreadPool(10);
        catalog = new Catalog();
        images = new Images(this);
        searchIndex = new SearchIndex(this);
        network.execute(() -> searchIndex.seedIfAbsent(EnglishSources.allArchiveTitles()));
        history = new PlaybackHistory(this);
        favorites = new FavoritesStore(this);
        adShieldPrefs = new AdShieldPrefs(this);
        enricher = new OnlineMetadataEnricher(BuildConfig.TMDB_API_KEY);
        enricher.attachDiskCache(getCacheDir());

        root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.BASE);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        mainShell = new FrameLayout(this);
        mainShell.setClipChildren(false);
        mainShell.setClipToPadding(false);

        // 内容容器横向焦点围栏：在任意频道或首页内按左/右键绝不越界跳进顶部导航栏（如历史记录/收藏），仅允许按上键进入顶栏
        tabHost = new FrameLayout(this) {
            @Override
            public View focusSearch(View focused, int direction) {
                if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
                    View next = android.view.FocusFinder.getInstance().findNextFocus(this, focused, direction);
                    return (next != null && TvUi.isDescendant(next, this)) ? next : focused;
                }
                return super.focusSearch(focused, direction);
            }
        };
        tabHost.setClipChildren(false);
        tabHost.setClipToPadding(false);
        mainShell.addView(tabHost, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        buildTopBar();
        mainShell.addView(topBar, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(52), Gravity.TOP));

        root.addView(mainShell, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        setContentView(root);

        initPanes();
        selectTab(Tab.HOME, false);

        // 首次聚焦落到首页按钮，加载完成后可直接向下进入聚光灯
        View homeBtn = tabButtons.get(Tab.HOME);
        if (homeBtn != null) homeBtn.post(homeBtn::requestFocus);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (currentTab == Tab.HOME && activeDetail == null && activePlayer == null && homePane != null) {
            homePane.ensureLoaded();
        }
        syncHomeActiveState();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        syncHomeActiveState();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        activityResumed = false;
        if (homePane != null) homePane.destroy();
        if (activePlayer != null) {
            activePlayer.close();
            activePlayer = null;
        }
        if (activeDetail != null) {
            activeDetail.destroy();
            activeDetail = null;
        }
        if (enricher != null) enricher.close();
        if (images != null) images.close();
        if (network != null) network.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (activePlayer != null && activePlayer.handleKeyEvent(event)) {
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (currentTab == Tab.HOME && activeDetail == null && activePlayer == null && homePane != null) {
                homePane.onUserInteraction();
            }
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (activeDetail != null) {
                    if (activeDetail.handleBack()) {
                        return true;
                    }
                    closeDetail();
                    return true;
                }
                if (currentTab != Tab.HOME) {
                    selectTab(Tab.HOME, false);
                    View homeBtn = tabButtons.get(Tab.HOME);
                    if (homeBtn != null) homeBtn.requestFocus();
                    return true;
                }
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && activeDetail == null && activePlayer == null) {
                View focused = getCurrentFocus();
                if (focused != null && isTopBarButton(focused)) {
                    if (focusCurrentPaneContent()) {
                        return true;
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean isTopBarButton(View v) {
        for (View b : tabButtons.values()) {
            if (b == v) return true;
        }
        return false;
    }

    private void buildTopBar() {
        topBar = ui.horizontalFocusRow();
        topBar.setPadding(ui.dp(32), ui.dp(10), ui.dp(32), ui.dp(6));
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        addNavTab(Tab.HOME, "首页");
        addNavTab(Tab.MOVIES, "电影");
        addNavTab(Tab.SERIES, "电视剧");
        addNavTab(Tab.ANIMATION, "动漫");
        addNavTab(Tab.VARIETY, "综艺·纪录");
        addNavTab(Tab.SHORTS, "短剧");

        // 弹性留白，将功能入口优雅推至右侧（对齐 Apple TV 顶栏布局）
        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        addNavIconTab(Tab.SEARCH, TvUi.NavGlyph.SEARCH, "搜索");
        addNavIconTab(Tab.FAVORITES, TvUi.NavGlyph.FAVORITES, "收藏");
        addNavIconTab(Tab.HISTORY, TvUi.NavGlyph.HISTORY, "播放记录");
    }

    private TvUi.FocusHook navTabFocusHook(Tab tab) {
        return (v, hasFocus) -> {
            if (!hasFocus) return;
            setTopBarHidden(false);
            if (currentTab == Tab.HOME && homePane != null && homePane.scrollY() > 0) {
                homePane.scrollToTop();
            }
            if (pendingTabPreview != null) main.removeCallbacks(pendingTabPreview);
            pendingTabPreview = () -> {
                if (activeDetail == null && activePlayer == null && currentTab != tab) {
                    // 仅切换背后页面，绝不从顶栏抢走遥控器焦点
                    selectTab(tab, false);
                }
            };
            main.postDelayed(pendingTabPreview, 130L);
        };
    }

    private void addNavTab(Tab tab, String label) {
        Button btn = ui.navPill(
                label,
                () -> {
                    selectTab(tab, false);
                    focusCurrentPaneContent();
                },
                navTabFocusHook(tab));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        if (tab != Tab.HOME) {
            lp.leftMargin = ui.dp(4);
        }
        topBar.addView(btn, lp);
        tabButtons.put(tab, btn);
    }

    private void addNavIconTab(Tab tab, TvUi.NavGlyph glyph, String accessibilityLabel) {
        View btn = ui.navIconPill(
                glyph,
                accessibilityLabel,
                () -> {
                    selectTab(tab, false);
                    focusCurrentPaneContent();
                },
                navTabFocusHook(tab));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(32));
        if (tab != Tab.SEARCH) {
            lp.leftMargin = ui.dp(6);
        }
        topBar.addView(btn, lp);
        tabButtons.put(tab, btn);
    }

    private void initPanes() {
        homePane = new OnlineHomePane(
                ui, catalog, images, network, history, favorites, enricher,
                this::openDetail,
                this::resumeFromHistory,
                this::openChannel,
                titles -> searchIndex.remember(titles));
        homePane.setOnScrollChanged(scrollY -> {
            if (currentTab == Tab.HOME) {
                setTopBarHidden(scrollY > ui.dp(24));
            }
        });
        homePane.setOnLoaded(() -> {
            if (searchPane != null) searchPane.refreshDiscovery();
            prewarmPrimaryChannels();
        });
        registerTabView(Tab.HOME, homePane.view(), false);

        for (Catalog.Channel ch : Catalog.Channel.values()) {
            ChannelPane cp = new ChannelPane(
                    ui, catalog, images, network, history, favorites, enricher, ch,
                    this::openDetail,
                    this::openShortDramaDetail,
                    this::openPosterContextMenu,
                    titles -> searchIndex.remember(titles));
            channelPanes.put(ch, cp);
            registerTabView(tabForChannel(ch), cp.view(), true);
        }

        searchPane = new SearchPane(
                ui, catalog, images, network, searchIndex, history, favorites, enricher,
                () -> homePane.trendingTitles(),
                this::openDetail,
                this::openShortDramaDetail,
                this::openPosterContextMenu);
        registerTabView(Tab.SEARCH, searchPane.view(), true);

        favoritesPane = new FavoritesPane(
                ui, images, favorites, enricher,
                this::openDetail,
                this::refreshAfterDataChange);
        registerTabView(Tab.FAVORITES, favoritesPane.view(), true);

        historyPane = new HistoryPane(
                ui, images, history, favorites, enricher,
                this::openDetail,
                this::resumeFromHistory,
                this::refreshAfterDataChange);
        registerTabView(Tab.HISTORY, historyPane.view(), true);
    }

    /** 首页加载完成后，后台错峰静默预热高频频道首屏（电视剧/电影/动漫/综艺）与首排海报，切 tab 零等待。 */
    private void prewarmPrimaryChannels() {
        Catalog.Channel[] order = {
                Catalog.Channel.SERIES,
                Catalog.Channel.MOVIES,
                Catalog.Channel.ANIMATION,
                Catalog.Channel.VARIETY
        };
        network.execute(() -> {
            Map<Catalog.Facet, String> empty = Collections.emptyMap();
            for (Catalog.Channel ch : order) {
                if (isFinishing() || isDestroyed()) return;
                try {
                    Catalog.Page page = catalog.browse(ch, empty, Catalog.Order.POPULAR, 1);
                    if (page != null && !page.titles().isEmpty()) {
                        searchIndex.remember(page.titles());
                        for (int i = 0; i < Math.min(6, page.titles().size()); i++) {
                            images.preloadPoster(page.titles().get(i).poster());
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void registerTabView(Tab tab, View view, boolean needsTopInset) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH);
        if (needsTopInset) {
            lp.topMargin = ui.dp(52);
        }
        view.setVisibility(View.GONE);
        tabHost.addView(view, lp);
        tabViews.put(tab, view);
    }

    private void selectTab(Tab tab, boolean focusBody) {
        currentTab = tab;
        for (Map.Entry<Tab, View> e : tabButtons.entrySet()) {
            e.getValue().setSelected(e.getKey() == tab);
        }
        for (Map.Entry<Tab, View> e : tabViews.entrySet()) {
            e.getValue().setVisibility(e.getKey() == tab ? View.VISIBLE : View.GONE);
        }
        // 首页采用透明悬浮顶栏（背景由聚光灯顶部渐变承接），其它页面使用纯黑顶栏
        topBar.setBackgroundColor(tab == Tab.HOME ? Color.TRANSPARENT : TvUi.BASE);
        setTopBarHidden(tab == Tab.HOME && homePane != null && homePane.scrollY() > ui.dp(24));

        switch (tab) {
            case HOME -> homePane.ensureLoaded();
            case MOVIES -> channelPanes.get(Catalog.Channel.MOVIES).ensureLoaded();
            case SERIES -> channelPanes.get(Catalog.Channel.SERIES).ensureLoaded();
            case ANIMATION -> channelPanes.get(Catalog.Channel.ANIMATION).ensureLoaded();
            case VARIETY -> channelPanes.get(Catalog.Channel.VARIETY).ensureLoaded();
            case SHORTS -> channelPanes.get(Catalog.Channel.SHORTS).ensureLoaded();
            case SEARCH -> searchPane.refreshDiscovery();
            case FAVORITES -> favoritesPane.refresh();
            case HISTORY -> {
                historyPane.refresh();
                historyPane.resetScroll();
            }
        }
        if (focusBody) {
            focusCurrentPaneContent();
        }
        syncHomeActiveState();
    }

    private void syncHomeActiveState() {
        if (homePane != null) {
            homePane.setActiveOnScreen(activityResumed && currentTab == Tab.HOME
                    && activeDetail == null && activePlayer == null);
        }
    }

    private void setTopBarHidden(boolean hide) {
        if (topBarHidden == hide) return;
        topBarHidden = hide;
        topBar.animate()
                .alpha(hide ? 0f : 1f)
                .translationY(hide ? -ui.dpf(52f) : 0f)
                .setDuration(180)
                .setInterpolator(TvUi.EASE)
                .start();
    }

    private boolean focusCurrentPaneContent() {
        return switch (currentTab) {
            case HOME -> homePane.focusContent();
            case MOVIES -> channelPanes.get(Catalog.Channel.MOVIES).focusContent();
            case SERIES -> channelPanes.get(Catalog.Channel.SERIES).focusContent();
            case ANIMATION -> channelPanes.get(Catalog.Channel.ANIMATION).focusContent();
            case VARIETY -> channelPanes.get(Catalog.Channel.VARIETY).focusContent();
            case SHORTS -> channelPanes.get(Catalog.Channel.SHORTS).focusContent();
            case SEARCH -> searchPane.focusContent();
            case FAVORITES -> favoritesPane.focusContent();
            case HISTORY -> historyPane.focusContent();
        };
    }

    private void openChannel(Catalog.Channel ch) {
        Tab t = tabForChannel(ch);
        selectTab(t, true);
    }

    private static Tab tabForChannel(Catalog.Channel ch) {
        return switch (ch) {
            case MOVIES -> Tab.MOVIES;
            case SERIES -> Tab.SERIES;
            case ANIMATION -> Tab.ANIMATION;
            case VARIETY -> Tab.VARIETY;
            case SHORTS -> Tab.SHORTS;
        };
    }

    private void openPosterContextMenu(Catalog.Title title) {
        View cur = getCurrentFocus();
        lastFocusedBeforeMenu = (cur != null && isDescendantOf(cur, mainShell))
                ? new java.lang.ref.WeakReference<>(cur) : null;
        boolean favNow = favorites.isFavorited(title.id());
        ui.actionMenuDialog(title.name(), List.of(
                new TvUi.DialogAction("查看详情", false, () -> openDetail(title)),
                new TvUi.DialogAction(favNow ? "取消收藏" : "加入收藏", favNow, () -> {
                    favorites.toggle(title, title.subtitle());
                    refreshAfterDataChange();
                })
        ));
    }

    private static boolean isDescendantOf(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        android.view.ViewParent p = view.getParent();
        while (p != null) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return view == ancestor;
    }

    private boolean focusTitleInCurrentPane(long titleId) {
        if (titleId < 0) return false;
        return switch (currentTab) {
            case MOVIES -> channelPanes.get(Catalog.Channel.MOVIES).focusTitle(titleId);
            case SERIES -> channelPanes.get(Catalog.Channel.SERIES).focusTitle(titleId);
            case ANIMATION -> channelPanes.get(Catalog.Channel.ANIMATION).focusTitle(titleId);
            case VARIETY -> channelPanes.get(Catalog.Channel.VARIETY).focusTitle(titleId);
            case SHORTS -> channelPanes.get(Catalog.Channel.SHORTS).focusTitle(titleId);
            case SEARCH -> searchPane.focusTitle(titleId);
            case FAVORITES -> favoritesPane.focusTitle(titleId);
            case HISTORY -> historyPane.focusTitle(titleId);
            case HOME -> false;
        };
    }

    private void refreshAfterDataChange() {
        homePane.refreshDynamicRails();
        for (ChannelPane cp : channelPanes.values()) cp.refreshBadges();
        favoritesPane.refresh();
        historyPane.refresh();
        searchPane.refreshDiscovery();
    }

    // ==================== 详情页与播放器导航 ====================

    private void openDetail(Catalog.Title title) {
        openDetailInternal(title.id(), title, Collections.emptyList(), catalog.isShortDrama(title.id()));
    }

    private void openShortDramaDetail(long returnFocusCardId, Catalog.Title initialSeason,
                                      List<Catalog.Title> knownSeasons) {
        openDetailInternal(returnFocusCardId, initialSeason, knownSeasons, true);
    }

    private void openDetailInternal(long returnFocusCardId, Catalog.Title title,
                                    List<Catalog.Title> knownSeasons, boolean isShortDramaHint) {
        if (activeDetail != null) {
            root.removeView(activeDetail.view());
            activeDetail.destroy();
            activeDetail = null;
        } else {
            View cur = getCurrentFocus();
            if (cur != null && isDescendantOf(cur, mainShell)) {
                lastFocusedBeforeDetail = new java.lang.ref.WeakReference<>(cur);
            } else if (lastFocusedBeforeMenu != null) {
                lastFocusedBeforeDetail = lastFocusedBeforeMenu;
            }
            lastFocusedBeforeMenu = null;
            lastDetailTitleId = returnFocusCardId;
            lastDetailSourceTab = currentTab;
        }
        mainShell.setVisibility(View.INVISIBLE);

        activeDetail = new DetailPane(
                ui, catalog, images, network, history, favorites, enricher, title,
                knownSeasons, isShortDramaHint,
                this::openPlayer,
                () -> closeDetail(true),
                actorName -> {
                    closeDetail(false);
                    selectTab(Tab.SEARCH, false);
                    searchPane.runExternalQuery(actorName);
                },
                this::refreshAfterDataChange);
        root.addView(activeDetail.view(), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        syncHomeActiveState();
    }

    private void closeDetail() {
        closeDetail(true);
    }

    private void closeDetail(boolean restoreFocus) {
        if (activeDetail == null) return;
        root.removeView(activeDetail.view());
        activeDetail.destroy();
        activeDetail = null;
        mainShell.setVisibility(View.VISIBLE);
        refreshAfterDataChange();
        syncHomeActiveState();
        if (restoreFocus && lastDetailSourceTab == currentTab) {
            View saved = lastFocusedBeforeDetail != null ? lastFocusedBeforeDetail.get() : null;
            long targetTitleId = lastDetailTitleId;
            View activeTabView = tabViews.get(currentTab);
            mainShell.post(() -> {
                if (activeDetail != null || activePlayer != null) return;
                if (saved != null && saved.isAttachedToWindow() && saved.isShown()
                        && saved.isFocusable() && isDescendantOf(saved, activeTabView)) {
                    // 海报卡片可能被刷新或重排过，仅当仍对应原片目时直接复原，否则按 ID 精确定位
                    boolean stillSameItem = !(saved instanceof PosterCardView card)
                            || card.boundTitleId() == targetTitleId;
                    if (stillSameItem && saved.requestFocus()) {
                        return;
                    }
                }
                focusTitleInCurrentPane(targetTitleId);
            });
        }
        lastFocusedBeforeDetail = null;
        lastDetailTitleId = -1L;
        lastDetailSourceTab = null;
    }

    /** 历史记录里的分集可能来自旧线路（如已屏蔽的国语配音源）：按集号映射到当前线路的同一集，绝不再播旧地址。 */
    private static Catalog.Episode remapToCurrentLine(Catalog.Detail detail, Catalog.Episode requested, int manualLineIndex) {
        if (detail.lines().isEmpty() || !detail.candidates(requested, manualLineIndex).isEmpty()) return requested;
        int wantNum = OnlineMetadataEnricher.extractEpisodeNumber(requested.name());
        if (wantNum <= 0) return requested;
        for (Catalog.Line l : detail.lines()) {
            for (Catalog.Episode e : l.episodes()) {
                if (OnlineMetadataEnricher.extractEpisodeNumber(e.name()) == wantNum) return e;
            }
        }
        return requested;
    }

    private void resumeFromHistory(PlaybackHistory.Entry entry) {
        // 先打开详情页让用户有返回上下文，同时直接拉取详情并起播上次进度
        openDetail(entry.title());
        network.execute(() -> {
            try {
                Catalog.Detail d = (entry.title().sourceRef() != null && !entry.title().sourceRef().isEmpty())
                        ? EnglishSources.loadDetail(entry.title())
                        : catalog.detail(entry.title());
                main.post(() -> {
                    if (activeDetail == null || activeDetail.title().id() != entry.title().id()) return;
                    Catalog.Episode ep = entry.episode();
                    openPlayer(entry.title(), d, ep, -1);
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void openPlayer(Catalog.Title title, Catalog.Detail detail, Catalog.Episode requested, int manualLineIndex) {
        final Catalog.Episode episode = remapToCurrentLine(detail, requested, manualLineIndex);
        if (activePlayer != null) {
            root.removeView(activePlayer.view());
            activePlayer.close();
            activePlayer = null;
        }
        List<Catalog.Candidate> candidates = detail.candidates(episode, manualLineIndex);
        if (candidates.isEmpty() && !detail.lines().isEmpty()) {
            candidates = new ArrayList<>();
            candidates.add(new Catalog.Candidate(detail.lines().get(0).name(), episode));
        }
        PlaybackHistory.Entry saved = history.findEpisode(title.id(), episode);
        long resumeMs = (saved != null && !saved.isFinished()) ? saved.position() : 0L;
        Catalog.Episode nextEp = findNextEpisode(detail, episode, manualLineIndex);

        if (activeDetail != null) activeDetail.view().setVisibility(View.INVISIBLE);

        Runnable nextAction = nextEp != null
                ? () -> openPlayer(title, detail, nextEp, manualLineIndex)
                : null;

        String seasonLabel = (activeDetail != null && activeDetail.title().id() == title.id())
                ? activeDetail.resolvedSeasonLabel() : "";
        if (seasonLabel.isEmpty()) {
            seasonLabel = DetailPane.resolveSeasonBadgeText(title.name(), enricher.peekCache(title.id()));
        }
        activePlayer = new PlayerScreen(
                this, ui, catalog, network, adShieldPrefs,
                title, seasonLabel, episode, nextEp, candidates, manualLineIndex < 0, resumeMs,
                (pos, dur) -> history.save(title, episode, pos, dur),
                nextAction,
                this::closePlayer);
        root.addView(activePlayer.view(), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        syncHomeActiveState();
    }

    private void closePlayer() {
        if (activePlayer == null) return;
        View v = activePlayer.view();
        activePlayer = null;
        root.removeView(v);
        if (activeDetail != null) {
            activeDetail.view().setVisibility(View.VISIBLE);
            activeDetail.refreshPlaybackState();
            activeDetail.focusPrimary();
        }
        refreshAfterDataChange();
        syncHomeActiveState();
    }

    /**
     * 智能查找下一集（对齐 Apple TV OnlinePlaybackRoute.nextEpisode）：
     * 自动识别选集升序（1..26）与倒序（26..1），绝不在倒序线路上反着播上一集。
     */
    static Catalog.Episode findNextEpisode(Catalog.Detail detail, Catalog.Episode current, int manualLineIndex) {
        if (detail == null || detail.lines().isEmpty() || current == null) return null;

        // 优先定位包含当前集的那条线路
        List<Catalog.Episode> eps = null;
        int curIdx = -1;
        if (manualLineIndex >= 0 && manualLineIndex < detail.lines().size()) {
            eps = detail.lines().get(manualLineIndex).episodes();
            curIdx = indexOfEpisode(eps, current);
        }
        if (curIdx < 0) {
            for (Catalog.Line l : detail.lines()) {
                int idx = indexOfEpisode(l.episodes(), current);
                if (idx >= 0) {
                    eps = l.episodes();
                    curIdx = idx;
                    break;
                }
            }
        }
        if (eps == null || curIdx < 0 || eps.size() <= 1) return null;

        int firstNum = OnlineMetadataEnricher.extractEpisodeNumber(eps.get(0).name());
        int lastNum = OnlineMetadataEnricher.extractEpisodeNumber(eps.get(eps.size() - 1).name());
        boolean descending = firstNum > 0 && lastNum > 0 && firstNum > lastNum;

        int nextIdx = descending ? (curIdx - 1) : (curIdx + 1);
        if (nextIdx >= 0 && nextIdx < eps.size()) {
            return eps.get(nextIdx);
        }
        return null;
    }

    private static int indexOfEpisode(List<Catalog.Episode> eps, Catalog.Episode target) {
        String id = target.identity();
        for (int i = 0; i < eps.size(); i++) {
            if (eps.get(i).address().equals(target.address()) || eps.get(i).identity().equals(id)) {
                return i;
            }
        }
        return -1;
    }
}

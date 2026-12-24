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
    private final Map<Tab, Button> tabButtons = new LinkedHashMap<>();
    private final Map<Tab, View> tabViews = new LinkedHashMap<>();

    private OnlineHomePane homePane;
    private final Map<Catalog.Channel, ChannelPane> channelPanes = new EnumMap<>(Catalog.Channel.class);
    private SearchPane searchPane;
    private FavoritesPane favoritesPane;
    private HistoryPane historyPane;

    private DetailPane activeDetail;
    private PlayerScreen activePlayer;
    private Tab currentTab = Tab.HOME;
    private boolean topBarHidden = false;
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

        root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.BASE);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        mainShell = new FrameLayout(this);
        mainShell.setClipChildren(false);
        mainShell.setClipToPadding(false);

        tabHost = new FrameLayout(this);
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
        Button homeBtn = tabButtons.get(Tab.HOME);
        if (homeBtn != null) homeBtn.post(homeBtn::requestFocus);
    }

    @Override
    protected void onDestroy() {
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
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (activeDetail != null) {
                    closeDetail();
                    return true;
                }
                if (currentTab != Tab.HOME) {
                    selectTab(Tab.HOME, false);
                    Button homeBtn = tabButtons.get(Tab.HOME);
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
        for (Button b : tabButtons.values()) {
            if (b == v) return true;
        }
        return false;
    }

    private void buildTopBar() {
        topBar = ui.row();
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

        addNavTab(Tab.SEARCH, "⌕ 搜索");
        addNavTab(Tab.FAVORITES, "★ 收藏");
        addNavTab(Tab.HISTORY, "◷ 记录");
    }

    private void addNavTab(Tab tab, String label) {
        Button btn = ui.navPill(
                label,
                () -> {
                    selectTab(tab, false);
                    focusCurrentPaneContent();
                },
                (v, hasFocus) -> {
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
                });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        if (tab != Tab.HOME && tab != Tab.SEARCH) {
            lp.leftMargin = ui.dp(4);
        } else if (tab == Tab.SEARCH) {
            lp.leftMargin = 0;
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
        registerTabView(Tab.HOME, homePane.view(), false);

        for (Catalog.Channel ch : Catalog.Channel.values()) {
            ChannelPane cp = new ChannelPane(
                    ui, catalog, images, network, favorites, ch,
                    this::openDetail,
                    this::openPosterContextMenu,
                    titles -> searchIndex.remember(titles));
            channelPanes.put(ch, cp);
            registerTabView(tabForChannel(ch), cp.view(), true);
        }

        searchPane = new SearchPane(
                ui, catalog, images, network, searchIndex, favorites,
                () -> homePane.trendingTitles(),
                this::openDetail,
                this::openPosterContextMenu);
        registerTabView(Tab.SEARCH, searchPane.view(), true);

        favoritesPane = new FavoritesPane(
                ui, images, favorites,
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
        for (Map.Entry<Tab, Button> e : tabButtons.entrySet()) {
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
            case HISTORY -> historyPane.refresh();
        }
        if (focusBody) {
            focusCurrentPaneContent();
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
        boolean favNow = favorites.isFavorited(title.id());
        ui.actionMenuDialog(title.name(), List.of(
                new TvUi.DialogAction("查看详情", false, () -> openDetail(title)),
                new TvUi.DialogAction(favNow ? "取消收藏" : "加入收藏", favNow, () -> {
                    favorites.toggle(title, title.subtitle());
                    refreshAfterDataChange();
                })
        ));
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
        if (activeDetail != null) {
            root.removeView(activeDetail.view());
            activeDetail.destroy();
            activeDetail = null;
        }
        mainShell.setVisibility(View.INVISIBLE);

        activeDetail = new DetailPane(
                ui, catalog, images, network, history, favorites, enricher, title,
                this::openPlayer,
                this::closeDetail,
                actorName -> {
                    closeDetail();
                    selectTab(Tab.SEARCH, false);
                    searchPane.runExternalQuery(actorName);
                },
                this::refreshAfterDataChange);
        root.addView(activeDetail.view(), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
    }

    private void closeDetail() {
        if (activeDetail == null) return;
        root.removeView(activeDetail.view());
        activeDetail.destroy();
        activeDetail = null;
        mainShell.setVisibility(View.VISIBLE);
        refreshAfterDataChange();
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

        activePlayer = new PlayerScreen(
                this, ui, catalog, network, adShieldPrefs,
                title, episode, nextEp, candidates, manualLineIndex < 0, resumeMs,
                (pos, dur) -> history.save(title, episode, pos, dur),
                nextAction,
                this::closePlayer);
        root.addView(activePlayer.view(), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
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

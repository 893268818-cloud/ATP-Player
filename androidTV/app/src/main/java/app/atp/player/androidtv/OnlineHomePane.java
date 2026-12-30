package app.atp.player.androidtv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * 线上影院首页（像素级对齐 Apple TV OnlineHomeView）：
 * 1. 全幅无界全景聚光灯（362dp 充裕纵深 + 顶部优先裁切 Fanart + 多段融合暗幕 + ClearLogo + 3 张紧凑 PickCards，绝不裁切文字或焦点放大）；
 * 2. 渐隐横向 RecyclerView 片单（继续观看 16:9 卡片 + 我的收藏 + 4 路热门频道片单）；
 * 3. 非破坏性局部刷新：返回首页仅原地更新“继续观看”与“我的收藏”适配器及徽标，绝不清空页面丢失滚动位置和焦点。
 */
final class OnlineHomePane {
    private static final int SPOTLIGHT_COUNT = 3;
    private static final int SPOTLIGHT_CANDIDATES_PER_SHELF = 12;
    private static final long AUTO_ROTATE_INTERVAL_MS = 10_000L;
    private static final long REFRESH_INTERVAL_MS = 30L * 60L * 1000L;
    private static final String PREFS_NAME = "atp_home_prefs";
    private static final String KEY_SPOTLIGHT_ROUND = "spotlight_round";
    private static final String KEY_MATURE_IDS = "mature_ids";
    private static final String[] MATURE_GENRE_KEYWORDS = {
            "恐怖", "惊悚", "血腥", "灵异", "horror", "thriller"
    };
    private static final String[] MATURE_TITLE_KEYWORDS = {
            "恐怖", "惊悚", "血腥", "灵异", "丧尸", "恶魔", "诅咒", "鬼屋", "惊魂", "虐杀"
    };

    private final TvUi ui;
    private final SharedPreferences homePrefs;
    private final Catalog catalog;
    private final Images images;
    private final ExecutorService network;
    private final PlaybackHistory history;
    private final FavoritesStore favorites;
    private final OnlineMetadataEnricher enricher;
    private final Consumer<Catalog.Title> onOpenDetail;
    private final Consumer<PlaybackHistory.Entry> onResume;
    private final Consumer<Catalog.Channel> onOpenChannel;
    private final Consumer<List<Catalog.Title>> onIndexTitles;
    private Consumer<Integer> onScrollChanged;
    private Runnable onLoadedCallback;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final FrameLayout container;
    private final ScrollView scrollView;
    private final LinearLayout root;
    private final TvUi.SkeletonOverlay skeletonOverlay;
    private final LinearLayout skeletonContent;

    // 聚光灯区
    private final FrameLayout heroWrap;
    private final ImageView heroBackdrop;
    private final ImageView heroLogo;
    private final TextView heroSeasonBadge;
    private final LinearLayout heroTitleLockup;
    private final TextView heroTextSeasonBadge;
    private final TextView heroTitle;
    private final TextView heroRating;
    private final TextView heroMeta;
    private final TextView heroSynopsis;
    private final Button heroDetailBtn;
    private final Button heroFavBtn;
    private final LinearLayout pickRow;
    private final List<PickCard> pickCards = new ArrayList<>();

    // 加载与错误态
    private final LinearLayout stateBox;
    private final TextView stateText;
    private final Button retryBtn;

    // 动态片单区（支持原地刷新不丢焦点）
    private final LinearLayout railsHost;
    private final LinearLayout continueSection;
    private final ContinueAdapter continueAdapter;
    private final List<PlaybackHistory.Entry> continueItems = new ArrayList<>();

    private final LinearLayout favSection;
    private final PosterRailAdapter favAdapter;
    private final List<Catalog.Title> favItems = new ArrayList<>();

    private final LinearLayout shelvesHost;
    private final List<PosterRailAdapter> shelfAdapters = new ArrayList<>();

    private List<Catalog.HomeShelf> shelves = new ArrayList<>();
    private final List<Catalog.Title> spotlightPicks = new ArrayList<>();
    private final Map<Long, OnlineMetadataEnricher.Metadata> metaById = new HashMap<>();
    private final Set<Long> matureIds = new LinkedHashSet<>();
    private int spotlightRound = 0;
    private int activePickIndex = 0;
    private int matureReplaceCount = 0;
    private long lastBackdropTitleId = -1L;
    private long lastLoadedAtMs = 0L;
    private boolean loading = false;
    private boolean loaded = false;
    private boolean activeOnScreen = false;
    private boolean userSelectedPick = false;
    private Runnable pendingPickSwitch;
    private final Runnable autoRotateTask = this::onAutoRotateTick;

    OnlineHomePane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
                   PlaybackHistory history, FavoritesStore favorites,
                   OnlineMetadataEnricher enricher,
                   Consumer<Catalog.Title> onOpenDetail,
                   Consumer<PlaybackHistory.Entry> onResume,
                   Consumer<Catalog.Channel> onOpenChannel,
                   Consumer<List<Catalog.Title>> onIndexTitles) {
        this.ui = ui;
        this.homePrefs = ui.context().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadHomePrefs();
        this.catalog = catalog;
        this.images = images;
        this.network = network;
        this.history = history;
        this.favorites = favorites;
        this.enricher = enricher;
        this.onOpenDetail = onOpenDetail;
        this.onResume = onResume;
        this.onOpenChannel = onOpenChannel;
        this.onIndexTitles = onIndexTitles;

        container = new FrameLayout(ui.context());
        container.setBackgroundColor(TvUi.BASE);
        container.setClipChildren(false);
        container.setClipToPadding(false);

        scrollView = new ScrollView(ui.context());
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scrollView.setBackgroundColor(TvUi.BASE);
        scrollView.setClipChildren(false);
        scrollView.setClipToPadding(false);
        scrollView.setVisibility(View.INVISIBLE);
        scrollView.setAlpha(0f);
        scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (scrollY > ui.dp(24)) {
                cancelAutoRotate();
            } else {
                scheduleAutoRotateIfEligible();
            }
            if (onScrollChanged != null) onScrollChanged.accept(scrollY);
        });

        root = ui.column();
        root.setPadding(0, 0, 0, ui.dp(32));

        // 1) 无界全幅全景聚光灯（344dp：充分容纳大号 ClearLogo 与 3 张推荐卡，同时首屏 540dp 完整露出继续观看）
        int heroHeight = ui.dp(344);
        heroWrap = new FrameLayout(ui.context());
        heroWrap.setClipChildren(false);
        heroWrap.setClipToPadding(false);
        heroWrap.setVisibility(View.GONE);

        // 背景图层放在独立裁切盒内，防止焦点卡片放大被裁切同时确保背景图不外溢
        FrameLayout artLayer = new FrameLayout(ui.context());
        heroBackdrop = new ImageView(ui.context());
        heroBackdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artLayer.addView(heroBackdrop, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 顶部柔和过渡（衬托悬浮导航栏）
        View topScrim = new View(ui.context());
        topScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xC808090A, 0x5508090A, 0x0008090A}));
        artLayer.addView(topScrim, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(74), Gravity.TOP));

        // 左侧宽幅可读渐变（保留右侧明亮全景视野，同时避免亮白剧照冲掉左侧简介文字）
        View leftScrim = new View(ui.context());
        leftScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF008090A, 0xDA08090A, 0x9C08090A, 0x3808090A, 0x0008090A}));
        artLayer.addView(leftScrim, new FrameLayout.LayoutParams(ui.dp(660), TvUi.MATCH, Gravity.START));

        // 底部平滑融底（与 #08090A 无缝衔接）
        View bottomScrim = new View(ui.context());
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0008090A, 0x5208090A, 0xDB08090A, TvUi.BASE}));
        artLayer.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(178), Gravity.BOTTOM));

        heroWrap.addView(artLayer, new FrameLayout.LayoutParams(TvUi.MATCH, heroHeight));

        // 前景内容：左侧影片信息 + 底部 3 张 PickCard
        LinearLayout heroForeground = ui.column();
        heroForeground.setPadding(ui.dp(36), ui.dp(52), ui.dp(36), ui.dp(8));

        LinearLayout infoCol = ui.column();
        FrameLayout logoSlot = new FrameLayout(ui.context());
        LinearLayout logoLockup = ui.row();
        logoLockup.setGravity(Gravity.START | Gravity.BOTTOM);
        heroLogo = new ImageView(ui.context());
        heroLogo.setScaleType(ImageView.ScaleType.FIT_XY);
        heroLogo.setVisibility(View.GONE);
        logoLockup.addView(heroLogo, new LinearLayout.LayoutParams(ui.dp(380), ui.dp(80)));

        heroSeasonBadge = ui.seasonBadge("", 13f);
        LinearLayout.LayoutParams hsbLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        hsbLp.leftMargin = ui.dp(10);
        hsbLp.bottomMargin = ui.dp(5);
        logoLockup.addView(heroSeasonBadge, hsbLp);

        logoSlot.addView(logoLockup, new FrameLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP, Gravity.START | Gravity.BOTTOM));

        heroTitleLockup = ui.row();
        heroTitleLockup.setGravity(Gravity.START | Gravity.BOTTOM);
        heroTitle = ui.text("", 28f, TvUi.INK, true);
        heroTitle.setMaxLines(2);
        heroTitle.setMaxWidth(ui.dp(390));
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        heroTitle.setShadowLayer(ui.dpf(8f), 0f, ui.dpf(2f), 0xBB000000);
        heroTitleLockup.addView(heroTitle, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));

        heroTextSeasonBadge = ui.seasonBadge("", 12f);
        LinearLayout.LayoutParams htsbLp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        htsbLp.leftMargin = ui.dp(10);
        htsbLp.bottomMargin = ui.dp(4);
        heroTitleLockup.addView(heroTextSeasonBadge, htsbLp);

        logoSlot.addView(heroTitleLockup, new FrameLayout.LayoutParams(ui.dp(490), TvUi.WRAP, Gravity.START | Gravity.BOTTOM));
        infoCol.addView(logoSlot, new LinearLayout.LayoutParams(ui.dp(490), ui.dp(82)));

        ui.gap(infoCol, 6);

        LinearLayout metaRow = ui.row();
        heroRating = ui.text("", 11f, TvUi.GOLD, true);
        heroRating.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
        heroRating.setBackground(ui.squircle(TvUi.BADGE_BG, TvUi.RADIUS_BADGE));
        heroRating.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        rlp.rightMargin = ui.dp(8);
        metaRow.addView(heroRating, rlp);

        heroMeta = ui.text("", 12f, 0xD2F6F7F9, true);
        heroMeta.setSingleLine(true);
        heroMeta.setEllipsize(TextUtils.TruncateAt.END);
        heroMeta.setShadowLayer(ui.dpf(6f), 0f, ui.dpf(1f), 0xCC000000);
        metaRow.addView(heroMeta, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        infoCol.addView(metaRow, new LinearLayout.LayoutParams(ui.dp(460), TvUi.WRAP));

        ui.gap(infoCol, 7);

        heroSynopsis = ui.text("", 12.5f, 0xD6E9ECF4, false);
        heroSynopsis.setMaxLines(2);
        heroSynopsis.setEllipsize(TextUtils.TruncateAt.END);
        heroSynopsis.setLineSpacing(ui.dp(3), 1.15f);
        heroSynopsis.setShadowLayer(ui.dpf(6f), 0f, ui.dpf(1f), 0xCC000000);
        infoCol.addView(heroSynopsis, new LinearLayout.LayoutParams(ui.dp(450), TvUi.WRAP));

        ui.gap(infoCol, 10);

        LinearLayout ctaRow = ui.horizontalFocusRow();
        heroDetailBtn = ui.primaryPill("▶  查看详情", () -> {
            Catalog.Title cur = currentSpotlightTitle();
            if (cur != null) onOpenDetail.accept(cur);
        });
        View.OnFocusChangeListener origDetailFocus = heroDetailBtn.getOnFocusChangeListener();
        heroDetailBtn.setOnFocusChangeListener((v, hasFocus) -> {
            if (origDetailFocus != null) origDetailFocus.onFocusChange(v, hasFocus);
            if (hasFocus && scrollView.getScrollY() > 0) scrollView.smoothScrollTo(0, 0);
        });
        ctaRow.addView(heroDetailBtn);
        ui.hgap(ctaRow, 10);

        heroFavBtn = ui.button("☆  收藏", () -> {
            Catalog.Title cur = currentSpotlightTitle();
            if (cur == null) return;
            favorites.toggle(cur, cur.subtitle());
            updateHeroFavButton(cur);
            refreshDynamicRails();
        });
        View.OnFocusChangeListener origFavFocus = heroFavBtn.getOnFocusChangeListener();
        heroFavBtn.setOnFocusChangeListener((v, hasFocus) -> {
            if (origFavFocus != null) origFavFocus.onFocusChange(v, hasFocus);
            if (hasFocus && scrollView.getScrollY() > 0) scrollView.smoothScrollTo(0, 0);
        });
        heroFavBtn.setMinHeight(ui.dp(40));
        heroFavBtn.setMinimumHeight(ui.dp(40));
        ctaRow.addView(heroFavBtn);
        infoCol.addView(ctaRow, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));

        heroForeground.addView(infoCol, new LinearLayout.LayoutParams(TvUi.MATCH, 0, 1f));

        ui.gap(heroForeground, 10);

        // 底部 3 张精选切换卡（横向锁边界，到第 3 张再按右原地止步，绝不飞向历史记录）
        pickRow = ui.horizontalFocusRow();
        heroForeground.addView(pickRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        heroWrap.addView(heroForeground, new FrameLayout.LayoutParams(TvUi.MATCH, heroHeight));
        root.addView(heroWrap, new LinearLayout.LayoutParams(TvUi.MATCH, heroHeight));

        // 2) 错误态居中面板（仅加载失败时显示）
        stateBox = ui.column();
        stateBox.setGravity(Gravity.CENTER);
        stateBox.setPadding(ui.dp(32), ui.dp(48), ui.dp(32), ui.dp(48));
        stateBox.setVisibility(View.GONE);
        stateText = ui.text("首页内容加载失败，请检查网络后重试。", 15f, TvUi.MUTED, false);
        stateText.setGravity(Gravity.CENTER);
        stateBox.addView(stateText);
        ui.gap(stateBox, 14);
        retryBtn = ui.primaryPill("重新加载", () -> load(false));
        stateBox.addView(retryBtn, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));

        // 3) 渐隐横向片单容器
        railsHost = ui.column();
        railsHost.setPadding(0, ui.dp(4), 0, 0);

        // 继续观看（16:9 横向片单）
        continueSection = ui.column();
        continueSection.setVisibility(View.GONE);
        LinearLayout contHead = ui.row();
        contHead.setPadding(ui.dp(36), 0, ui.dp(36), 0);
        ui.sectionHeading(contHead, "继续观看", null);
        continueSection.addView(contHead);
        ui.gap(continueSection, 2);
        continueAdapter = new ContinueAdapter();
        continueSection.addView(buildEdgeRail(continueAdapter, ui.dp(14)), new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(continueSection, 14);
        railsHost.addView(continueSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 我的收藏（2:3 海报横向片单）
        favSection = ui.column();
        favSection.setVisibility(View.GONE);
        LinearLayout favHead = ui.row();
        favHead.setPadding(ui.dp(36), 0, ui.dp(36), 0);
        ui.sectionHeading(favHead, "我的收藏", null);
        favSection.addView(favHead);
        ui.gap(favSection, 6);
        favAdapter = new PosterRailAdapter(favItems);
        favSection.addView(buildEdgeRail(favAdapter, ui.dp(14)), new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(favSection, 18);
        railsHost.addView(favSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 4 路热门频道片单
        shelvesHost = ui.column();
        railsHost.addView(shelvesHost, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        root.addView(railsHost, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        scrollView.addView(root, new ViewGroup.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        container.addView(scrollView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        // 4) 全页骨架屏（首次原子加载完成前覆盖整页，绝不露出半成品或二次跳变）
        skeletonOverlay = ui.new SkeletonOverlay();
        skeletonContent = buildHomeSkeleton();
        skeletonOverlay.addView(skeletonContent, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        skeletonOverlay.startShimmer(skeletonContent);
        container.addView(skeletonOverlay, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        container.addView(stateBox, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP, Gravity.CENTER));
    }

    private LinearLayout buildHomeSkeleton() {
        LinearLayout col = ui.column();
        col.setPadding(ui.dp(36), ui.dp(72), ui.dp(36), ui.dp(24));

        col.addView(ui.skeletonBlock(TvUi.RADIUS_CARD), new LinearLayout.LayoutParams(ui.dp(270), ui.dp(62)));
        ui.gap(col, 12);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(210), ui.dp(18)));
        ui.gap(col, 10);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(420), ui.dp(14)));
        ui.gap(col, 8);
        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(320), ui.dp(14)));
        ui.gap(col, 14);

        LinearLayout btnRow = ui.row();
        btnRow.addView(ui.skeletonBlock(TvUi.RADIUS_BUTTON), new LinearLayout.LayoutParams(ui.dp(126), ui.dp(40)));
        ui.hgap(btnRow, 10);
        btnRow.addView(ui.skeletonBlock(TvUi.RADIUS_BUTTON), new LinearLayout.LayoutParams(ui.dp(96), ui.dp(40)));
        col.addView(btnRow, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        ui.gap(col, 16);

        LinearLayout picks = ui.row();
        for (int i = 0; i < 3; i++) {
            if (i > 0) ui.hgap(picks, 12);
            picks.addView(ui.skeletonBlock(TvUi.RADIUS_CARD), new LinearLayout.LayoutParams(ui.dp(218), ui.dp(50)));
        }
        col.addView(picks, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        ui.gap(col, 24);

        col.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(116), ui.dp(20)));
        ui.gap(col, 12);

        LinearLayout cards = ui.row();
        for (int i = 0; i < 4; i++) {
            if (i > 0) ui.hgap(cards, 14);
            cards.addView(ui.skeletonBlock(TvUi.RADIUS_CARD), new LinearLayout.LayoutParams(ui.dp(208), ui.dp(117)));
        }
        col.addView(cards, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        return col;
    }

    View view() {
        return container;
    }

    void setOnScrollChanged(Consumer<Integer> listener) {
        this.onScrollChanged = listener;
    }

    void setOnLoaded(Runnable listener) {
        this.onLoadedCallback = listener;
    }

    int scrollY() {
        return scrollView.getScrollY();
    }

    void scrollToTop() {
        scrollView.smoothScrollTo(0, 0);
    }

    /** 提供当前热门影片列表给搜索页“热门发现”复用。 */
    List<Catalog.Title> trendingTitles() {
        Set<Long> seen = new LinkedHashSet<>();
        List<Catalog.Title> out = new ArrayList<>();
        for (Catalog.HomeShelf shelf : shelves) {
            for (Catalog.Title t : shelf.titles()) {
                if (seen.add(t.id())) {
                    out.add(t);
                    if (out.size() >= 16) return out;
                }
            }
        }
        return out;
    }

    void ensureLoaded() {
        refreshDynamicRails();
        if (loading) return;
        if (!loaded) {
            load(false);
        } else if (System.currentTimeMillis() - lastLoadedAtMs >= REFRESH_INTERVAL_MS
                && scrollView.getScrollY() <= ui.dp(24)) {
            load(true);
        }
    }

    /** 由 MainActivity 通知首页是否处于前台可见状态，控制自动轮播启停。 */
    void setActiveOnScreen(boolean active) {
        if (this.activeOnScreen == active) return;
        this.activeOnScreen = active;
        if (active) {
            scheduleAutoRotateIfEligible();
        } else {
            cancelAutoRotate();
        }
    }

    /** 遥控器操作时重置 10 秒轮播计时，聚焦聚光灯按钮/卡片期间不打断用户选择。 */
    void onUserInteraction() {
        cancelAutoRotate();
        scheduleAutoRotateIfEligible();
    }

    void destroy() {
        activeOnScreen = false;
        cancelAutoRotate();
        skeletonOverlay.stopShimmer();
        if (pendingPickSwitch != null) {
            main.removeCallbacks(pendingPickSwitch);
            pendingPickSwitch = null;
        }
    }

    /** 非破坏性局部刷新：返回首页或修改收藏/历史后原地同步，绝不丢滚动与焦点。 */
    void refreshDynamicRails() {
        List<PlaybackHistory.Entry> active = history.readInProgressByTitle();
        continueItems.clear();
        continueItems.addAll(active);
        continueAdapter.notifyDataSetChanged();
        continueSection.setVisibility(active.isEmpty() ? View.GONE : View.VISIBLE);

        // 仅在首页已经揭示后为新加入的继续观看条目静默补全分季剧照
        if (loaded) {
            for (int i = 0; i < Math.min(6, active.size()); i++) {
                Catalog.Title t = active.get(i).title();
                if (enricher.peekCache(t.id()) == null) {
                    enricher.enrichForHome(t, meta -> {
                        if (meta != null && !meta.backdropUrl().isEmpty()) {
                            main.post(continueAdapter::notifyDataSetChanged);
                        }
                    });
                }
            }
        }

        List<Catalog.Title> favs = favorites.titles();
        favItems.clear();
        favItems.addAll(favs);
        favAdapter.notifyDataSetChanged();
        favSection.setVisibility(favs.isEmpty() ? View.GONE : View.VISIBLE);

        for (PosterRailAdapter adapter : shelfAdapters) {
            adapter.notifyDataSetChanged();
        }

        Catalog.Title cur = currentSpotlightTitle();
        if (cur != null) {
            updateHeroFavButton(cur);
        }
    }

    boolean focusContent() {
        if (loaded && heroWrap.getVisibility() == View.VISIBLE) {
            return heroDetailBtn.requestFocus();
        }
        if (stateBox.getVisibility() == View.VISIBLE && retryBtn.getVisibility() == View.VISIBLE) {
            return retryBtn.requestFocus();
        }
        return false;
    }

    private void load(boolean isPeriodicRefresh) {
        if (loading) return;
        loading = true;
        if (!loaded) {
            stateBox.setVisibility(View.GONE);
            skeletonOverlay.setVisibility(View.VISIBLE);
            skeletonOverlay.setAlpha(1f);
            skeletonOverlay.startShimmer(skeletonContent);
        }

        final int targetRound = isPeriodicRefresh ? ((spotlightRound + 1) & 0x7FFFFFFF) : spotlightRound;
        final Set<Long> matureSnapshot = new LinkedHashSet<>(matureIds);
        final Map<Long, OnlineMetadataEnricher.Metadata> metaSnapshot = new HashMap<>(metaById);

        network.execute(() -> {
            try {
                List<Catalog.HomeShelf> fetched = catalog.homeShelves();
                if (fetched == null || fetched.isEmpty()) {
                    main.post(() -> {
                        loading = false;
                        if (!loaded) {
                            skeletonOverlay.stopShimmer();
                            skeletonOverlay.setVisibility(View.GONE);
                            stateText.setText("首页内容加载失败，请检查网络后重试。");
                            stateBox.setVisibility(View.VISIBLE);
                            retryBtn.requestFocus();
                        }
                    });
                    return;
                }

                // 1) 轮询覆盖全部 4 频道（每频道均衡预热最多 4 部，共最多 16 部候选）+ 继续观看前 4 部的 TMDB 元数据，
                // 彻底避免过去 8 部上限导致动漫/综艺零备选、落回无横幅竖版海报的问题
                List<Catalog.Title> initialPicks = selectSpotlightPicks(fetched, targetRound, matureSnapshot, metaSnapshot, false);
                List<Catalog.Title> preEnrichPool = new ArrayList<>(initialPicks);
                Set<Long> seenCandidate = new LinkedHashSet<>();
                for (Catalog.Title t : preEnrichPool) seenCandidate.add(t.id());

                List<List<Catalog.Title>> rankedPerShelf = new ArrayList<>(fetched.size());
                int shift = Math.floorMod(targetRound, fetched.size());
                for (int i = 0; i < fetched.size(); i++) {
                    Catalog.HomeShelf s = fetched.get((shift + i) % fetched.size());
                    rankedPerShelf.add(rankShelfCandidates(s.titles(), matureSnapshot, metaSnapshot, true, false));
                }
                for (int depth = 0; depth < 4 && preEnrichPool.size() < 16; depth++) {
                    for (List<Catalog.Title> list : rankedPerShelf) {
                        if (preEnrichPool.size() >= 16) break;
                        int added = 0;
                        for (Catalog.Title c : list) {
                            if (seenCandidate.add(c.id())) {
                                preEnrichPool.add(c);
                                added++;
                                break;
                            }
                        }
                        if (added == 0) continue;
                    }
                }
                List<PlaybackHistory.Entry> continueList = history.readInProgressByTitle();
                for (int i = 0; i < Math.min(4, continueList.size()); i++) {
                    Catalog.Title ct = continueList.get(i).title();
                    if (seenCandidate.add(ct.id())) preEnrichPool.add(ct);
                }

                Map<Long, OnlineMetadataEnricher.Metadata> freshMeta = new HashMap<>(metaSnapshot);
                for (Catalog.Title t : preEnrichPool) {
                    OnlineMetadataEnricher.Metadata cached = enricher.peekCache(t.id());
                    if (cached != null) freshMeta.put(t.id(), cached);
                }

                List<java.util.concurrent.Future<OnlineMetadataEnricher.Metadata>> metaFutures = new ArrayList<>();
                List<Long> metaIds = new ArrayList<>();
                for (Catalog.Title t : preEnrichPool) {
                    if (!freshMeta.containsKey(t.id())) {
                        metaIds.add(t.id());
                        metaFutures.add(enricher.submitFetch(t, null, false));
                    }
                }
                long metaDeadline = System.currentTimeMillis() + 4500L;
                for (int i = 0; i < metaFutures.size(); i++) {
                    java.util.concurrent.Future<OnlineMetadataEnricher.Metadata> f = metaFutures.get(i);
                    long remain = Math.max(80L, metaDeadline - System.currentTimeMillis());
                    try {
                        OnlineMetadataEnricher.Metadata m =
                                f.get(remain, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (m != null) {
                            freshMeta.put(metaIds.get(i), m);
                        }
                    } catch (Exception ignored) {
                        f.cancel(true);
                    }
                }

                // 2) 依据已拿到的 TMDB 类型剔除惊悚/恐怖片，并强制优先有 16:9 横幅大图的影片
                Set<Long> newlyMature = new LinkedHashSet<>();
                for (Map.Entry<Long, OnlineMetadataEnricher.Metadata> e : freshMeta.entrySet()) {
                    if (e.getValue() != null && isMatureGenre(e.getValue().genres())) {
                        newlyMature.add(e.getKey());
                    }
                }
                Set<Long> allMature = new LinkedHashSet<>(matureSnapshot);
                allMature.addAll(newlyMature);
                List<Catalog.Title> finalPicks = new ArrayList<>(
                        selectSpotlightPicks(fetched, targetRound, allMature, freshMeta, true));

                // 若最终 3 张中有尚未补齐元数据的，快速补齐并在命中惊悚或无横幅时重新选优
                List<java.util.concurrent.Future<OnlineMetadataEnricher.Metadata>> extraFutures = new ArrayList<>();
                List<Long> extraIds = new ArrayList<>();
                for (Catalog.Title t : finalPicks) {
                    if (!freshMeta.containsKey(t.id())) {
                        extraIds.add(t.id());
                        extraFutures.add(enricher.submitFetch(t, null, false));
                    }
                }
                boolean extraChanged = false;
                for (int i = 0; i < extraFutures.size(); i++) {
                    java.util.concurrent.Future<OnlineMetadataEnricher.Metadata> f = extraFutures.get(i);
                    try {
                        OnlineMetadataEnricher.Metadata m =
                                f.get(1500L, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (m != null) {
                            long id = extraIds.get(i);
                            freshMeta.put(id, m);
                            if (isMatureGenre(m.genres())) {
                                newlyMature.add(id);
                                allMature.add(id);
                            }
                            extraChanged = true;
                        }
                    } catch (Exception ignored) {
                        f.cancel(true);
                    }
                }
                if (extraChanged) {
                    finalPicks = new ArrayList<>(
                            selectSpotlightPicks(fetched, targetRound, allMature, freshMeta, true));
                }

                // 3) 真图实测把关：并行预热 3 张聚光灯大图并逐张校验宽屏分辨率（width >= 500 && ar >= 1.25），
                // 任意聚光灯大图下载失败、无横幅或误为竖图时，自动从同批高清横幅候选池即时替补，绝不让糊图上首页！
                if (!finalPicks.isEmpty()) {
                    for (int i = 1; i < finalPicks.size(); i++) {
                        OnlineMetadataEnricher.Metadata pm = freshMeta.get(finalPicks.get(i).id());
                        String pBg = pm != null ? pm.backdropUrl() : "";
                        if (!pBg.isEmpty()) {
                            network.execute(() -> images.preloadLandscapeBackdrop(pBg, 2200L));
                        }
                    }
                    Set<Long> failedBackdropIds = new LinkedHashSet<>();
                    for (int slot = 0; slot < finalPicks.size(); slot++) {
                        Catalog.Title cur = finalPicks.get(slot);
                        OnlineMetadataEnricher.Metadata cm = freshMeta.get(cur.id());
                        String bg = cm != null ? cm.backdropUrl() : "";
                        boolean landscapeOk = !bg.isEmpty() && images.preloadLandscapeBackdrop(bg, slot == 0 ? 2200L : 1600L);
                        if (!landscapeOk) {
                            failedBackdropIds.add(cur.id());
                            Catalog.Title replacement = findVerifiedLandscapeReplacement(
                                    fetched, targetRound, allMature, freshMeta, finalPicks, failedBackdropIds);
                            if (replacement != null) {
                                finalPicks.set(slot, replacement);
                            }
                        }
                    }
                    Catalog.Title lead = finalPicks.get(0);
                    OnlineMetadataEnricher.Metadata leadMeta = freshMeta.get(lead.id());
                    String leadLogo = leadMeta != null ? leadMeta.logoUrl() : "";
                    if (!leadLogo.isEmpty()) {
                        images.preloadLogo(leadLogo, 1200L);
                    }
                    for (int i = 1; i < finalPicks.size(); i++) {
                        Catalog.Title p = finalPicks.get(i);
                        OnlineMetadataEnricher.Metadata pm = freshMeta.get(p.id());
                        String pLogo = pm != null ? pm.logoUrl() : "";
                        if (!pLogo.isEmpty()) {
                            network.execute(() -> images.preloadLogo(pLogo, 1800L));
                        }
                    }
                }
                final List<Catalog.Title> readyPicks = finalPicks;

                // 4) 单次原子上屏：一次性绑定所有完整内容后淡出骨架屏
                main.post(() -> {
                    loading = false;
                    boolean firstReveal = !loaded;
                    loaded = true;
                    lastLoadedAtMs = System.currentTimeMillis();
                    for (Long mid : newlyMature) rememberMatureId(mid);
                    metaById.putAll(freshMeta);
                    if (isPeriodicRefresh) {
                        advanceSpotlightRound();
                    }
                    shelves = fetched;
                    stateBox.setVisibility(View.GONE);
                    buildSpotlightAndShelvesAtomic(readyPicks, isPeriodicRefresh);
                    refreshDynamicRails();
                    if (firstReveal) {
                        revealHomeContent();
                    }
                    scheduleAutoRotateIfEligible();
                    List<Catalog.Title> all = new ArrayList<>();
                    for (Catalog.HomeShelf s : fetched) all.addAll(s.titles());
                    if (onIndexTitles != null && !all.isEmpty()) {
                        onIndexTitles.accept(all);
                    }
                    if (onLoadedCallback != null) {
                        onLoadedCallback.run();
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    loading = false;
                    if (!loaded) {
                        skeletonOverlay.stopShimmer();
                        skeletonOverlay.setVisibility(View.GONE);
                        stateText.setText("首页加载失败：" + Catalog.friendlyErrorMessage(e));
                        stateBox.setVisibility(View.VISIBLE);
                        retryBtn.requestFocus();
                    }
                });
            }
        });
    }

    private Catalog.Title findVerifiedLandscapeReplacement(
            List<Catalog.HomeShelf> fetched,
            int rotationSeed,
            Set<Long> matureSet,
            Map<Long, OnlineMetadataEnricher.Metadata> metaMap,
            List<Catalog.Title> currentPicks,
            Set<Long> rejectedIds) {
        if (fetched == null || fetched.isEmpty()) return null;
        Set<Long> used = new LinkedHashSet<>(rejectedIds);
        for (Catalog.Title t : currentPicks) used.add(t.id());

        int shift = Math.floorMod(rotationSeed, fetched.size());
        int tried = 0;
        for (int i = 0; i < fetched.size() && tried < 4; i++) {
            Catalog.HomeShelf shelf = fetched.get((shift + i) % fetched.size());
            for (Catalog.Title cand : rankShelfCandidates(shelf.titles(), matureSet, metaMap, true, true)) {
                if (!used.add(cand.id())) continue;
                OnlineMetadataEnricher.Metadata m = metaMap.get(cand.id());
                if (m == null || m.backdropUrl().isEmpty()) continue;
                tried++;
                if (images.preloadLandscapeBackdrop(m.backdropUrl(), 1600L)) {
                    return cand;
                }
                rejectedIds.add(cand.id());
                if (tried >= 4) break;
            }
        }
        return null;
    }

    private void revealHomeContent() {
        scrollView.setVisibility(View.VISIBLE);
        scrollView.setAlpha(1f);
        if (skeletonOverlay.getVisibility() != View.VISIBLE) return;
        if (ui.reduceMotion()) {
            skeletonOverlay.stopShimmer();
            skeletonOverlay.setVisibility(View.GONE);
            return;
        }
        skeletonOverlay.animate()
                .alpha(0f)
                .setDuration(180L)
                .setInterpolator(TvUi.EASE)
                .withEndAction(() -> {
                    skeletonOverlay.stopShimmer();
                    skeletonOverlay.setVisibility(View.GONE);
                })
                .start();
    }

    private void loadHomePrefs() {
        // 每次冷启动推进一轮，确保反复打开首页能自然轮换不同佳作
        int prev = homePrefs.getInt(KEY_SPOTLIGHT_ROUND, -1);
        spotlightRound = (prev + 1) & 0x7FFFFFFF;
        homePrefs.edit().putInt(KEY_SPOTLIGHT_ROUND, spotlightRound).apply();

        Set<String> saved = homePrefs.getStringSet(KEY_MATURE_IDS, null);
        if (saved != null) {
            for (String s : saved) {
                try {
                    matureIds.add(Long.parseLong(s));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    private void advanceSpotlightRound() {
        spotlightRound = (spotlightRound + 1) & 0x7FFFFFFF;
        homePrefs.edit().putInt(KEY_SPOTLIGHT_ROUND, spotlightRound).apply();
    }

    private void rememberMatureId(long id) {
        if (!matureIds.add(id)) return;
        // 上限保留最近 128 个，避免无界增长
        while (matureIds.size() > 128) {
            java.util.Iterator<Long> it = matureIds.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        Set<String> serialized = new LinkedHashSet<>();
        for (Long mid : matureIds) serialized.add(Long.toString(mid));
        homePrefs.edit().putStringSet(KEY_MATURE_IDS, serialized).apply();
    }

    private void cancelAutoRotate() {
        main.removeCallbacks(autoRotateTask);
    }

    private void scheduleAutoRotateIfEligible() {
        cancelAutoRotate();
        if (!activeOnScreen || !loaded || spotlightPicks.size() <= 1 || ui.reduceMotion()) return;
        if (scrollView.getScrollY() > ui.dp(24)) return;
        main.postDelayed(autoRotateTask, AUTO_ROTATE_INTERVAL_MS);
    }

    private void onAutoRotateTick() {
        if (!activeOnScreen || !loaded || spotlightPicks.size() <= 1 || ui.reduceMotion()) return;
        if (scrollView.getScrollY() > ui.dp(24)) return;
        if (heroWrap.hasFocus()) {
            // 用户正把焦点停留在聚光灯操作区或小卡上，暂不打断
            return;
        }
        int next = (activePickIndex + 1) % spotlightPicks.size();
        bindSpotlight(next, true);
        scheduleAutoRotateIfEligible();
    }

    private void buildSpotlightAndShelvesAtomic(List<Catalog.Title> preselectedPicks, boolean crossFadeHero) {
        spotlightPicks.clear();
        activePickIndex = 0;
        userSelectedPick = false;
        matureReplaceCount = 0;
        if (preselectedPicks != null) {
            spotlightPicks.addAll(preselectedPicks);
        }

        pickRow.removeAllViews();
        pickCards.clear();
        if (!spotlightPicks.isEmpty()) {
            heroWrap.setVisibility(View.VISIBLE);
            for (int i = 0; i < spotlightPicks.size(); i++) {
                Catalog.Title t = spotlightPicks.get(i);
                OnlineMetadataEnricher.Metadata m = metaById.get(t.id());
                String pickRating = PosterCardView.resolveDisplayRating(
                        t.rating(), m != null ? m.rating() : enricher.peekRating(t.id()));
                PickCard card = new PickCard(t, i, m != null ? m.backdropUrl() : null, pickRating);
                pickCards.add(card);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(218), ui.dp(50));
                if (i > 0) lp.leftMargin = ui.dp(12);
                pickRow.addView(card, lp);
            }
            bindSpotlight(0, crossFadeHero);
        } else {
            heroWrap.setVisibility(View.GONE);
        }

        // 重建 4 路热门频道片单
        shelvesHost.removeAllViews();
        shelfAdapters.clear();
        for (Catalog.HomeShelf shelf : shelves) {
            if (shelf.titles().isEmpty()) continue;
            LinearLayout sec = ui.column();

            LinearLayout head = ui.horizontalFocusRow();
            head.setPadding(ui.dp(36), 0, ui.dp(36), 0);
            ui.sectionHeading(head, shelf.title(), null);
            View spacer = new View(ui.context());
            head.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            Button more = ui.button("全部" + shelf.channel().label, () -> onOpenChannel.accept(shelf.channel()));
            ui.sp(more, 11.5f);
            more.setMinHeight(ui.dp(28));
            more.setMinimumHeight(ui.dp(28));
            more.setPadding(ui.dp(11), ui.dp(3), ui.dp(11), ui.dp(3));
            head.addView(more);
            sec.addView(head, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

            ui.gap(sec, 6);
            PosterRailAdapter adapter = new PosterRailAdapter(shelf.titles());
            shelfAdapters.add(adapter);
            sec.addView(buildEdgeRail(adapter, ui.dp(14)), new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
            ui.gap(sec, 20);
            shelvesHost.addView(sec, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        }
    }

    private Catalog.Title currentSpotlightTitle() {
        if (activePickIndex < 0 || activePickIndex >= spotlightPicks.size()) return null;
        return spotlightPicks.get(activePickIndex);
    }

    private void enrichSpotlightSlot(int idx, Catalog.Title title) {
        enricher.enrichForHome(title, meta -> {
            if (meta == null) return;
            main.post(() -> {
                metaById.put(title.id(), meta);
                if (idx >= spotlightPicks.size() || spotlightPicks.get(idx).id() != title.id()) return;

                boolean needsSwap = isMatureGenre(meta.genres()) || meta.backdropUrl().isEmpty();
                if (needsSwap) {
                    if (isMatureGenre(meta.genres())) {
                        rememberMatureId(title.id());
                    }
                    // 异步拿到 TMDB 元数据后发现属于恐怖/惊悚或缺少高清横幅大图：自动替换为同批合家欢有横幅高分候补
                    if (!userSelectedPick && matureReplaceCount < 6) {
                        Catalog.Title replacement = findCleanReplacement(title.id());
                        if (replacement != null) {
                            matureReplaceCount++;
                            spotlightPicks.set(idx, replacement);
                            if (idx < pickCards.size()) {
                                String repRating = PosterCardView.resolveDisplayRating(
                                        replacement.rating(), enricher.peekRating(replacement.id()));
                                PickCard newCard = new PickCard(replacement, idx, null, repRating);
                                pickCards.set(idx, newCard);
                                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(218), ui.dp(50));
                                if (idx > 0) lp.leftMargin = ui.dp(12);
                                pickRow.removeViewAt(idx);
                                pickRow.addView(newCard, idx, lp);
                            }
                            enrichSpotlightSlot(idx, replacement);
                            if (activePickIndex == idx) {
                                bindSpotlight(idx, true);
                            }
                            return;
                        }
                        if (activePickIndex == idx) {
                            for (int k = 0; k < spotlightPicks.size(); k++) {
                                Catalog.Title alt = spotlightPicks.get(k);
                                if (!isMatureBanner(alt, metaById.get(alt.id()), matureIds)) {
                                    bindSpotlight(k, true);
                                    return;
                                }
                            }
                        }
                    }
                }

                if (idx < pickCards.size()) {
                    pickCards.get(idx).updateMetadata(meta.backdropUrl(), meta.rating());
                }
                if (activePickIndex == idx) {
                    bindSpotlight(idx, false);
                }
            });
        });
    }

    private Catalog.Title findCleanReplacement(long rejectedId) {
        Set<Long> used = new LinkedHashSet<>(matureIds);
        used.add(rejectedId);
        for (Catalog.Title t : spotlightPicks) used.add(t.id());

        // 优先从包含被替换影片的同一频道里找高分合家欢候补，其次跨频道找
        List<Catalog.HomeShelf> ordered = new ArrayList<>();
        for (Catalog.HomeShelf s : shelves) {
            boolean containsRejected = false;
            for (Catalog.Title t : s.titles()) {
                if (t.id() == rejectedId) {
                    containsRejected = true;
                    break;
                }
            }
            if (containsRejected) ordered.add(0, s);
            else ordered.add(s);
        }

        Catalog.Title fallbackClean = null;
        for (Catalog.HomeShelf shelf : ordered) {
            List<Catalog.Title> ranked = rankShelfCandidates(shelf.titles(), matureIds, metaById, true, true);
            for (Catalog.Title c : ranked) {
                if (!used.contains(c.id())) {
                    double r = parseRating(c, metaById.get(c.id()));
                    if (r >= 7.0) return c;
                    if (fallbackClean == null) fallbackClean = c;
                }
            }
        }
        return fallbackClean;
    }

    /**
     * 首页聚光灯推荐挑选算法（纯函数，支持单元测试）：
     * - 每频道考察前 8 部热播作品，优先高评分（≥ 7.0）且避开恐怖/惊悚类做首图；
     * - 依据 rotationSeed 轮换领衔频道顺序与频道内高分候选位次，告别每次打开都固定停在同一部片。
     */
    static List<Catalog.Title> selectSpotlightPicks(
            List<Catalog.HomeShelf> shelves,
            int rotationSeed,
            Set<Long> matureIds,
            Map<Long, OnlineMetadataEnricher.Metadata> metaById) {
        return selectSpotlightPicks(shelves, rotationSeed, matureIds, metaById, false);
    }

    static List<Catalog.Title> selectSpotlightPicks(
            List<Catalog.HomeShelf> shelves,
            int rotationSeed,
            Set<Long> matureIds,
            Map<Long, OnlineMetadataEnricher.Metadata> metaById,
            boolean preferVerifiedBackdrop) {
        List<Catalog.Title> result = new ArrayList<>();
        if (shelves == null || shelves.isEmpty()) return result;

        List<Catalog.HomeShelf> nonEmpty = new ArrayList<>();
        for (Catalog.HomeShelf s : shelves) {
            if (s != null && s.titles() != null && !s.titles().isEmpty()) {
                nonEmpty.add(s);
            }
        }
        if (nonEmpty.isEmpty()) return result;

        // 按轮次旋转频道领衔顺序（电影 / 电视剧 / 动漫 / 综艺轮流坐头把交椅）
        int shift = Math.floorMod(rotationSeed, nonEmpty.size());
        List<Catalog.HomeShelf> rotatedShelves = new ArrayList<>(nonEmpty.size());
        for (int i = 0; i < nonEmpty.size(); i++) {
            rotatedShelves.add(nonEmpty.get((shift + i) % nonEmpty.size()));
        }

        Set<Long> picked = new LinkedHashSet<>();
        // 第一轮：每频道按高分合家欢池取 1 部（若要求高清横幅大图，则只先挑确认拥有 TMDB 16:9 横幅的影片）
        for (int sIdx = 0; sIdx < rotatedShelves.size() && result.size() < SPOTLIGHT_COUNT; sIdx++) {
            List<Catalog.Title> pool = rankShelfCandidates(
                    rotatedShelves.get(sIdx).titles(), matureIds, metaById, true, preferVerifiedBackdrop);
            Catalog.Title chosen = pickFromPool(pool, rotationSeed + sIdx, picked);
            if (chosen != null) {
                picked.add(chosen.id());
                result.add(chosen);
            }
        }
        // 第二轮：不足 3 部时从各频道拥有横幅大图的剩余合家欢候补补齐
        if (result.size() < SPOTLIGHT_COUNT && preferVerifiedBackdrop) {
            for (Catalog.HomeShelf shelf : rotatedShelves) {
                if (result.size() >= SPOTLIGHT_COUNT) break;
                for (Catalog.Title t : rankShelfCandidates(shelf.titles(), matureIds, metaById, true, true)) {
                    if (picked.add(t.id())) {
                        result.add(t);
                        if (result.size() >= SPOTLIGHT_COUNT) break;
                    }
                }
            }
        }
        // 第三轮：仍不足 3 部时放宽到其余合家欢候补
        if (result.size() < SPOTLIGHT_COUNT) {
            for (Catalog.HomeShelf shelf : rotatedShelves) {
                if (result.size() >= SPOTLIGHT_COUNT) break;
                for (Catalog.Title t : rankShelfCandidates(shelf.titles(), matureIds, metaById, true, false)) {
                    if (picked.add(t.id())) {
                        result.add(t);
                        if (result.size() >= SPOTLIGHT_COUNT) break;
                    }
                }
            }
        }
        // 兜底：若全站片源均为惊悚/恐怖，保证首屏不留空
        if (result.size() < SPOTLIGHT_COUNT) {
            for (Catalog.HomeShelf shelf : rotatedShelves) {
                if (result.size() >= SPOTLIGHT_COUNT) break;
                for (Catalog.Title t : shelf.titles()) {
                    if (picked.add(t.id())) {
                        result.add(t);
                        if (result.size() >= SPOTLIGHT_COUNT) break;
                    }
                }
            }
        }
        return result;
    }

    private static Catalog.Title pickFromPool(List<Catalog.Title> pool, int seed, Set<Long> alreadyPicked) {
        if (pool.isEmpty()) return null;
        int window = Math.min(pool.size(), 4);
        int start = Math.floorMod(seed, window);
        for (int i = 0; i < window; i++) {
            Catalog.Title c = pool.get((start + i) % window);
            if (!alreadyPicked.contains(c.id())) return c;
        }
        for (Catalog.Title c : pool) {
            if (!alreadyPicked.contains(c.id())) return c;
        }
        return null;
    }

    private static List<Catalog.Title> rankShelfCandidates(
            List<Catalog.Title> titles,
            Set<Long> matureIds,
            Map<Long, OnlineMetadataEnricher.Metadata> metaById,
            boolean cleanOnly,
            boolean requireBackdrop) {
        List<Catalog.Title> tierHigh = new ArrayList<>();
        List<Catalog.Title> tierMid = new ArrayList<>();
        List<Catalog.Title> tierLow = new ArrayList<>();
        int limit = Math.min(titles.size(), SPOTLIGHT_CANDIDATES_PER_SHELF);
        for (int i = 0; i < limit; i++) {
            Catalog.Title t = titles.get(i);
            OnlineMetadataEnricher.Metadata meta = metaById != null ? metaById.get(t.id()) : null;
            if (cleanOnly && isMatureBanner(t, meta, matureIds)) continue;
            if (requireBackdrop && (meta == null || meta.backdropUrl().isEmpty())) continue;
            double rating = parseRating(t, meta);
            if (rating >= 7.0) {
                tierHigh.add(t);
            } else if (rating >= 6.0 || rating <= 0.0) {
                tierMid.add(t);
            } else {
                tierLow.add(t);
            }
        }
        List<Catalog.Title> out = new ArrayList<>(tierHigh.size() + tierMid.size() + tierLow.size());
        out.addAll(tierHigh);
        out.addAll(tierMid);
        out.addAll(tierLow);
        return out;
    }

    static boolean isMatureBanner(Catalog.Title title, OnlineMetadataEnricher.Metadata meta, Set<Long> matureIds) {
        if (title == null) return false;
        if (matureIds != null && matureIds.contains(title.id())) return true;
        if (meta != null && isMatureGenre(meta.genres())) return true;
        String text = (title.name() + " " + title.subtitle()).toLowerCase(java.util.Locale.ROOT);
        for (String kw : MATURE_TITLE_KEYWORDS) {
            if (text.contains(kw)) return true;
        }
        return false;
    }

    static boolean isMatureGenre(String genres) {
        if (genres == null || genres.isEmpty()) return false;
        String lower = genres.toLowerCase(java.util.Locale.ROOT);
        for (String kw : MATURE_GENRE_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private static double parseRating(Catalog.Title title, OnlineMetadataEnricher.Metadata meta) {
        double v = parseScoreString(title != null ? title.rating() : null);
        if (v > 0.0) return v;
        return parseScoreString(meta != null ? meta.rating() : null);
    }

    private static double parseScoreString(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0.0;
        try {
            double d = Double.parseDouble(raw.trim());
            return (d > 0.0 && d <= 10.0) ? d : 0.0;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private void bindSpotlight(int index, boolean crossFade) {
        if (index < 0 || index >= spotlightPicks.size()) return;
        activePickIndex = index;
        Catalog.Title title = spotlightPicks.get(index);
        OnlineMetadataEnricher.Metadata meta = metaById.get(title.id());
        if (meta == null) meta = enricher.peekCache(title.id());

        for (int i = 0; i < pickCards.size(); i++) {
            pickCards.get(i).setActive(i == index);
        }

        String bgUrl = (meta != null && !meta.backdropUrl().isEmpty()) ? meta.backdropUrl() : title.poster();
        boolean sameTitle = (lastBackdropTitleId == title.id());
        lastBackdropTitleId = title.id();
        images.loadBackdrop(heroBackdrop, bgUrl, title.poster(), crossFade, sameTitle, null);

        String seasonLabel = DetailPane.resolveSeasonBadgeText(title.name(), meta);
        boolean showBesideText = DetailPane.shouldShowSeasonBesideText(title.name(), seasonLabel);
        heroSeasonBadge.setText(seasonLabel);
        heroSeasonBadge.setVisibility(View.GONE);
        heroTextSeasonBadge.setText(seasonLabel);
        heroTextSeasonBadge.setVisibility(showBesideText ? View.VISIBLE : View.GONE);
        if (meta != null && !meta.logoUrl().isEmpty()) {
            heroTitle.setText(title.name());
            heroTitleLockup.setVisibility(View.VISIBLE);
            heroLogo.setVisibility(View.VISIBLE);
            images.loadLogoFitted(heroLogo, meta.logoUrl(), ui.dp(380), ui.dp(80), () -> {
                if (activePickIndex == index) {
                    heroTitleLockup.setVisibility(View.GONE);
                    heroSeasonBadge.setVisibility(seasonLabel.isEmpty() ? View.GONE : View.VISIBLE);
                }
            });
        } else {
            heroLogo.setVisibility(View.GONE);
            heroTitle.setText(title.name());
            heroTitleLockup.setVisibility(View.VISIBLE);
        }

        String score = !title.rating().isEmpty() ? title.rating()
                : (meta != null && !meta.rating().isEmpty() ? meta.rating() : "");
        if (!score.isEmpty()) {
            heroRating.setText("★ " + score);
            heroRating.setVisibility(View.VISIBLE);
        } else {
            heroRating.setVisibility(View.GONE);
        }

        List<String> parts = new ArrayList<>();
        if (meta != null && !meta.year().isEmpty()) parts.add(meta.year());
        if (meta != null && !meta.genres().isEmpty()) {
            String localized = OnlineMetadataEnricher.localizeGenres(meta.genres());
            if (!localized.isEmpty()) parts.add(localized);
        }
        if (!title.subtitle().isEmpty()) parts.add(title.subtitle());
        heroMeta.setText(String.join("  ·  ", parts));

        String syn = (meta != null && !meta.overview().isEmpty())
                ? meta.overview()
                : "高清直连播放，支持自动去插播广告、智能防跑马灯与多线路测速优选。";
        heroSynopsis.setText(syn);

        updateHeroFavButton(title);
    }

    private void updateHeroFavButton(Catalog.Title title) {
        boolean fav = favorites.isFavorited(title.id());
        heroFavBtn.setText(fav ? "★  已收藏" : "☆  收藏");
        heroFavBtn.setSelected(fav);
    }

    private Squircle.EdgeFadeHost buildEdgeRail(RecyclerView.Adapter<?> adapter, int gapPx) {
        RecyclerView rv = ui.horizontalRailRecyclerView();
        rv.setClipChildren(false);
        rv.setClipToPadding(false);
        rv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rv.setItemAnimator(null);
        rv.setPadding(ui.dp(36), ui.dp(12), ui.dp(36), ui.dp(14));
        rv.setLayoutManager(new LinearLayoutManager(ui.context(), LinearLayoutManager.HORIZONTAL, false));
        rv.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view,
                                       RecyclerView parent, RecyclerView.State state) {
                if (parent.getChildAdapterPosition(view) > 0) {
                    outRect.left = gapPx;
                }
            }
        });
        rv.setAdapter(adapter);
        return new Squircle.EdgeFadeHost(ui.context(), rv, ui.dp(34), TvUi.BASE);
    }

    /** 聚光灯底部精选切换卡（紧凑 16:9 缩略图 + 标题 + 暖金当前态指示条 + 亮白聚焦环）。 */
    private final class PickCard extends FrameLayout {
        private final Catalog.Title cardTitle;
        private final String posterFallback;
        private final ImageView thumb;
        private final TextView subView;
        private final View activeBar;
        private final View focusRing;
        private boolean active;

        PickCard(Catalog.Title title, int index, String preloadedBackdropUrl, String displayRating) {
            super(ui.context());
            this.cardTitle = title;
            this.posterFallback = title.poster();
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
            setClipChildren(false);
            setClipToPadding(false);

            Squircle.ClipFrame cardClip = new Squircle.ClipFrame(ui.context(), ui.dpf(TvUi.RADIUS_CARD));
            cardClip.setBackground(ui.squircle(0xCC131721, TvUi.RADIUS_CARD));

            LinearLayout row = ui.row();
            row.setPadding(ui.dp(7), ui.dp(6), ui.dp(10), ui.dp(6));

            Squircle.ClipFrame thumbClip = new Squircle.ClipFrame(ui.context(), ui.dpf(TvUi.RADIUS_BADGE));
            thumbClip.setBackground(ui.squircle(TvUi.SURFACE, TvUi.RADIUS_BADGE));
            thumb = new ImageView(ui.context());
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbClip.addView(thumb, new LayoutParams(TvUi.MATCH, TvUi.MATCH));
            if (preloadedBackdropUrl != null && !preloadedBackdropUrl.isEmpty()) {
                images.loadStillWithFallback(thumb, preloadedBackdropUrl, title.poster(), false, null);
            } else {
                images.loadStill(thumb, title.poster(), null);
            }
            row.addView(thumbClip, new LinearLayout.LayoutParams(ui.dp(64), ui.dp(36)));

            ui.hgap(row, 9);

            LinearLayout textCol = ui.column();
            TextView name = ui.text(title.name(), 11.5f, TvUi.INK, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(name);
            String r = PosterCardView.resolveDisplayRating(title.rating(), displayRating);
            String sub = !r.isEmpty() ? "★ " + r + "  " + title.subtitle() : title.subtitle();
            subView = ui.text(sub, 9.5f, TvUi.MUTED, false);
            subView.setSingleLine(true);
            subView.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subView);
            row.addView(textCol, new LinearLayout.LayoutParams(0, TvUi.WRAP, 1f));

            cardClip.addView(row, new LayoutParams(TvUi.MATCH, TvUi.MATCH));

            activeBar = new View(ui.context());
            activeBar.setBackgroundColor(TvUi.GOLD);
            activeBar.setAlpha(0f);
            cardClip.addView(activeBar, new LayoutParams(TvUi.MATCH, ui.dp(2.5f), Gravity.BOTTOM));

            focusRing = new View(ui.context());
            focusRing.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_RING, 2f, TvUi.RADIUS_CARD));
            focusRing.setAlpha(0f);
            cardClip.addView(focusRing, new LayoutParams(TvUi.MATCH, TvUi.MATCH));

            addView(cardClip, new LayoutParams(TvUi.MATCH, TvUi.MATCH));

            ui.attachFocusScale(this, 1.05f, 10f, (v, hasFocus) -> {
                focusRing.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
                if (hasFocus) {
                    userSelectedPick = true;
                    cancelAutoRotate();
                    if (pendingPickSwitch != null) main.removeCallbacks(pendingPickSwitch);
                    pendingPickSwitch = () -> {
                        if (activePickIndex != index) {
                            bindSpotlight(index, true);
                        }
                    };
                    main.postDelayed(pendingPickSwitch, 65L);
                }
            });
            setOnClickListener(v -> onOpenDetail.accept(title));
        }

        void updateMetadata(String backdropUrl, String fallbackRating) {
            if (backdropUrl != null && !backdropUrl.isEmpty()) {
                images.loadStillWithFallback(thumb, backdropUrl, posterFallback, true, null);
            }
            String r = PosterCardView.resolveDisplayRating(cardTitle.rating(), fallbackRating);
            String sub = !r.isEmpty() ? "★ " + r + "  " + cardTitle.subtitle() : cardTitle.subtitle();
            subView.setText(sub);
        }

        void setActive(boolean active) {
            this.active = active;
            activeBar.animate().alpha(active ? 1f : 0f).setDuration(180).start();
        }
    }

    private final class ContinueHolder extends RecyclerView.ViewHolder {
        final ContinueCardView card;

        ContinueHolder(ContinueCardView card) {
            super(card);
            this.card = card;
        }
    }

    private final class ContinueAdapter extends RecyclerView.Adapter<ContinueHolder> {
        @Override
        public ContinueHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new ContinueHolder(new ContinueCardView(ui, images, ui.dp(208)));
        }

        @Override
        public void onBindViewHolder(ContinueHolder holder, int position) {
            PlaybackHistory.Entry entry = continueItems.get(position);
            OnlineMetadataEnricher.Metadata cached = enricher.peekCache(entry.title().id());
            String primary = HistoryPane.resolveContinuePrimaryArt(entry.title(), cached);
            String fallback = HistoryPane.resolveContinueFallbackArt(entry.title(), cached, primary);
            String seasonHint = DetailPane.resolveSeasonBadgeText(entry.title().name(), cached);
            holder.card.bind(entry, primary, fallback, seasonHint, onResume, e -> ui.actionMenuDialog(e.title().name(), List.of(
                    new TvUi.DialogAction("继续播放 · " + e.episode().name(), false, () -> onResume.accept(e)),
                    new TvUi.DialogAction("查看影片详情", false, () -> onOpenDetail.accept(e.title())),
                    new TvUi.DialogAction("从继续观看移除", true, () -> {
                        history.removeTitle(e.title().id());
                        refreshDynamicRails();
                    })
            )));
        }

        @Override
        public int getItemCount() {
            return continueItems.size();
        }
    }

    private final class PosterHolder extends RecyclerView.ViewHolder {
        final PosterCardView card;

        PosterHolder(PosterCardView card) {
            super(card);
            this.card = card;
        }
    }

    private final class PosterRailAdapter extends RecyclerView.Adapter<PosterHolder> {
        private final List<Catalog.Title> items;

        PosterRailAdapter(List<Catalog.Title> items) {
            this.items = items;
        }

        @Override
        public PosterHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new PosterHolder(new PosterCardView(ui, images, ui.dp(116), ui.dp(174)));
        }

        @Override
        public void onBindViewHolder(PosterHolder holder, int position) {
            Catalog.Title t = items.get(position);
            boolean isFav = favorites.isFavorited(t.id());
            String seasonLabel = DetailPane.resolveSeasonBadgeText(t.name(), enricher.peekCache(t.id()));
            String cachedRating = (t.rating() == null || t.rating().isEmpty()) ? enricher.peekRating(t.id()) : null;
            holder.card.bind(t, null, null, seasonLabel, isFav, null, cachedRating, onOpenDetail, title -> {
                boolean favNow = favorites.isFavorited(title.id());
                ui.actionMenuDialog(title.name(), List.of(
                        new TvUi.DialogAction("查看详情", false, () -> onOpenDetail.accept(title)),
                        new TvUi.DialogAction(favNow ? "取消收藏" : "加入收藏", favNow, () -> {
                            favorites.toggle(title, title.subtitle());
                            refreshDynamicRails();
                        })
                ));
            });
            if ((t.rating() == null || t.rating().isEmpty()) && (cachedRating == null || cachedRating.isEmpty())) {
                long tid = t.id();
                enricher.enrichRatingForCard(t, r -> main.post(() -> holder.card.updateRatingIfBound(tid, r)));
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}

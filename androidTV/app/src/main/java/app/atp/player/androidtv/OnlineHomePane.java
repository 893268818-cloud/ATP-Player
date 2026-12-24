package app.atp.player.androidtv;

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

    private final TvUi ui;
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
    private final Handler main = new Handler(Looper.getMainLooper());

    private final ScrollView scrollView;
    private final LinearLayout root;

    // 聚光灯区
    private final FrameLayout heroWrap;
    private final ImageView heroBackdrop;
    private final ImageView heroLogo;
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
    private int activePickIndex = 0;
    private boolean loading = false;
    private boolean loaded = false;
    private Runnable pendingPickSwitch;

    OnlineHomePane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
                   PlaybackHistory history, FavoritesStore favorites,
                   OnlineMetadataEnricher enricher,
                   Consumer<Catalog.Title> onOpenDetail,
                   Consumer<PlaybackHistory.Entry> onResume,
                   Consumer<Catalog.Channel> onOpenChannel,
                   Consumer<List<Catalog.Title>> onIndexTitles) {
        this.ui = ui;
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

        scrollView = new ScrollView(ui.context());
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scrollView.setBackgroundColor(TvUi.BASE);
        scrollView.setClipChildren(false);
        scrollView.setClipToPadding(false);
        scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (onScrollChanged != null) onScrollChanged.accept(scrollY);
        });

        root = ui.column();
        root.setPadding(0, 0, 0, ui.dp(32));

        // 1) 无界全幅全景聚光灯（362dp，顶部 54dp 透明过渡给悬浮顶栏）
        int heroHeight = ui.dp(362);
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

        // 左侧宽幅可读渐变（保留右侧明亮全景视野）
        View leftScrim = new View(ui.context());
        leftScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xE808090A, 0xC808090A, 0x7008090A, 0x1608090A, 0x0008090A}));
        artLayer.addView(leftScrim, new FrameLayout.LayoutParams(ui.dp(560), TvUi.MATCH, Gravity.START));

        // 底部平滑融底（与 #08090A 无缝衔接）
        View bottomScrim = new View(ui.context());
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0008090A, 0x5208090A, 0xDB08090A, TvUi.BASE}));
        artLayer.addView(bottomScrim, new FrameLayout.LayoutParams(TvUi.MATCH, ui.dp(178), Gravity.BOTTOM));

        heroWrap.addView(artLayer, new FrameLayout.LayoutParams(TvUi.MATCH, heroHeight));

        // 前景内容：左侧影片信息 + 底部 3 张 PickCard
        LinearLayout heroForeground = ui.column();
        heroForeground.setPadding(ui.dp(36), ui.dp(62), ui.dp(36), ui.dp(10));

        LinearLayout infoCol = ui.column();
        FrameLayout logoSlot = new FrameLayout(ui.context());
        heroLogo = new ImageView(ui.context());
        heroLogo.setScaleType(ImageView.ScaleType.FIT_START);
        heroLogo.setAdjustViewBounds(true);
        heroLogo.setVisibility(View.GONE);
        logoSlot.addView(heroLogo, new FrameLayout.LayoutParams(ui.dp(270), ui.dp(50), Gravity.START | Gravity.BOTTOM));

        heroTitle = ui.text("", 26f, TvUi.INK, true);
        heroTitle.setMaxLines(2);
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        heroTitle.setShadowLayer(ui.dpf(8f), 0f, ui.dpf(2f), 0xBB000000);
        logoSlot.addView(heroTitle, new FrameLayout.LayoutParams(ui.dp(460), TvUi.WRAP, Gravity.START | Gravity.BOTTOM));
        infoCol.addView(logoSlot, new LinearLayout.LayoutParams(ui.dp(460), ui.dp(56)));

        ui.gap(infoCol, 7);

        LinearLayout metaRow = ui.row();
        heroRating = ui.text("", 11f, TvUi.GOLD, true);
        heroRating.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
        heroRating.setBackground(ui.squircleOutline(0xCC11141B, 0x45F5B857, 1f, 7f));
        heroRating.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
        rlp.rightMargin = ui.dp(8);
        metaRow.addView(heroRating, rlp);

        heroMeta = ui.text("", 12f, 0xD2F6F7F9, true);
        heroMeta.setSingleLine(true);
        heroMeta.setEllipsize(TextUtils.TruncateAt.END);
        metaRow.addView(heroMeta, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        infoCol.addView(metaRow, new LinearLayout.LayoutParams(ui.dp(460), TvUi.WRAP));

        ui.gap(infoCol, 7);

        heroSynopsis = ui.text("", 12.5f, 0xC6E5E8F0, false);
        heroSynopsis.setMaxLines(2);
        heroSynopsis.setEllipsize(TextUtils.TruncateAt.END);
        heroSynopsis.setLineSpacing(ui.dp(3), 1.15f);
        infoCol.addView(heroSynopsis, new LinearLayout.LayoutParams(ui.dp(450), TvUi.WRAP));

        ui.gap(infoCol, 14);

        LinearLayout ctaRow = ui.row();
        heroDetailBtn = ui.primaryPill("▶  查看详情", () -> {
            Catalog.Title cur = currentSpotlightTitle();
            if (cur != null) onOpenDetail.accept(cur);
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
        heroFavBtn.setMinHeight(ui.dp(40));
        heroFavBtn.setMinimumHeight(ui.dp(40));
        ctaRow.addView(heroFavBtn);
        infoCol.addView(ctaRow, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));

        heroForeground.addView(infoCol, new LinearLayout.LayoutParams(TvUi.MATCH, 0, 1f));

        ui.gap(heroForeground, 14);

        // 底部 3 张精选切换卡
        pickRow = ui.row();
        heroForeground.addView(pickRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        heroWrap.addView(heroForeground, new FrameLayout.LayoutParams(TvUi.MATCH, heroHeight));
        root.addView(heroWrap, new LinearLayout.LayoutParams(TvUi.MATCH, heroHeight));

        // 2) 加载/错误提示（首次加载前显示）
        stateBox = ui.column();
        stateBox.setGravity(Gravity.CENTER);
        stateBox.setPadding(ui.dp(32), ui.dp(150), ui.dp(32), ui.dp(60));
        stateText = ui.text("正在为您准备影院首页…", 15f, TvUi.MUTED, false);
        stateBox.addView(stateText);
        ui.gap(stateBox, 14);
        retryBtn = ui.primaryPill("重新加载", this::load);
        retryBtn.setVisibility(View.GONE);
        stateBox.addView(retryBtn);
        root.addView(stateBox, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 3) 渐隐横向片单容器
        railsHost = ui.column();
        railsHost.setPadding(0, ui.dp(8), 0, 0);

        // 继续观看（16:9 横向片单）
        continueSection = ui.column();
        continueSection.setVisibility(View.GONE);
        LinearLayout contHead = ui.row();
        contHead.setPadding(ui.dp(36), 0, ui.dp(36), 0);
        ui.sectionHeading(contHead, "继续观看", null);
        continueSection.addView(contHead);
        ui.gap(continueSection, 6);
        continueAdapter = new ContinueAdapter();
        continueSection.addView(buildEdgeRail(continueAdapter, ui.dp(14)), new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(continueSection, 18);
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
    }

    View view() {
        return scrollView;
    }

    void setOnScrollChanged(Consumer<Integer> listener) {
        this.onScrollChanged = listener;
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
        if (!loaded && !loading) {
            load();
        }
    }

    /** 非破坏性局部刷新：返回首页或修改收藏/历史后原地同步，绝不丢滚动与焦点。 */
    void refreshDynamicRails() {
        List<PlaybackHistory.Entry> active = history.readInProgressByTitle();
        continueItems.clear();
        continueItems.addAll(active);
        continueAdapter.notifyDataSetChanged();
        continueSection.setVisibility(active.isEmpty() ? View.GONE : View.VISIBLE);

        // 为继续观看卡片预热 16:9 TMDB 背景图（不污染详情页剧照缓存）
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
        if (heroWrap.getVisibility() == View.VISIBLE) {
            return heroDetailBtn.requestFocus();
        }
        if (retryBtn.getVisibility() == View.VISIBLE) {
            return retryBtn.requestFocus();
        }
        return false;
    }

    private void load() {
        if (loading) return;
        loading = true;
        if (!loaded) {
            stateBox.setVisibility(View.VISIBLE);
            stateText.setText("正在为您准备影院首页…");
            retryBtn.setVisibility(View.GONE);
        }

        network.execute(() -> {
            try {
                List<Catalog.HomeShelf> fetched = catalog.homeShelves();
                main.post(() -> {
                    loading = false;
                    loaded = true;
                    shelves = fetched;
                    stateBox.setVisibility(View.GONE);
                    buildSpotlightAndShelves();
                    refreshDynamicRails();
                    List<Catalog.Title> all = new ArrayList<>();
                    for (Catalog.HomeShelf s : fetched) all.addAll(s.titles());
                    if (onIndexTitles != null && !all.isEmpty()) {
                        onIndexTitles.accept(all);
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    loading = false;
                    if (!loaded) {
                        stateBox.setVisibility(View.VISIBLE);
                        stateText.setText("首页加载失败：" + e.getMessage());
                        retryBtn.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void buildSpotlightAndShelves() {
        // 挑出跨频道最多 3 部精选（优先有高评分的影片）
        spotlightPicks.clear();
        Set<Long> picked = new LinkedHashSet<>();
        for (Catalog.HomeShelf shelf : shelves) {
            for (Catalog.Title t : shelf.titles()) {
                if (picked.add(t.id())) {
                    spotlightPicks.add(t);
                    break;
                }
            }
            if (spotlightPicks.size() >= SPOTLIGHT_COUNT) break;
        }
        for (Catalog.HomeShelf shelf : shelves) {
            if (spotlightPicks.size() >= SPOTLIGHT_COUNT) break;
            for (Catalog.Title t : shelf.titles()) {
                if (picked.add(t.id())) {
                    spotlightPicks.add(t);
                    if (spotlightPicks.size() >= SPOTLIGHT_COUNT) break;
                }
            }
        }

        pickRow.removeAllViews();
        pickCards.clear();
        if (!spotlightPicks.isEmpty()) {
            heroWrap.setVisibility(View.VISIBLE);
            activePickIndex = Math.min(activePickIndex, spotlightPicks.size() - 1);
            for (int i = 0; i < spotlightPicks.size(); i++) {
                int idx = i;
                Catalog.Title t = spotlightPicks.get(i);
                PickCard card = new PickCard(t, idx);
                pickCards.add(card);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(218), ui.dp(50));
                if (i > 0) lp.leftMargin = ui.dp(12);
                pickRow.addView(card, lp);

                // 后台并行补全 TMDB 横幅背景 + ClearLogo + 简介
                enricher.enrichForHome(t, meta -> {
                    if (meta == null) return;
                    main.post(() -> {
                        metaById.put(t.id(), meta);
                        card.updateArtwork(meta.backdropUrl());
                        if (activePickIndex == idx) {
                            bindSpotlight(idx, false);
                        }
                    });
                });
            }
            bindSpotlight(activePickIndex, false);
        } else {
            heroWrap.setVisibility(View.GONE);
        }

        // 重建 4 路热门频道片单（仅在首次首页数据到达时建一次）
        shelvesHost.removeAllViews();
        shelfAdapters.clear();
        for (Catalog.HomeShelf shelf : shelves) {
            if (shelf.titles().isEmpty()) continue;
            LinearLayout sec = ui.column();

            LinearLayout head = ui.row();
            head.setPadding(ui.dp(36), 0, ui.dp(36), 0);
            ui.sectionHeading(head, shelf.title(), null);
            View spacer = new View(ui.context());
            head.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            Button more = ui.button("全部" + shelf.channel().label + " ›", () -> onOpenChannel.accept(shelf.channel()));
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
        images.loadBackdrop(heroBackdrop, bgUrl, title.poster(), crossFade, null);

        if (meta != null && !meta.logoUrl().isEmpty()) {
            heroTitle.setText(title.name());
            heroTitle.setVisibility(View.VISIBLE);
            heroLogo.setVisibility(View.VISIBLE);
            images.loadLogo(heroLogo, meta.logoUrl(), () -> {
                if (activePickIndex == index) {
                    heroTitle.setVisibility(View.GONE);
                }
            });
        } else {
            heroLogo.setVisibility(View.GONE);
            heroTitle.setText(title.name());
            heroTitle.setVisibility(View.VISIBLE);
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
        if (meta != null && !meta.genres().isEmpty()) parts.add(meta.genres());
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
        RecyclerView rv = new RecyclerView(ui.context());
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
        private final String posterFallback;
        private final ImageView thumb;
        private final View activeBar;
        private final View focusRing;
        private boolean active;

        PickCard(Catalog.Title title, int index) {
            super(ui.context());
            this.posterFallback = title.poster();
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
            setClipChildren(false);
            setClipToPadding(false);

            Squircle.ClipFrame cardClip = new Squircle.ClipFrame(ui.context(), ui.dpf(10f));
            cardClip.setBackground(ui.squircleOutline(0xCC12151C, 0x26FFFFFF, 1f, 10f));

            LinearLayout row = ui.row();
            row.setPadding(ui.dp(7), ui.dp(6), ui.dp(10), ui.dp(6));

            Squircle.ClipFrame thumbClip = new Squircle.ClipFrame(ui.context(), ui.dpf(6f));
            thumbClip.setBackground(ui.squircle(TvUi.SURFACE, 6f));
            thumb = new ImageView(ui.context());
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbClip.addView(thumb, new LayoutParams(TvUi.MATCH, TvUi.MATCH));
            images.loadStill(thumb, title.poster(), null);
            row.addView(thumbClip, new LinearLayout.LayoutParams(ui.dp(64), ui.dp(36)));

            ui.hgap(row, 9);

            LinearLayout textCol = ui.column();
            TextView name = ui.text(title.name(), 11.5f, TvUi.INK, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(name);
            String sub = !title.rating().isEmpty() ? "★ " + title.rating() + "  " + title.subtitle() : title.subtitle();
            TextView subView = ui.text(sub, 9.5f, TvUi.MUTED, false);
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
            focusRing.setBackground(ui.squircleOutline(Color.TRANSPARENT, TvUi.FOCUS_BG, 2f, 10f));
            focusRing.setAlpha(0f);
            cardClip.addView(focusRing, new LayoutParams(TvUi.MATCH, TvUi.MATCH));

            addView(cardClip, new LayoutParams(TvUi.MATCH, TvUi.MATCH));

            ui.attachFocusScale(this, 1.05f, 10f, (v, hasFocus) -> {
                focusRing.animate().alpha(hasFocus ? 1f : 0f).setDuration(130).start();
                if (hasFocus) {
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

        void updateArtwork(String backdropUrl) {
            if (backdropUrl != null && !backdropUrl.isEmpty()) {
                images.loadStillWithFallback(thumb, backdropUrl, posterFallback, true, null);
            }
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
            String art = (cached != null && !cached.backdropUrl().isEmpty())
                    ? cached.backdropUrl() : entry.title().poster();
            holder.card.bind(entry, art, onResume, e -> ui.actionMenuDialog(e.title().name(), List.of(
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
            holder.card.bind(t, null, null, isFav, onOpenDetail, title -> {
                boolean favNow = favorites.isFavorited(title.id());
                ui.actionMenuDialog(title.name(), List.of(
                        new TvUi.DialogAction("查看详情", false, () -> onOpenDetail.accept(title)),
                        new TvUi.DialogAction(favNow ? "取消收藏" : "加入收藏", favNow, () -> {
                            favorites.toggle(title, title.subtitle());
                            refreshDynamicRails();
                        })
                ));
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}

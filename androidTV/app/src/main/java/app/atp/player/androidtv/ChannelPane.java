package app.atp.player.androidtv;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * 频道分类浏览页（对齐 Apple TV CatalogScreen）：
 * 紧凑排序/筛选胶囊栏 + 6 列统一 Apple TV 风格海报网格 + 无感翻页加载 + 保留滚动与筛选状态。
 */
final class ChannelPane {
    private final TvUi ui;
    private final Catalog catalog;
    private final Catalog.Channel channel;
    private final ExecutorService network;
    private final PlaybackHistory history;
    private final FavoritesStore favorites;
    private final Consumer<Catalog.Title> onOpen;
    private final ShortDramaSeriesGrouper.DetailOpener onOpenShortDrama;
    private final Consumer<Catalog.Title> onLongPress;
    private final Consumer<List<Catalog.Title>> onIndexTitles;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ShortDramaSeriesGrouper.Session shortsSession = new ShortDramaSeriesGrouper.Session();
    private int consecutiveEmptyMergedPages = 0;

    private final LinearLayout root;
    private final LinearLayout filterBar;
    private final LinearLayout statusRow;
    private final TextView statusView;
    private final Button retryBtn;
    private final FrameLayout gridHost;
    private final TvUi.SkeletonOverlay gridSkeleton;
    private final LinearLayout gridSkeletonContent;
    private final PosterGrid grid;
    private final Map<Catalog.Order, Button> orderButtons = new EnumMap<>(Catalog.Order.class);

    private Catalog.Order order = Catalog.Order.POPULAR;
    private final Map<Catalog.Facet, String> selectedFilters = new EnumMap<>(Catalog.Facet.class);
    private Map<Catalog.Facet, Map<String, String>> availableFacets = new EnumMap<>(Catalog.Facet.class);
    private int currentPage = 0;
    private boolean hasNext = true;
    private boolean loading = false;
    private boolean loadedOnce = false;
    private int generation = 0;

    ChannelPane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
                PlaybackHistory history, FavoritesStore favorites, OnlineMetadataEnricher enricher,
                Catalog.Channel channel, Consumer<Catalog.Title> onOpen,
                ShortDramaSeriesGrouper.DetailOpener onOpenShortDrama,
                Consumer<Catalog.Title> onLongPress,
                Consumer<List<Catalog.Title>> onIndexTitles) {
        this.ui = ui;
        this.catalog = catalog;
        this.channel = channel;
        this.network = network;
        this.history = history;
        this.favorites = favorites;
        this.onOpen = onOpen;
        this.onOpenShortDrama = onOpenShortDrama;
        this.onLongPress = onLongPress;
        this.onIndexTitles = onIndexTitles;

        root = ui.column();
        // PosterGrid 自带 10dp 焦点放大留白，外层收 22dp + 筛选栏补 10dp，使首列海报与筛选栏严丝合缝对齐 32dp 基准线
        root.setPadding(ui.dp(22), ui.dp(6), ui.dp(22), 0);

        // 筛选与排序行（严格裁切 + 边缘渐隐，避免横向溢出）
        HorizontalScrollView filterScroll = new HorizontalScrollView(ui.context());
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setClipChildren(true);
        filterScroll.setClipToPadding(true);
        filterBar = ui.horizontalFocusRow();
        filterBar.setPadding(ui.dp(10), ui.dp(4), ui.dp(24), ui.dp(6));
        filterScroll.addView(filterBar, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        root.addView(new Squircle.EdgeFadeHost(ui.context(), filterScroll, ui.dp(24)),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        statusRow = ui.row();
        statusRow.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        statusView = ui.text("", 12.5f, TvUi.MUTED, false);
        statusRow.addView(statusView);
        ui.hgap(statusRow, 12);
        retryBtn = ui.button("重新加载", this::reload);
        ui.sp(retryBtn, 12f);
        retryBtn.setMinHeight(ui.dp(32));
        retryBtn.setMinimumHeight(ui.dp(32));
        retryBtn.setVisibility(View.GONE);
        statusRow.addView(retryBtn);
        statusRow.setVisibility(View.GONE);
        root.addView(statusRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 960 - 64 = 896dp 可用宽度；6 列 × 130dp + 5 × 14dp = 850dp，留足焦点放大呼吸感
        gridHost = new FrameLayout(ui.context());
        gridHost.setClipChildren(false);
        gridHost.setClipToPadding(false);

        grid = new PosterGrid(ui, images, 6, 130, this::handleCardOpen, this::loadNextIfNeeded);
        grid.setFavoriteChecker(this::isCardFavorited);
        grid.attachMetadataEnricher(enricher);
        if (channel == Catalog.Channel.SHORTS) {
            grid.setEpisodeBadgeProvider(t -> shortsSession.cornerBadgeForCard(t.id()));
            grid.setSeasonLabelProvider(t -> shortsSession.isGroupedMultiSeason(t.id())
                    ? ""
                    : DetailPane.resolveSeasonBadgeText(
                            t.name(), enricher != null ? enricher.peekCache(t.id()) : null));
        } else {
            grid.setSeasonLabelProvider(t -> DetailPane.resolveSeasonBadgeText(
                    t.name(), enricher != null ? enricher.peekCache(t.id()) : null));
        }
        grid.setOnLongPress(this::handleCardLongPress);
        gridHost.addView(grid.view(), new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        gridSkeleton = ui.new SkeletonOverlay();
        gridSkeletonContent = buildGridSkeleton();
        gridSkeleton.addView(gridSkeletonContent, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));
        gridSkeleton.setVisibility(View.GONE);
        gridHost.addView(gridSkeleton, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        root.addView(gridHost, new LinearLayout.LayoutParams(TvUi.MATCH, 0, 1f));

        rebuildFilterBar();
    }

    private LinearLayout buildGridSkeleton() {
        LinearLayout col = ui.column();
        col.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), 0);
        int cardW = ui.dp(130);
        int cardH = ui.dp(195);
        int gapX = ui.dp(14);
        for (int r = 0; r < 2; r++) {
            if (r > 0) ui.gap(col, 24);
            LinearLayout row = ui.row();
            for (int c = 0; c < 6; c++) {
                if (c > 0) {
                    LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(gapX, 1);
                    row.addView(new View(ui.context()), glp);
                }
                LinearLayout cell = ui.column();
                cell.addView(ui.skeletonBlock(TvUi.RADIUS_CARD), new LinearLayout.LayoutParams(cardW, cardH));
                ui.gap(cell, 8);
                cell.addView(ui.skeletonBlock(TvUi.RADIUS_BADGE), new LinearLayout.LayoutParams(ui.dp(92), ui.dp(13)));
                row.addView(cell, new LinearLayout.LayoutParams(cardW, TvUi.WRAP));
            }
            col.addView(row, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        }
        return col;
    }

    private void showGridSkeleton() {
        grid.view().setVisibility(View.INVISIBLE);
        gridSkeleton.animate().cancel();
        gridSkeleton.setAlpha(1f);
        gridSkeleton.setVisibility(View.VISIBLE);
        gridSkeleton.startShimmer(gridSkeletonContent);
    }

    private void hideGridSkeleton() {
        grid.view().setVisibility(View.VISIBLE);
        if (gridSkeleton.getVisibility() != View.VISIBLE) return;
        if (ui.reduceMotion()) {
            gridSkeleton.stopShimmer();
            gridSkeleton.setVisibility(View.GONE);
            return;
        }
        gridSkeleton.animate()
                .alpha(0f)
                .setDuration(150L)
                .setInterpolator(TvUi.EASE)
                .withEndAction(() -> {
                    gridSkeleton.stopShimmer();
                    gridSkeleton.setVisibility(View.GONE);
                })
                .start();
    }

    View view() {
        return root;
    }

    void ensureLoaded() {
        if (!loadedOnce && !loading) {
            reload();
        } else {
            grid.refreshBadges();
        }
    }

    void refreshBadges() {
        grid.refreshBadges();
    }

    boolean focusContent() {
        if (!grid.isEmpty()) {
            return grid.focusFirst();
        }
        if (filterBar.getChildCount() > 0) {
            return filterBar.getChildAt(0).requestFocus();
        }
        return false;
    }

    boolean focusTitle(long titleId) {
        return grid.focusTitle(titleId);
    }

    private void syncOrderSelection() {
        for (Map.Entry<Catalog.Order, Button> e : orderButtons.entrySet()) {
            e.getValue().setSelected(e.getKey() == order);
        }
    }

    private void rebuildFilterBar() {
        Object focusedTag = null;
        if (filterBar.hasFocus()) {
            View focused = filterBar.findFocus();
            if (focused != null) {
                focusedTag = focused.getTag();
            }
        }
        filterBar.removeAllViews();
        orderButtons.clear();

        // 排序切换胶囊：点击仅原地更新选中态，不销毁当前落焦按钮，焦点丝滑稳停在所选排序上
        for (Catalog.Order o : new Catalog.Order[]{Catalog.Order.POPULAR, Catalog.Order.RATING, Catalog.Order.LATEST}) {
            Button b = ui.button(o.label, () -> {
                if (order != o) {
                    order = o;
                    syncOrderSelection();
                    reload();
                }
            });
            b.setTag("order:" + o.name());
            ui.sp(b, 12.5f);
            b.setMinHeight(ui.dp(32));
            b.setMinimumHeight(ui.dp(32));
            b.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            b.setSelected(order == o);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            lp.rightMargin = ui.dp(8);
            filterBar.addView(b, lp);
            orderButtons.put(o, b);
        }

        // 细竖分隔线
        if (!availableFacets.isEmpty()) {
            View div = new View(ui.context());
            div.setBackgroundColor(0x1CFFFFFF);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(1), ui.dp(18));
            dlp.leftMargin = ui.dp(4);
            dlp.rightMargin = ui.dp(12);
            dlp.gravity = Gravity.CENTER_VERTICAL;
            filterBar.addView(div, dlp);
        }

        // 国家/地区、类型、年份筛选按钮（点击弹出清爽暗室选择框）
        for (Catalog.Facet facet : Catalog.Facet.values()) {
            Map<String, String> opts = availableFacets.get(facet);
            if (opts == null || opts.isEmpty()) continue;
            String curVal = selectedFilters.getOrDefault(facet, "");
            String curLabel = curVal.isEmpty() ? facet.label : facet.label + ": " + opts.getOrDefault(curVal, curVal);
            Button b = ui.button(curLabel, () -> openFacetPicker(facet, opts));
            b.setTag("facet:" + facet.name());
            ui.sp(b, 12.5f);
            b.setMinHeight(ui.dp(32));
            b.setMinimumHeight(ui.dp(32));
            b.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            b.setSelected(!curVal.isEmpty());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            lp.rightMargin = ui.dp(8);
            filterBar.addView(b, lp);
        }

        if (!selectedFilters.isEmpty()) {
            Button reset = ui.button("重置筛选", () -> {
                selectedFilters.clear();
                rebuildFilterBar();
                reload();
            });
            reset.setTag("reset");
            ui.sp(reset, 12f);
            reset.setMinHeight(ui.dp(32));
            reset.setMinimumHeight(ui.dp(32));
            reset.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            filterBar.addView(reset);
        }

        if (focusedTag != null) {
            View restore = null;
            for (int i = 0; i < filterBar.getChildCount(); i++) {
                View child = filterBar.getChildAt(i);
                if (focusedTag.equals(child.getTag())) {
                    restore = child;
                    break;
                }
            }
            if (restore == null) {
                restore = orderButtons.get(order);
            }
            if (restore != null) {
                restore.requestFocus();
            }
        }
    }

    private void openFacetPicker(Catalog.Facet facet, Map<String, String> opts) {
        List<TvUi.DialogAction> actions = new ArrayList<>();
        String cur = selectedFilters.getOrDefault(facet, "");
        actions.add(new TvUi.DialogAction((cur.isEmpty() ? "✓ " : "") + "全部" + facet.label, false, () -> {
            selectedFilters.remove(facet);
            rebuildFilterBar();
            reload();
        }));
        int limit = 0;
        for (Map.Entry<String, String> e : opts.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isEmpty()) continue;
            if (++limit > 24) break;
            String label = e.getValue();
            actions.add(new TvUi.DialogAction((key.equals(cur) ? "✓ " : "") + label, false, () -> {
                selectedFilters.put(facet, key);
                rebuildFilterBar();
                reload();
            }));
        }
        ui.actionMenuDialog("筛选 · " + facet.label, actions);
    }

    private boolean isCardFavorited(Catalog.Title card) {
        if (card == null) return false;
        if (channel == Catalog.Channel.SHORTS) {
            List<Catalog.Title> seasons = shortsSession.seasonsForCard(card.id());
            for (Catalog.Title s : seasons) {
                if (favorites.isFavorited(s.id())) return true;
            }
        }
        return favorites.isFavorited(card.id());
    }

    private void handleCardOpen(Catalog.Title card) {
        if (card == null) return;
        if (channel == Catalog.Channel.SHORTS && onOpenShortDrama != null) {
            List<Catalog.Title> seasons = shortsSession.seasonsForCard(card.id());
            if (!seasons.isEmpty()) {
                Catalog.Title initial = ShortDramaSeriesGrouper.pickInitialSeason(seasons, history);
                onOpenShortDrama.open(card.id(), initial != null ? initial : card, seasons);
                return;
            }
            onOpenShortDrama.open(card.id(), card, List.of(card));
            return;
        }
        if (onOpen != null) {
            onOpen.accept(card);
        }
    }

    private void handleCardLongPress(Catalog.Title card) {
        if (card == null) return;
        if (channel == Catalog.Channel.SHORTS && shortsSession.isGroupedMultiSeason(card.id())) {
            List<Catalog.Title> seasons = shortsSession.seasonsForCard(card.id());
            Catalog.Title preferred = ShortDramaSeriesGrouper.pickInitialSeason(seasons, history);
            if (preferred != null && onLongPress != null) {
                onLongPress.accept(preferred);
                return;
            }
        }
        if (onLongPress != null) {
            onLongPress.accept(card);
        }
    }

    private void reload() {
        generation++;
        currentPage = 0;
        hasNext = true;
        loading = false;
        consecutiveEmptyMergedPages = 0;
        if (channel == Catalog.Channel.SHORTS) {
            shortsSession.clear();
        }
        loadPage(1, generation);
    }

    private void loadNextIfNeeded() {
        if (!loading && hasNext && currentPage > 0) {
            loadPage(currentPage + 1, generation);
        }
    }

    private void loadPage(int pageNumber, int gen) {
        Map<Catalog.Facet, String> filterSnapshot = new EnumMap<>(Catalog.Facet.class);
        filterSnapshot.putAll(selectedFilters);
        Catalog.Order orderSnapshot = order;

        // 命中 5 分钟预热/历史缓存时 0ms 同步呈现，零骨架闪烁
        Catalog.Page cached = catalog.peekBrowseCache(channel, filterSnapshot, orderSnapshot, pageNumber);
        if (cached != null) {
            applyPageResult(pageNumber, cached);
            return;
        }

        loading = true;
        if (pageNumber == 1) {
            grid.set(new ArrayList<>());
            grid.scrollToTop();
            statusRow.setVisibility(View.GONE);
            retryBtn.setVisibility(View.GONE);
            showGridSkeleton();
        }

        network.execute(() -> {
            Exception lastErr = null;
            Catalog.Page loaded = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    loaded = catalog.browse(channel, filterSnapshot, orderSnapshot, pageNumber);
                    break;
                } catch (Exception e) {
                    lastErr = e;
                }
            }
            Catalog.Page finalPage = loaded;
            Exception finalErr = lastErr;
            main.post(() -> {
                if (gen != generation) return;
                loading = false;
                if (finalPage != null) {
                    applyPageResult(pageNumber, finalPage);
                } else if (grid.isEmpty()) {
                    hideGridSkeleton();
                    statusView.setText("加载失败：" + Catalog.friendlyErrorMessage(finalErr));
                    retryBtn.setVisibility(View.VISIBLE);
                    statusRow.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void applyPageResult(int pageNumber, Catalog.Page page) {
        loadedOnce = true;
        currentPage = pageNumber;
        hasNext = page.hasNext();
        if (pageNumber == 1 && !page.facets().isEmpty() && !page.facets().equals(availableFacets)) {
            availableFacets = page.facets();
            rebuildFilterBar();
        }
        if (channel == Catalog.Channel.SHORTS) {
            if (pageNumber == 1) {
                shortsSession.clear();
                consecutiveEmptyMergedPages = 0;
            }
            ShortDramaSeriesGrouper.MergeDelta delta = shortsSession.addPage(page.titles());
            if (pageNumber == 1) {
                grid.set(shortsSession.cardTitles());
                grid.scrollToTop();
                hideGridSkeleton();
                if (shortsSession.cardTitles().size() < 18 && hasNext) {
                    loadNextIfNeeded();
                }
            } else {
                for (Catalog.Title updated : delta.updatedCards()) {
                    grid.updateTitleInPlace(updated);
                }
                int added = delta.newCards().isEmpty() ? 0 : grid.append(delta.newCards());
                if (added == 0) {
                    consecutiveEmptyMergedPages++;
                    if (hasNext && consecutiveEmptyMergedPages < 4) {
                        loadNextIfNeeded();
                    } else if (delta.updatedCards().isEmpty() && delta.mergedIntoExisting() == 0) {
                        hasNext = false;
                    }
                } else {
                    consecutiveEmptyMergedPages = 0;
                    if (grid.titles().size() < 18 && hasNext) {
                        loadNextIfNeeded();
                    }
                }
            }
        } else if (pageNumber == 1) {
            grid.set(page.titles());
            grid.scrollToTop();
            hideGridSkeleton();
        } else {
            int added = grid.append(page.titles());
            if (added == 0) {
                hasNext = false;
            }
        }
        if (onIndexTitles != null && !page.titles().isEmpty()) {
            onIndexTitles.accept(page.titles());
        }
        if (grid.isEmpty()) {
            statusView.setText("当前筛选条件下暂无影片，可切换条件或重置筛选。");
            retryBtn.setVisibility(View.GONE);
            statusRow.setVisibility(View.VISIBLE);
        } else {
            statusRow.setVisibility(View.GONE);
        }
    }
}

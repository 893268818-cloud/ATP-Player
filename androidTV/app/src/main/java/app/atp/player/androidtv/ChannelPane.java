package app.atp.player.androidtv;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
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
    private final FavoritesStore favorites;
    private final Consumer<Catalog.Title> onOpen;
    private final Consumer<Catalog.Title> onLongPress;
    private final Consumer<List<Catalog.Title>> onIndexTitles;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final LinearLayout root;
    private final LinearLayout filterBar;
    private final LinearLayout statusRow;
    private final TextView statusView;
    private final Button retryBtn;
    private final PosterGrid grid;

    private Catalog.Order order = Catalog.Order.POPULAR;
    private final Map<Catalog.Facet, String> selectedFilters = new EnumMap<>(Catalog.Facet.class);
    private Map<Catalog.Facet, Map<String, String>> availableFacets = new EnumMap<>(Catalog.Facet.class);
    private int currentPage = 0;
    private boolean hasNext = true;
    private boolean loading = false;
    private boolean loadedOnce = false;
    private int generation = 0;

    ChannelPane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
                FavoritesStore favorites, Catalog.Channel channel,
                Consumer<Catalog.Title> onOpen, Consumer<Catalog.Title> onLongPress,
                Consumer<List<Catalog.Title>> onIndexTitles) {
        this.ui = ui;
        this.catalog = catalog;
        this.channel = channel;
        this.network = network;
        this.favorites = favorites;
        this.onOpen = onOpen;
        this.onLongPress = onLongPress;
        this.onIndexTitles = onIndexTitles;

        root = ui.column();
        root.setPadding(ui.dp(32), ui.dp(6), ui.dp(32), 0);

        // 筛选与排序行
        HorizontalScrollView filterScroll = new HorizontalScrollView(ui.context());
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setClipChildren(false);
        filterScroll.setClipToPadding(false);
        filterBar = ui.row();
        filterBar.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(6));
        filterScroll.addView(filterBar, new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP));
        root.addView(filterScroll, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        statusRow = ui.row();
        statusRow.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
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

        // 960 - 64 = 896dp 可用宽度；6 列 × 132dp + 5 × 14dp = 862dp，留足焦点放大呼吸感
        grid = new PosterGrid(ui, images, 6, 130, onOpen, this::loadNextIfNeeded);
        grid.setFavoriteChecker(t -> favorites.isFavorited(t.id()));
        grid.setOnLongPress(onLongPress);
        root.addView(grid.view(), new LinearLayout.LayoutParams(TvUi.MATCH, 0, 1f));

        rebuildFilterBar();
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

    private void rebuildFilterBar() {
        filterBar.removeAllViews();

        // 排序切换胶囊
        for (Catalog.Order o : new Catalog.Order[]{Catalog.Order.POPULAR, Catalog.Order.RATING, Catalog.Order.LATEST}) {
            Button b = ui.button(o.label, () -> {
                if (order != o) {
                    order = o;
                    rebuildFilterBar();
                    reload();
                }
            });
            ui.sp(b, 12.5f);
            b.setMinHeight(ui.dp(32));
            b.setMinimumHeight(ui.dp(32));
            b.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            b.setSelected(order == o);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            lp.rightMargin = ui.dp(8);
            filterBar.addView(b, lp);
        }

        // 细竖分隔线
        if (!availableFacets.isEmpty()) {
            View div = new View(ui.context());
            div.setBackgroundColor(0x28FFFFFF);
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
            ui.sp(reset, 12f);
            reset.setMinHeight(ui.dp(32));
            reset.setMinimumHeight(ui.dp(32));
            reset.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            filterBar.addView(reset);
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
            if (++limit > 14) break;
            String key = e.getKey();
            String label = e.getValue();
            actions.add(new TvUi.DialogAction((key.equals(cur) ? "✓ " : "") + label, false, () -> {
                selectedFilters.put(facet, key);
                rebuildFilterBar();
                reload();
            }));
        }
        ui.actionMenuDialog("筛选 · " + facet.label, actions);
    }

    private void reload() {
        generation++;
        currentPage = 0;
        hasNext = true;
        loading = false;
        grid.set(new ArrayList<>());
        grid.scrollToTop();
        loadPage(1, generation);
    }

    private void loadNextIfNeeded() {
        if (!loading && hasNext && currentPage > 0) {
            loadPage(currentPage + 1, generation);
        }
    }

    private void loadPage(int pageNumber, int gen) {
        loading = true;
        if (pageNumber == 1) {
            statusView.setText("正在加载 " + channel.label + "…");
            retryBtn.setVisibility(View.GONE);
            statusRow.setVisibility(View.VISIBLE);
        }
        Map<Catalog.Facet, String> filterSnapshot = new EnumMap<>(Catalog.Facet.class);
        filterSnapshot.putAll(selectedFilters);
        Catalog.Order orderSnapshot = order;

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
                    loadedOnce = true;
                    currentPage = pageNumber;
                    hasNext = finalPage.hasNext();
                    if (pageNumber == 1 && !finalPage.facets().isEmpty()) {
                        availableFacets = finalPage.facets();
                        rebuildFilterBar();
                    }
                    if (pageNumber == 1) {
                        grid.set(finalPage.titles());
                    } else {
                        grid.append(finalPage.titles());
                    }
                    if (onIndexTitles != null && !finalPage.titles().isEmpty()) {
                        onIndexTitles.accept(finalPage.titles());
                    }
                    if (grid.isEmpty()) {
                        statusView.setText("当前筛选条件下暂无影片，可切换条件或重置筛选。");
                        retryBtn.setVisibility(View.GONE);
                        statusRow.setVisibility(View.VISIBLE);
                    } else {
                        statusRow.setVisibility(View.GONE);
                    }
                } else if (grid.isEmpty()) {
                    statusView.setText("加载失败：" + (finalErr != null ? finalErr.getMessage() : "网络超时"));
                    retryBtn.setVisibility(View.VISIBLE);
                    statusRow.setVisibility(View.VISIBLE);
                }
            });
        });
    }
}

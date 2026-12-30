package app.atp.player.androidtv;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 播放记录页（对齐 Apple TV PlaybackHistoryScreen）：
 * 顶部「正在观看」16:9 渐隐横向续播片单 + 下方「全部历史」6 列海报网格（附带集数胶囊与观看时间）+ 清空二次确认。
 */
final class HistoryPane {
    private final TvUi ui;
    private final Images images;
    private final PlaybackHistory history;
    private final FavoritesStore favorites;
    private final OnlineMetadataEnricher enricher;
    private final Consumer<Catalog.Title> onOpenDetail;
    private final Consumer<PlaybackHistory.Entry> onResume;
    private final Runnable onChanged;

    private final ScrollView scrollView;
    private final LinearLayout content;
    private final TextView countPill;
    private final Button clearBtn;
    private final TextView emptyView;

    private final LinearLayout watchingSection;
    private final RecyclerView watchingRecycler;
    private final WatchingAdapter watchingAdapter;
    private final List<PlaybackHistory.Entry> watchingItems = new ArrayList<>();

    private final LinearLayout allSection;
    private final PosterGrid historyGrid;
    private final Map<Long, PlaybackHistory.Entry> latestMap = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Long, Long> enrichAttemptAtMs = new HashMap<>();

    HistoryPane(TvUi ui, Images images, PlaybackHistory history, FavoritesStore favorites,
                OnlineMetadataEnricher enricher,
                Consumer<Catalog.Title> onOpenDetail,
                Consumer<PlaybackHistory.Entry> onResume,
                Runnable onChanged) {
        this.ui = ui;
        this.images = images;
        this.history = history;
        this.favorites = favorites;
        this.enricher = enricher;
        this.onOpenDetail = onOpenDetail;
        this.onResume = onResume;
        this.onChanged = onChanged;

        scrollView = new ScrollView(ui.context());
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setClipChildren(false);
        scrollView.setClipToPadding(false);

        content = ui.column();
        content.setPadding(0, ui.dp(8), 0, ui.dp(28));

        LinearLayout header = ui.row();
        header.setPadding(ui.dp(32), 0, ui.dp(32), 0);
        header.addView(ui.text("播放记录", 20f, TvUi.INK, true));
        ui.hgap(header, 10);
        countPill = ui.text("0 部", 11.5f, TvUi.MUTED, true);
        countPill.setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3));
        countPill.setBackground(ui.squircle(0x1CFFFFFF, TvUi.RADIUS_BADGE));
        header.addView(countPill);

        View spacer = new View(ui.context());
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        clearBtn = ui.button("清空记录", () -> ui.confirmDialog(
                "清空全部播放记录",
                "将清除所有观看历史与续播进度，无法撤销，确定要继续吗？",
                "确认清空",
                true,
                () -> {
                    history.clearAll();
                    refresh();
                    if (onChanged != null) onChanged.run();
                }));
        clearBtn.setMinHeight(ui.dp(34));
        clearBtn.setMinimumHeight(ui.dp(34));
        header.addView(clearBtn);
        content.addView(header, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(content, 14);

        emptyView = ui.text("暂无播放记录。\n点播任意影片后，这里会自动同步您的续播进度与剧集。", 14f, TvUi.MUTED, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(ui.dp(4), 1.2f);
        emptyView.setPadding(ui.dp(24), ui.dp(80), ui.dp(24), ui.dp(80));
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 正在观看（16:9 横向片单，全宽通栏 + 32dp 侧边安全区）
        watchingSection = ui.column();
        LinearLayout watchingHead = ui.row();
        watchingHead.setPadding(ui.dp(32), 0, ui.dp(32), 0);
        ui.sectionHeading(watchingHead, "正在观看", null);
        watchingSection.addView(watchingHead, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(watchingSection, 8);
        watchingRecycler = ui.horizontalRailRecyclerView();
        watchingRecycler.setFocusable(false);
        watchingRecycler.setClipChildren(false);
        watchingRecycler.setClipToPadding(false);
        watchingRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        watchingRecycler.setItemAnimator(null);
        watchingRecycler.setPadding(ui.dp(32), ui.dp(14), ui.dp(32), ui.dp(14));
        watchingRecycler.setLayoutManager(new LinearLayoutManager(ui.context(), LinearLayoutManager.HORIZONTAL, false));
        watchingRecycler.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view,
                                       RecyclerView parent, RecyclerView.State state) {
                if (parent.getChildAdapterPosition(view) > 0) {
                    outRect.left = ui.dp(14);
                }
            }
        });
        watchingAdapter = new WatchingAdapter();
        watchingRecycler.setAdapter(watchingAdapter);
        watchingSection.addView(new Squircle.EdgeFadeHost(ui.context(), watchingRecycler, ui.dp(30), TvUi.BASE),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(watchingSection, 18);
        content.addView(watchingSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 全部历史（6 列统一海报网格，嵌套在 ScrollView 中关闭内滚动以统一焦点的平滑滚动体验；与 32dp 基准线严格对齐）
        allSection = ui.column();
        allSection.setPadding(ui.dp(22), 0, ui.dp(22), 0);
        LinearLayout allHead = ui.row();
        allHead.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        ui.sectionHeading(allHead, "全部历史", null);
        allSection.addView(allHead, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(allSection, 8);
        historyGrid = new PosterGrid(ui, images, 6, 130, onOpenDetail, null);
        historyGrid.recyclerView().setFocusable(false);
        historyGrid.recyclerView().setNestedScrollingEnabled(false);
        historyGrid.setFavoriteChecker(t -> favorites.isFavorited(t.id()));
        historyGrid.attachMetadataEnricher(enricher);
        historyGrid.setEpisodeBadgeProvider(t -> {
            PlaybackHistory.Entry e = latestMap.get(t.id());
            return e != null ? e.episode().name() : null;
        });
        historyGrid.setSeasonLabelProvider(t ->
                DetailPane.resolveSeasonBadgeText(t.name(), enricher.peekCache(t.id())));
        historyGrid.setFallbackPosterProvider(t -> {
            OnlineMetadataEnricher.Metadata cached = enricher.peekCache(t.id());
            if (cached == null) return null;
            if (!cached.posterUrl().isEmpty()) return cached.posterUrl();
            return !cached.backdropUrl().isEmpty() ? cached.backdropUrl() : null;
        });
        historyGrid.setSubtitleProvider(t -> {
            PlaybackHistory.Entry e = latestMap.get(t.id());
            if (e == null) return t.subtitle();
            String rel = e.relativeWatchedAt();
            return rel.isEmpty() ? e.resumeHint() : rel + " · " + (e.isFinished() ? "已看完" : PlaybackHistory.formatTime(e.position()));
        });
        historyGrid.setOnLongPress(title -> {
            PlaybackHistory.Entry e = latestMap.get(title.id());
            List<TvUi.DialogAction> actions = new ArrayList<>();
            if (e != null) {
                actions.add(new TvUi.DialogAction("继续播放 · " + e.episode().name(), false, () -> onResume.accept(e)));
            }
            actions.add(new TvUi.DialogAction("查看影片详情", false, () -> onOpenDetail.accept(title)));
            actions.add(new TvUi.DialogAction("删除此观看记录", true, () -> {
                history.removeTitle(title.id());
                refresh();
                if (onChanged != null) onChanged.run();
            }));
            ui.actionMenuDialog(title.name(), actions);
        });
        allSection.addView(historyGrid.view(), new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        content.addView(allSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        scrollView.addView(content, new ViewGroup.LayoutParams(TvUi.MATCH, TvUi.WRAP));
    }

    View view() {
        return scrollView;
    }

    void refresh() {
        List<PlaybackHistory.Entry> allMerged = history.readMergedByTitle();
        List<PlaybackHistory.Entry> active = history.readInProgressByTitle();

        latestMap.clear();
        List<Catalog.Title> titles = new ArrayList<>(allMerged.size());
        for (PlaybackHistory.Entry e : allMerged) {
            latestMap.put(e.title().id(), e);
            titles.add(e.title());
        }

        countPill.setText("共 " + allMerged.size() + " 部");
        clearBtn.setVisibility(allMerged.isEmpty() ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(allMerged.isEmpty() ? View.VISIBLE : View.GONE);

        watchingItems.clear();
        watchingItems.addAll(active);
        watchingAdapter.notifyDataSetChanged();
        watchingSection.setVisibility(active.isEmpty() ? View.GONE : View.VISIBLE);

        allSection.setVisibility(allMerged.isEmpty() ? View.GONE : View.VISIBLE);
        // 上限展示最近 48 部合并历史，避免在低配电视 ScrollView 中一次挂载过多网格卡片
        List<Catalog.Title> capped = titles.size() > 48 ? new ArrayList<>(titles.subList(0, 48)) : titles;
        historyGrid.set(capped);
        enrichHistoryArtwork(active, capped);
    }

    /** 主动补齐历史记录中所有「正在观看」16:9 剧照及「全部历史」TMDB 兜底封面，回包后原地刷新。 */
    private void enrichHistoryArtwork(List<PlaybackHistory.Entry> active, List<Catalog.Title> allTitles) {
        if (!enricher.isEnabled()) return;
        long now = System.currentTimeMillis();
        List<Catalog.Title> toEnrich = new ArrayList<>();
        Set<Long> queued = new HashSet<>();
        for (int i = 0; i < Math.min(16, active.size()); i++) {
            Catalog.Title t = active.get(i).title();
            if (shouldAttemptEnrich(t, now) && queued.add(t.id())) {
                enrichAttemptAtMs.put(t.id(), now);
                toEnrich.add(t);
            }
        }
        for (int i = 0; i < Math.min(18, allTitles.size()); i++) {
            Catalog.Title t = allTitles.get(i);
            if (!queued.contains(t.id()) && shouldAttemptEnrich(t, now) && queued.add(t.id())) {
                enrichAttemptAtMs.put(t.id(), now);
                toEnrich.add(t);
            }
        }
        for (Catalog.Title t : toEnrich) {
            enricher.enrichForHome(t, meta -> main.post(() -> {
                if (meta == null) return;
                if (!meta.backdropUrl().isEmpty()) {
                    watchingAdapter.notifyDataSetChanged();
                }
                if (!meta.posterUrl().isEmpty() || !meta.backdropUrl().isEmpty()) {
                    historyGrid.refreshBadges();
                }
            }));
        }
    }

    private boolean shouldAttemptEnrich(Catalog.Title title, long now) {
        if (title == null || enricher.peekCache(title.id()) != null) return false;
        Long prev = enrichAttemptAtMs.get(title.id());
        return prev == null || (now - prev) >= 60_000L;
    }

    static String resolveContinuePrimaryArt(Catalog.Title title, OnlineMetadataEnricher.Metadata cached) {
        if (cached != null && !cached.backdropUrl().isEmpty()) return cached.backdropUrl();
        String p = title.poster() != null ? title.poster().trim() : "";
        if (!p.isEmpty() && !p.contains("archive.org") && !p.contains("guangsuimage.com")) return p;
        if (cached != null && !cached.posterUrl().isEmpty()) return cached.posterUrl();
        return p;
    }

    static String resolveContinueFallbackArt(Catalog.Title title, OnlineMetadataEnricher.Metadata cached, String primary) {
        String p = title.poster() != null ? title.poster().trim() : "";
        if (!p.isEmpty() && !p.equals(primary) && !p.contains("guangsuimage.com")) return p;
        if (cached != null && !cached.posterUrl().isEmpty() && !cached.posterUrl().equals(primary)) {
            return cached.posterUrl();
        }
        return null;
    }

    void resetScroll() {
        scrollView.post(() -> scrollView.scrollTo(0, 0));
    }

    boolean focusContent() {
        if (!watchingItems.isEmpty()) {
            RecyclerView.ViewHolder vh = watchingRecycler.findViewHolderForAdapterPosition(0);
            if (vh != null) return vh.itemView.requestFocus();
        }
        return !historyGrid.isEmpty() && historyGrid.focusFirst();
    }

    boolean focusTitle(long titleId) {
        return historyGrid.focusTitle(titleId);
    }

    private final class WatchingHolder extends RecyclerView.ViewHolder {
        final ContinueCardView card;

        WatchingHolder(ContinueCardView card) {
            super(card);
            this.card = card;
        }
    }

    private final class WatchingAdapter extends RecyclerView.Adapter<WatchingHolder> {
        @Override
        public WatchingHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new WatchingHolder(new ContinueCardView(ui, images, ui.dp(208)));
        }

        @Override
        public void onBindViewHolder(WatchingHolder holder, int position) {
            PlaybackHistory.Entry entry = watchingItems.get(position);
            OnlineMetadataEnricher.Metadata cached = enricher.peekCache(entry.title().id());
            String primary = resolveContinuePrimaryArt(entry.title(), cached);
            String fallback = resolveContinueFallbackArt(entry.title(), cached, primary);
            String seasonHint = DetailPane.resolveSeasonBadgeText(entry.title().name(), cached);
            holder.card.bind(entry, primary, fallback, seasonHint, onResume, e -> ui.actionMenuDialog(e.title().name(), List.of(
                    new TvUi.DialogAction("继续播放 · " + e.episode().name(), false, () -> onResume.accept(e)),
                    new TvUi.DialogAction("查看影片详情", false, () -> onOpenDetail.accept(e.title())),
                    new TvUi.DialogAction("从继续观看移除", true, () -> {
                        history.removeTitle(e.title().id());
                        refresh();
                        if (onChanged != null) onChanged.run();
                    })
            )));
        }

        @Override
        public int getItemCount() {
            return watchingItems.size();
        }
    }
}

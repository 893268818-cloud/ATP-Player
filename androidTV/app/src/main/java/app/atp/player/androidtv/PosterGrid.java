package app.atp.player.androidtv;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 基于 RecyclerView + GridLayoutManager 的 Apple TV 风格海报网格。
 * 彻底替换旧版 GridView（消除整卡套大白框问题），统一复用 PosterCardView 并保留纵横阴影不裁切。
 */
final class PosterGrid {
    private final TvUi ui;
    private final Images images;
    private final FrameLayout clipHost;
    private final RecyclerView recyclerView;
    private final GridLayoutManager layoutManager;
    private final Adapter adapter;
    private final List<Catalog.Title> items = new ArrayList<>();
    private final Set<Long> itemIds = new HashSet<>();
    private final int columns;
    private final int cardWidthPx;
    private final int cardHeightPx;
    private final int gapHPx;
    private final int gapVPx;

    private Consumer<Catalog.Title> onOpen;
    private Consumer<Catalog.Title> onLongPress;
    private Runnable onNearEnd;
    private boolean nearEndPosted = false;
    private final Runnable nearEndDispatch = () -> {
        nearEndPosted = false;
        if (onNearEnd != null && !items.isEmpty()) {
            onNearEnd.run();
        }
    };
    private Function<Catalog.Title, String> subtitleProvider;
    private Function<Catalog.Title, String> episodeBadgeProvider;
    private Function<Catalog.Title, String> seasonLabelProvider;
    private Function<Catalog.Title, String> fallbackPosterProvider;
    private Predicate<Catalog.Title> favoriteChecker;
    private OnlineMetadataEnricher metadataEnricher;
    private boolean clampLeftEdge = true;
    private boolean clampRightEdge = true;
    private final Handler main = new Handler(Looper.getMainLooper());

    PosterGrid(TvUi ui, Images images, int columns, int cardWidthDp,
               Consumer<Catalog.Title> onOpen, Runnable onNearEnd) {
        this.ui = ui;
        this.images = images;
        this.columns = Math.max(2, columns);
        this.cardWidthPx = ui.dp(cardWidthDp);
        this.cardHeightPx = Math.round(cardWidthPx * 1.5f);
        this.gapHPx = ui.dp(14);
        this.gapVPx = ui.dp(18);
        this.onOpen = onOpen;
        this.onNearEnd = onNearEnd;

        recyclerView = new RecyclerView(ui.context()) {
            @Override
            public View focusSearch(View focused, int direction) {
                if ((direction == View.FOCUS_LEFT && clampLeftEdge)
                        || (direction == View.FOCUS_RIGHT && clampRightEdge)) {
                    View next = super.focusSearch(focused, direction);
                    return (next != null && TvUi.isDescendant(next, this)) ? next : focused;
                }
                return super.focusSearch(focused, direction);
            }
        };
        // 外层 clipHost 开启 clipChildren=true 强制将滚出网格顶部的海报干净裁切在筛选栏/标题栏下方；
        // 内层 RecyclerView 保留 10×12dp 内边距且 clipToPadding=false，确保可视区卡片 1.07× 聚焦放大与阴影零裁切。
        recyclerView.setClipChildren(false);
        recyclerView.setClipToPadding(false);
        recyclerView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        recyclerView.setItemAnimator(null);
        recyclerView.setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(24));

        clipHost = new FrameLayout(ui.context());
        clipHost.setClipChildren(true);
        clipHost.setClipToPadding(true);
        clipHost.addView(recyclerView, new FrameLayout.LayoutParams(TvUi.MATCH, TvUi.MATCH));

        layoutManager = new GridLayoutManager(ui.context(), this.columns);
        recyclerView.setLayoutManager(layoutManager);
        recyclerView.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view,
                                       RecyclerView parent, RecyclerView.State state) {
                int pos = parent.getChildAdapterPosition(view);
                if (pos < 0) return;
                int col = pos % PosterGrid.this.columns;
                outRect.left = col == 0 ? 0 : gapHPx;
                outRect.bottom = gapVPx;
            }
        });
        adapter = new Adapter();
        adapter.setHasStableIds(true);
        recyclerView.setAdapter(adapter);
    }

    View view() {
        return clipHost;
    }

    RecyclerView recyclerView() {
        return recyclerView;
    }

    void setOnLongPress(Consumer<Catalog.Title> onLongPress) {
        this.onLongPress = onLongPress;
    }

    void setSubtitleProvider(Function<Catalog.Title, String> provider) {
        this.subtitleProvider = provider;
    }

    void setEpisodeBadgeProvider(Function<Catalog.Title, String> provider) {
        this.episodeBadgeProvider = provider;
    }

    void setSeasonLabelProvider(Function<Catalog.Title, String> provider) {
        this.seasonLabelProvider = provider;
    }

    void setFallbackPosterProvider(Function<Catalog.Title, String> provider) {
        this.fallbackPosterProvider = provider;
    }

    void setFavoriteChecker(Predicate<Catalog.Title> checker) {
        this.favoriteChecker = checker;
    }

    /** 控制网格左右边缘方向键是否锁在网格内（全宽频道/收藏/历史页双边锁定；搜索页右栏放开左键回键盘，仅锁右键防飞顶栏）。 */
    void setClampHorizontalEdges(boolean clampLeft, boolean clampRight) {
        this.clampLeftEdge = clampLeft;
        this.clampRightEdge = clampRight;
    }

    /** 挂载元数据增强器：0ms 同步读取已缓存评分，并对无评分卡片在独立低优先级池静默补全，原地淡入不丢焦点。 */
    void attachMetadataEnricher(OnlineMetadataEnricher enricher) {
        this.metadataEnricher = enricher;
    }

    /** 跨页合并时按片目 ID 去重，确保开启 setHasStableIds(true) 后绝不出现重复 ID。 */
    static List<Catalog.Title> filterUniqueTitles(List<Catalog.Title> candidates, Set<Long> seenIds) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        List<Catalog.Title> unique = new ArrayList<>(candidates.size());
        for (Catalog.Title t : candidates) {
            if (t != null && seenIds.add(t.id())) {
                unique.add(t);
            }
        }
        return unique;
    }

    static boolean shouldTriggerNearEnd(int position, int itemCount, int columns) {
        return itemCount > 0 && position >= Math.max(0, itemCount - Math.max(1, columns) * 2);
    }

    static boolean sameTitleList(List<Catalog.Title> current, List<Catalog.Title> next) {
        if (current.size() != next.size()) return false;
        for (int i = 0; i < current.size(); i++) {
            if (!current.get(i).equals(next.get(i))) return false;
        }
        return true;
    }

    void set(List<Catalog.Title> titles) {
        recyclerView.removeCallbacks(nearEndDispatch);
        nearEndPosted = false;
        if (recyclerView.isComputingLayout()) {
            List<Catalog.Title> copy = titles == null ? Collections.emptyList() : new ArrayList<>(titles);
            recyclerView.post(() -> set(copy));
            return;
        }
        Set<Long> nextIds = new HashSet<>();
        List<Catalog.Title> unique = filterUniqueTitles(titles, nextIds);
        if (sameTitleList(items, unique)) {
            return;
        }
        items.clear();
        itemIds.clear();
        items.addAll(unique);
        itemIds.addAll(nextIds);
        adapter.notifyDataSetChanged();
    }

    /** 追加下一页片目并返回实际新增条数；若恰逢布局阶段则延后提交并返回 -1。 */
    int append(List<Catalog.Title> more) {
        if (more == null || more.isEmpty()) return 0;
        if (recyclerView.isComputingLayout()) {
            List<Catalog.Title> copy = new ArrayList<>(more);
            recyclerView.post(() -> append(copy));
            return -1;
        }
        List<Catalog.Title> unique = filterUniqueTitles(more, itemIds);
        if (unique.isEmpty()) return 0;
        int start = items.size();
        items.addAll(unique);
        adapter.notifyItemRangeInserted(start, unique.size());
        return unique.size();
    }

    /** 原地刷新已存在的同 ID 卡片（如短剧翻页归并新季后更新合集名与「共 X 季」角标），不跳动、不丢焦点。 */
    boolean updateTitleInPlace(Catalog.Title updated) {
        if (updated == null) return false;
        if (recyclerView.isComputingLayout()) {
            recyclerView.post(() -> updateTitleInPlace(updated));
            return true;
        }
        int pos = findPositionById(items, updated.id());
        if (pos < 0) return false;
        items.set(pos, updated);
        adapter.notifyItemChanged(pos);
        return true;
    }

    void refreshBadges() {
        if (recyclerView.isComputingLayout()) {
            recyclerView.post(adapter::notifyDataSetChanged);
            return;
        }
        adapter.notifyDataSetChanged();
    }

    List<Catalog.Title> titles() {
        return Collections.unmodifiableList(items);
    }

    boolean isEmpty() {
        return items.isEmpty();
    }

    void scrollToTop() {
        recyclerView.scrollToPosition(0);
    }

    static int findPositionById(List<Catalog.Title> list, long titleId) {
        if (list == null || list.isEmpty()) return -1;
        for (int i = 0; i < list.size(); i++) {
            Catalog.Title t = list.get(i);
            if (t != null && t.id() == titleId) return i;
        }
        return -1;
    }

    boolean focusTitle(long titleId) {
        int pos = findPositionById(items, titleId);
        if (pos < 0) return false;
        RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(pos);
        if (vh != null && vh.itemView.requestFocus()) {
            return true;
        }
        recyclerView.scrollToPosition(pos);
        recyclerView.post(() -> {
            RecyclerView.ViewHolder target = recyclerView.findViewHolderForAdapterPosition(pos);
            if (target != null) target.itemView.requestFocus();
        });
        return true;
    }

    boolean focusFirst() {
        if (items.isEmpty()) return false;
        RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(0);
        if (vh != null) {
            return vh.itemView.requestFocus();
        }
        recyclerView.scrollToPosition(0);
        recyclerView.post(() -> {
            RecyclerView.ViewHolder first = recyclerView.findViewHolderForAdapterPosition(0);
            if (first != null) first.itemView.requestFocus();
        });
        return true;
    }

    private final class Holder extends RecyclerView.ViewHolder {
        final PosterCardView card;

        Holder(PosterCardView card) {
            super(card);
            this.card = card;
        }
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @Override
        public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new Holder(new PosterCardView(ui, images, cardWidthPx, cardHeightPx));
        }

        @Override
        public void onBindViewHolder(Holder holder, int position) {
            Catalog.Title title = items.get(position);
            String sub = subtitleProvider != null ? subtitleProvider.apply(title) : title.subtitle();
            String epBadge = episodeBadgeProvider != null ? episodeBadgeProvider.apply(title) : null;
            String seasonLabel = seasonLabelProvider != null ? seasonLabelProvider.apply(title) : "";
            String fbPoster = fallbackPosterProvider != null ? fallbackPosterProvider.apply(title) : null;
            boolean fav = favoriteChecker != null && favoriteChecker.test(title);
            String cachedRating = (metadataEnricher != null && (title.rating() == null || title.rating().isEmpty()))
                    ? metadataEnricher.peekRating(title.id()) : null;
            holder.card.bind(title, sub, epBadge, seasonLabel, fav, fbPoster, cachedRating, onOpen, onLongPress);
            if (metadataEnricher != null
                    && (title.rating() == null || title.rating().isEmpty())
                    && (cachedRating == null || cachedRating.isEmpty())) {
                long tid = title.id();
                metadataEnricher.enrichRatingForCard(title, rating ->
                        main.post(() -> holder.card.updateRatingIfBound(tid, rating)));
            }
            // 严禁在 onBindViewHolder 布局阶段同步触发翻页回调（命中 0ms 内存缓存会同步 notifyItemRangeInserted 触发 RecyclerView 崩溃）
            if (onNearEnd != null && !nearEndPosted && shouldTriggerNearEnd(position, items.size(), columns)) {
                nearEndPosted = true;
                recyclerView.post(nearEndDispatch);
            }
        }

        @Override
        public long getItemId(int position) {
            return items.get(position).id();
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}

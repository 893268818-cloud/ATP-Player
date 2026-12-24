package app.atp.player.androidtv;

import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
    private final int columns;
    private final int cardWidthPx;
    private final int cardHeightPx;
    private final int gapHPx;
    private final int gapVPx;

    private Consumer<Catalog.Title> onOpen;
    private Consumer<Catalog.Title> onLongPress;
    private Runnable onNearEnd;
    private Function<Catalog.Title, String> subtitleProvider;
    private Function<Catalog.Title, String> episodeBadgeProvider;
    private Predicate<Catalog.Title> favoriteChecker;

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

        recyclerView = new RecyclerView(ui.context());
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

    void setFavoriteChecker(Predicate<Catalog.Title> checker) {
        this.favoriteChecker = checker;
    }

    void set(List<Catalog.Title> titles) {
        items.clear();
        if (titles != null) {
            items.addAll(titles);
        }
        adapter.notifyDataSetChanged();
    }

    void append(List<Catalog.Title> more) {
        if (more == null || more.isEmpty()) return;
        int start = items.size();
        items.addAll(more);
        adapter.notifyItemRangeInserted(start, more.size());
    }

    void refreshBadges() {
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
            boolean fav = favoriteChecker != null && favoriteChecker.test(title);
            holder.card.bind(title, sub, epBadge, fav, onOpen, onLongPress);
            if (onNearEnd != null && position >= Math.max(0, items.size() - columns * 2)) {
                onNearEnd.run();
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

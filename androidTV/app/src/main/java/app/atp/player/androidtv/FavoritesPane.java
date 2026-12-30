package app.atp.player.androidtv;

import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

/**
 * 收藏页（对齐 Apple TV OnlineFavoritesScreen）：
 * 标题 + 数量徽标 + 带二次确认的清空按钮 + 6 列统一 Apple TV 风格海报网格 + 长按/菜单键快速管理。
 */
final class FavoritesPane {
    private final TvUi ui;
    private final FavoritesStore favorites;
    private final Consumer<Catalog.Title> onOpen;
    private final Runnable onChanged;

    private final LinearLayout root;
    private final TextView countPill;
    private final Button clearBtn;
    private final TextView emptyView;
    private final PosterGrid grid;

    FavoritesPane(TvUi ui, Images images, FavoritesStore favorites, OnlineMetadataEnricher enricher,
                  Consumer<Catalog.Title> onOpen, Runnable onChanged) {
        this.ui = ui;
        this.favorites = favorites;
        this.onOpen = onOpen;
        this.onChanged = onChanged;

        root = ui.column();
        // 对齐 PosterGrid 10dp 焦点留白，使“我的收藏”与首列海报共线于 32dp
        root.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), 0);

        LinearLayout header = ui.row();
        header.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        header.addView(ui.text("我的收藏", 20f, TvUi.INK, true));
        ui.hgap(header, 10);
        countPill = ui.text("0 部", 11.5f, TvUi.MUTED, true);
        countPill.setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3));
        countPill.setBackground(ui.squircle(0x1CFFFFFF, TvUi.RADIUS_BADGE));
        header.addView(countPill);

        View spacer = new View(ui.context());
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        clearBtn = ui.button("清空收藏", () -> ui.confirmDialog(
                "清空我的收藏",
                "将移除全部收藏影片，无法撤销，确定要继续吗？",
                "确认清空",
                true,
                () -> {
                    favorites.clearAll();
                    refresh();
                    if (onChanged != null) onChanged.run();
                }));
        clearBtn.setMinHeight(ui.dp(34));
        clearBtn.setMinimumHeight(ui.dp(34));
        header.addView(clearBtn);
        root.addView(header, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(root, 10);

        emptyView = ui.text("还没有收藏任何影片。\n在任意影片详情页点击「收藏」或长按海报卡片即可加入。", 14f, TvUi.MUTED, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(ui.dp(4), 1.2f);
        emptyView.setPadding(ui.dp(24), ui.dp(80), ui.dp(24), ui.dp(80));
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        grid = new PosterGrid(ui, images, 6, 130, onOpen, null);
        grid.setFavoriteChecker(t -> true);
        grid.attachMetadataEnricher(enricher);
        grid.setSeasonLabelProvider(t -> DetailPane.resolveSeasonBadgeText(
                t.name(), enricher != null ? enricher.peekCache(t.id()) : null));
        grid.setOnLongPress(title -> ui.actionMenuDialog(title.name(), List.of(
                new TvUi.DialogAction("查看详情", false, () -> onOpen.accept(title)),
                new TvUi.DialogAction("取消收藏", true, () -> {
                    favorites.remove(title.id());
                    refresh();
                    if (onChanged != null) onChanged.run();
                })
        )));
        root.addView(grid.view(), new LinearLayout.LayoutParams(TvUi.MATCH, 0, 1f));
    }

    View view() {
        return root;
    }

    void refresh() {
        List<Catalog.Title> list = favorites.titles();
        countPill.setText("共 " + list.size() + " 部");
        clearBtn.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        grid.view().setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        grid.set(list);
    }

    boolean focusContent() {
        return !grid.isEmpty() && grid.focusFirst();
    }

    boolean focusTitle(long titleId) {
        return grid.focusTitle(titleId);
    }
}

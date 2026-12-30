package app.atp.player.androidtv;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 搜片页（像素级对齐 Apple TV CatalogViews.swift SearchScreen）：
 * - 左栏（318dp）：精致暗室输入显示栏 + 语音/系统输入按钮 + 「首字母 | 中文拼音」切换 + 候选词条 + 6×6 连续曲率方格键盘 + 空格/退格/清空/搜索；
 * - 右栏（自适应）：
 *   1) 空输入态：「大家常看」（含汪汪队/超级飞侠/小砾工程队/海底小纵队英文等）+「最近搜索」+「热门发现」4 列海报网格；
 *   2) 实时输入态：「片名联想」（本地词库 + 在线拼音首字母共识联想）+「实时匹配」4 列海报网格；
 *   3) 搜索结果态：「全部 | 仅看英文」过滤胶囊 + 融合英文片源的 4 列分季自然排序海报网格。
 */
final class SearchPane {
    private static final String[] KEYPAD_ROWS = {
            "ABCDEF", "GHIJKL", "MNOPQR", "STUVWX", "YZ1234", "567890"
    };

    private final TvUi ui;
    private final Catalog catalog;
    private final Images images;
    private final ExecutorService network;
    private final SearchIndex index;
    private final PlaybackHistory history;
    private final FavoritesStore favorites;
    private final Supplier<List<Catalog.Title>> trendingProvider;
    private final Consumer<Catalog.Title> onOpen;
    private final ShortDramaSeriesGrouper.DetailOpener onOpenShortDrama;
    private final Consumer<Catalog.Title> onLongPress;
    private final ShortDramaSeriesGrouper.Session searchShortsSession = new ShortDramaSeriesGrouper.Session();
    private final SharedPreferences recentPrefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService localLookupPool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "atp-search-local");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService suggestPool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "atp-search-sug");
        t.setDaemon(true);
        return t;
    });
    private final List<Button> suggestChipPool = new ArrayList<>();
    private final List<String> lastSuggestTerms = new ArrayList<>();
    private List<String> lastLocalSuggestions = new ArrayList<>();
    private List<Catalog.Title> lastLocalMatches = new ArrayList<>();
    private String lastLocalQuery = "";
    private String lastLocalCanonical = "";
    private String lastCandidateKey = "";
    private int localGen = 0;
    private Runnable pendingLocalLookup;

    private final LinearLayout root;
    private final TextView displayField;
    private final Button initialsModeBtn;
    private final Button pinyinModeBtn;
    private final HorizontalScrollView candidateScroll;
    private final LinearLayout candidateStrip;
    private final TextView candidateHint;
    private final Button firstKeypadKey;

    // 右栏动态区
    private final LinearLayout discoveryBox;
    private final LinearLayout recentSection;
    private final LinearLayout recentChipsRow;
    private final TextView resultsHeading;
    private final Button filterAllBtn;
    private final Button filterEnglishBtn;
    private final LinearLayout filterBar;
    private final LinearLayout suggestSection;
    private final LinearLayout suggestChipsRow;
    private final TextView statusLine;
    private final PosterGrid resultGrid;

    private String queryText = "";
    private String pinyinBuffer = "";
    private boolean pinyinMode = false;
    private boolean submittedMode = false;
    private boolean englishOnly = false;
    private boolean searchingOnline = false;
    private String searchingStatusText = "";
    private List<Catalog.Title> submittedResults = new ArrayList<>();
    private final List<String> onlineSuggestions = new ArrayList<>();
    private final List<Catalog.Title> liveOnlineTitles = new ArrayList<>();
    private int searchGeneration = 0;
    private int suggestGeneration = 0;
    private Runnable pendingOnlineSuggest;

    SearchPane(TvUi ui, Catalog catalog, Images images, ExecutorService network,
               SearchIndex index, PlaybackHistory history, FavoritesStore favorites,
               OnlineMetadataEnricher enricher,
               Supplier<List<Catalog.Title>> trendingProvider,
               Consumer<Catalog.Title> onOpen,
               ShortDramaSeriesGrouper.DetailOpener onOpenShortDrama,
               Consumer<Catalog.Title> onLongPress) {
        this.ui = ui;
        this.catalog = catalog;
        this.images = images;
        this.network = network;
        this.index = index;
        this.history = history;
        this.favorites = favorites;
        this.trendingProvider = trendingProvider;
        this.onOpen = onOpen;
        this.onOpenShortDrama = onOpenShortDrama;
        this.onLongPress = onLongPress;
        this.recentPrefs = ui.context().getSharedPreferences("atp-tv-recent-search", Context.MODE_PRIVATE);

        root = ui.row();
        root.setGravity(Gravity.TOP);
        root.setPadding(ui.dp(32), ui.dp(8), ui.dp(32), 0);

        // ==================== 左栏：6×6 遥控器键盘与拼音选字 ====================
        LinearLayout left = ui.column();

        // 输入显示框 + 系统键盘按钮
        LinearLayout inputRow = ui.row();
        displayField = ui.text("", 14.5f, TvUi.INK, true);
        displayField.setSingleLine(true);
        displayField.setEllipsize(TextUtils.TruncateAt.START);
        displayField.setGravity(Gravity.CENTER_VERTICAL);
        displayField.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        displayField.setBackground(ui.squircle(TvUi.INPUT_BG, TvUi.RADIUS_BUTTON));
        inputRow.addView(displayField, new LinearLayout.LayoutParams(0, ui.dp(38), 1f));
        ui.hgap(inputRow, 6);

        Button imeBtn = ui.button("键盘", this::openSystemInputDialog);
        ui.sp(imeBtn, 11.5f);
        imeBtn.setMinHeight(ui.dp(38));
        imeBtn.setMinimumHeight(ui.dp(38));
        imeBtn.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        inputRow.addView(imeBtn);
        left.addView(inputRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(left, 8);

        // 首字母 | 中文拼音 模式切换
        LinearLayout modeRow = ui.row();
        initialsModeBtn = ui.button("首字母检索", () -> setPinyinMode(false));
        ui.sp(initialsModeBtn, 12f);
        initialsModeBtn.setMinHeight(ui.dp(32));
        initialsModeBtn.setMinimumHeight(ui.dp(32));
        ui.cell(modeRow, initialsModeBtn, 1f);

        pinyinModeBtn = ui.button("中文拼音选字", () -> setPinyinMode(true));
        ui.sp(pinyinModeBtn, 12f);
        pinyinModeBtn.setMinHeight(ui.dp(32));
        pinyinModeBtn.setMinimumHeight(ui.dp(32));
        ui.cell(modeRow, pinyinModeBtn, 1f);
        left.addView(modeRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        ui.gap(left, 8);

        // 拼音选字栏 / 输入提示栏（严格裁切在左栏宽度内 + 右侧自然渐隐，绝不穿出覆盖右侧海报区）
        candidateScroll = new HorizontalScrollView(ui.context());
        candidateScroll.setHorizontalScrollBarEnabled(false);
        candidateScroll.setClipChildren(true);
        candidateScroll.setClipToPadding(true);
        candidateStrip = ui.row();
        candidateStrip.setPadding(ui.dp(2), ui.dp(4), ui.dp(24), ui.dp(4));
        candidateHint = ui.text("直接按首字母如 wwd、cjfx 即可联想", 11f, TvUi.SUBTLE, false);
        candidateStrip.addView(candidateHint);
        candidateScroll.addView(candidateStrip, new ViewGroup.LayoutParams(TvUi.WRAP, ui.dp(40)));
        left.addView(new Squircle.EdgeFadeHost(ui.context(), candidateScroll, ui.dp(24)),
                new LinearLayout.LayoutParams(TvUi.MATCH, ui.dp(40)));

        ui.gap(left, 8);

        // 6×6 连续曲率等宽网格键盘
        Button firstKeyRef = null;
        for (int r = 0; r < KEYPAD_ROWS.length; r++) {
            String rowChars = KEYPAD_ROWS[r];
            LinearLayout keyRow = ui.row();
            for (int c = 0; c < rowChars.length(); c++) {
                String ch = String.valueOf(rowChars.charAt(c));
                Button key = ui.button(ch, () -> onKeypadChar(ch));
                ui.sp(key, 14f);
                key.setMinHeight(ui.dp(38));
                key.setMinimumHeight(ui.dp(38));
                key.setPadding(0, 0, 0, 0);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, ui.dp(38), 1f);
                if (c > 0) klp.leftMargin = ui.dp(5);
                keyRow.addView(key, klp);
                if (firstKeyRef == null) firstKeyRef = key;
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP);
            if (r > 0) rlp.topMargin = ui.dp(5);
            left.addView(keyRow, rlp);
        }
        firstKeypadKey = firstKeyRef;

        ui.gap(left, 8);

        // 底部动作条：空格 / 退格 / 清空 / 搜索
        LinearLayout opsRow = ui.row();
        Button spaceBtn = ui.button("空格", this::onSpace);
        ui.sp(spaceBtn, 12f);
        spaceBtn.setMinHeight(ui.dp(36));
        spaceBtn.setMinimumHeight(ui.dp(36));
        spaceBtn.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        ui.cell(opsRow, spaceBtn, 1f);

        Button backBtn = ui.button("退格", this::onBackspace);
        ui.sp(backBtn, 12f);
        backBtn.setMinHeight(ui.dp(36));
        backBtn.setMinimumHeight(ui.dp(36));
        backBtn.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        ui.cell(opsRow, backBtn, 1f);

        Button clearBtn = ui.button("清空", this::onClear);
        ui.sp(clearBtn, 12f);
        clearBtn.setMinHeight(ui.dp(36));
        clearBtn.setMinimumHeight(ui.dp(36));
        clearBtn.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        ui.cell(opsRow, clearBtn, 1f);

        Button goBtn = ui.primaryPill("搜索", () -> submitSearch(effectiveQuery()));
        ui.sp(goBtn, 12.5f);
        goBtn.setMinHeight(ui.dp(36));
        goBtn.setMinimumHeight(ui.dp(36));
        goBtn.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        ui.cell(opsRow, goBtn, 1.3f);
        left.addView(opsRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        root.addView(left, new LinearLayout.LayoutParams(ui.dp(316), TvUi.MATCH));
        // PosterGrid 自带 10dp 左内边距，此处留 14dp + 上方文字/胶囊补 10dp，使右栏标题与首列海报严丝合缝对齐
        ui.hgap(root, 14);

        // ==================== 右栏：大家常看 / 联想 / 4 列海报结果 ====================
        LinearLayout right = ui.column();

        // 1) 空输入发现区：大家常看 + 最近搜索
        discoveryBox = ui.column();
        discoveryBox.setPadding(ui.dp(10), 0, 0, 0);
        discoveryBox.addView(ui.text("大家常看", 13.5f, TvUi.MUTED, true));
        ui.gap(discoveryBox, 6);
        HorizontalScrollView favQuickScroll = new HorizontalScrollView(ui.context());
        favQuickScroll.setHorizontalScrollBarEnabled(false);
        favQuickScroll.setClipChildren(true);
        favQuickScroll.setClipToPadding(true);
        LinearLayout favQuickRow = ui.row();
        favQuickRow.setPadding(ui.dp(2), ui.dp(4), ui.dp(28), ui.dp(4));
        for (int i = 0; i < SearchIndex.FAVORITES.length; i++) {
            SearchIndex.Shortcut sc = SearchIndex.FAVORITES[i];
            Button chip = ui.button(sc.label(), () -> runExternalQuery(sc.query()));
            ui.sp(chip, 12f);
            chip.setMinHeight(ui.dp(32));
            chip.setMinimumHeight(ui.dp(32));
            chip.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            if (i > 0) lp.leftMargin = ui.dp(8);
            favQuickRow.addView(chip, lp);
        }
        favQuickScroll.addView(favQuickRow);
        discoveryBox.addView(new Squircle.EdgeFadeHost(ui.context(), favQuickScroll, ui.dp(26)),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        recentSection = ui.column();
        recentSection.setVisibility(View.GONE);
        ui.gap(recentSection, 10);
        LinearLayout recHead = ui.row();
        recHead.addView(ui.text("最近搜索", 13.5f, TvUi.MUTED, true));
        ui.hgap(recHead, 10);
        Button clearRec = ui.button("清空", () -> {
            recentPrefs.edit().remove("items").apply();
            refreshRecentChips();
        });
        ui.sp(clearRec, 10.5f);
        clearRec.setMinHeight(ui.dp(24));
        clearRec.setMinimumHeight(ui.dp(24));
        clearRec.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
        recHead.addView(clearRec);
        recentSection.addView(recHead);
        ui.gap(recentSection, 5);
        HorizontalScrollView recScroll = new HorizontalScrollView(ui.context());
        recScroll.setHorizontalScrollBarEnabled(false);
        recScroll.setClipChildren(true);
        recScroll.setClipToPadding(true);
        recentChipsRow = ui.row();
        recentChipsRow.setPadding(ui.dp(2), ui.dp(4), ui.dp(28), ui.dp(4));
        recScroll.addView(recentChipsRow);
        recentSection.addView(new Squircle.EdgeFadeHost(ui.context(), recScroll, ui.dp(26)),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        discoveryBox.addView(recentSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(discoveryBox, 10);
        right.addView(discoveryBox, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 2) 片名联想区（输入态显示）
        suggestSection = ui.column();
        suggestSection.setPadding(ui.dp(10), 0, 0, 0);
        suggestSection.setVisibility(View.GONE);
        suggestSection.addView(ui.text("片名联想", 13.5f, TvUi.MUTED, true));
        ui.gap(suggestSection, 6);
        HorizontalScrollView sugScroll = new HorizontalScrollView(ui.context());
        sugScroll.setHorizontalScrollBarEnabled(false);
        sugScroll.setClipChildren(true);
        sugScroll.setClipToPadding(true);
        suggestChipsRow = ui.row();
        suggestChipsRow.setPadding(ui.dp(2), ui.dp(4), ui.dp(28), ui.dp(6));
        sugScroll.addView(suggestChipsRow);
        suggestSection.addView(new Squircle.EdgeFadeHost(ui.context(), sugScroll, ui.dp(26)),
                new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(suggestSection, 6);
        right.addView(suggestSection, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        // 3) 结果标题行 + 全部/仅看英文过滤胶囊
        LinearLayout headRow = ui.row();
        headRow.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        resultsHeading = ui.text("热门发现", 15.5f, TvUi.INK, true);
        headRow.addView(resultsHeading, new LinearLayout.LayoutParams(0, TvUi.WRAP, 1f));

        filterBar = ui.row();
        filterBar.setVisibility(View.GONE);
        filterAllBtn = ui.button("全部", () -> setEnglishOnly(false));
        ui.sp(filterAllBtn, 11.5f);
        filterAllBtn.setMinHeight(ui.dp(30));
        filterAllBtn.setMinimumHeight(ui.dp(30));
        filterAllBtn.setPadding(ui.dp(10), ui.dp(2), ui.dp(10), ui.dp(2));
        filterBar.addView(filterAllBtn);
        ui.hgap(filterBar, 6);
        filterEnglishBtn = ui.button("仅看英文", () -> setEnglishOnly(true));
        ui.sp(filterEnglishBtn, 11.5f);
        filterEnglishBtn.setMinHeight(ui.dp(30));
        filterEnglishBtn.setMinimumHeight(ui.dp(30));
        filterEnglishBtn.setPadding(ui.dp(10), ui.dp(2), ui.dp(10), ui.dp(2));
        filterBar.addView(filterEnglishBtn);
        headRow.addView(filterBar);
        right.addView(headRow, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        statusLine = ui.text("", 12f, TvUi.MUTED, false);
        statusLine.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        statusLine.setVisibility(View.GONE);
        right.addView(statusLine);

        // 右栏可用宽 ~556dp -> 4 列 × 124dp + 3 × 14dp = 538dp
        resultGrid = new PosterGrid(ui, images, 4, 122, this::handleResultOpen, null);
        resultGrid.setClampHorizontalEdges(false, true);
        resultGrid.setFavoriteChecker(this::isResultFavorited);
        resultGrid.attachMetadataEnricher(enricher);
        resultGrid.setEpisodeBadgeProvider(t -> submittedMode ? searchShortsSession.cornerBadgeForCard(t.id()) : "");
        resultGrid.setSeasonLabelProvider(t -> (submittedMode && searchShortsSession.isGroupedMultiSeason(t.id()))
                ? ""
                : DetailPane.resolveSeasonBadgeText(
                        t.name(), enricher != null ? enricher.peekCache(t.id()) : null));
        resultGrid.setOnLongPress(this::handleResultLongPress);
        right.addView(resultGrid.view(), new LinearLayout.LayoutParams(TvUi.MATCH, 0, 1f));

        root.addView(right, new LinearLayout.LayoutParams(0, TvUi.MATCH, 1f));

        setPinyinMode(false);
        refreshRecentChips();
        refreshView();
    }

    View view() {
        return root;
    }

    boolean focusContent() {
        return firstKeypadKey != null && firstKeypadKey.requestFocus();
    }

    boolean focusTitle(long titleId) {
        return resultGrid.focusTitle(titleId);
    }

    void refreshDiscovery() {
        refreshRecentChips();
        resultGrid.refreshBadges();
        if (effectiveQuery().isEmpty() && !submittedMode) {
            List<Catalog.Title> trending = trendingProvider != null ? trendingProvider.get() : new ArrayList<>();
            resultGrid.set(trending);
        }
    }

    /** 外部直达搜索（例如详情页点击某个演员姓名，或点击“大家常看”）。 */
    void runExternalQuery(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) return;
        queryText = keyword.trim();
        pinyinBuffer = "";
        submittedMode = true;
        englishOnly = queryText.contains("英文") || queryText.contains("英语");
        refreshDisplayField();
        rebuildCandidateBar();
        submitSearch(queryText);
    }

    private String effectiveQuery() {
        return (queryText + pinyinBuffer).trim();
    }

    private void setPinyinMode(boolean enabled) {
        if (!enabled && !pinyinBuffer.isEmpty()) {
            queryText += pinyinBuffer;
            pinyinBuffer = "";
        }
        pinyinMode = enabled;
        initialsModeBtn.setSelected(!pinyinMode);
        pinyinModeBtn.setSelected(pinyinMode);
        refreshDisplayField();
        rebuildCandidateBar();
    }

    private void onKeypadChar(String ch) {
        submittedMode = false;
        searchGeneration++;
        if (pinyinMode && ch.length() == 1 && Character.isLetter(ch.charAt(0))) {
            pinyinBuffer += ch.toLowerCase(Locale.ROOT);
        } else {
            if (!pinyinBuffer.isEmpty()) {
                queryText += pinyinBuffer;
                pinyinBuffer = "";
            }
            queryText += ch.toLowerCase(Locale.ROOT);
        }
        refreshView();
    }

    private void onSpace() {
        submittedMode = false;
        searchGeneration++;
        if (!pinyinBuffer.isEmpty()) {
            List<String> chars = index.characters(pinyinBuffer);
            if (!chars.isEmpty()) {
                queryText += chars.get(0);
                pinyinBuffer = "";
            } else {
                queryText += pinyinBuffer + " ";
                pinyinBuffer = "";
            }
        } else if (!queryText.isEmpty() && !queryText.endsWith(" ")) {
            queryText += " ";
        }
        refreshView();
    }

    private void onBackspace() {
        submittedMode = false;
        searchGeneration++;
        if (!pinyinBuffer.isEmpty()) {
            pinyinBuffer = pinyinBuffer.substring(0, pinyinBuffer.length() - 1);
        } else if (!queryText.isEmpty()) {
            int last = queryText.offsetByCodePoints(queryText.length(), -1);
            queryText = queryText.substring(0, last);
        }
        refreshView();
    }

    private void onClear() {
        queryText = "";
        pinyinBuffer = "";
        submittedMode = false;
        searchGeneration++;
        suggestGeneration++;
        localGen++;
        if (pendingLocalLookup != null) {
            main.removeCallbacks(pendingLocalLookup);
            pendingLocalLookup = null;
        }
        if (pendingOnlineSuggest != null) {
            main.removeCallbacks(pendingOnlineSuggest);
            pendingOnlineSuggest = null;
        }
        englishOnly = false;
        searchingOnline = false;
        searchingStatusText = "";
        submittedResults = new ArrayList<>();
        onlineSuggestions.clear();
        liveOnlineTitles.clear();
        lastLocalSuggestions = new ArrayList<>();
        lastLocalMatches = new ArrayList<>();
        lastLocalQuery = "";
        lastLocalCanonical = "";
        refreshView();
    }

    private void setEnglishOnly(boolean only) {
        englishOnly = only;
        applySubmittedFilter();
    }

    private void refreshDisplayField() {
        String shown = queryText + (pinyinBuffer.isEmpty() ? "" : " " + pinyinBuffer + "▍");
        if (shown.trim().isEmpty()) {
            displayField.setText("首字母如 wwd、拼音或片名");
            displayField.setTextColor(TvUi.SUBTLE);
        } else {
            displayField.setText(shown);
            displayField.setTextColor(TvUi.INK);
        }
    }

    private void rebuildCandidateBar() {
        String key = pinyinMode ? ("P:" + pinyinBuffer) : "I";
        if (key.equals(lastCandidateKey) && candidateStrip.getChildCount() > 0) {
            return;
        }
        lastCandidateKey = key;
        candidateScroll.scrollTo(0, 0);
        candidateStrip.removeAllViews();
        if (!pinyinMode) {
            candidateHint.setText("首字母模式：例如输入 wwd → 汪汪队，hdxzd → 海底小纵队");
            candidateStrip.addView(candidateHint);
            return;
        }
        if (pinyinBuffer.isEmpty()) {
            candidateHint.setText("拼音模式：连续输入音节后点选汉字（空格选第 1 个）");
            candidateStrip.addView(candidateHint);
            return;
        }
        List<String> chars = index.characters(pinyinBuffer);
        if (chars.isEmpty()) {
            candidateHint.setText("无「" + pinyinBuffer + "」匹配汉字");
            candidateStrip.addView(candidateHint);
            return;
        }
        for (int i = 0; i < Math.min(14, chars.size()); i++) {
            String ch = chars.get(i);
            Button b = ui.button(ch, () -> {
                queryText += ch;
                pinyinBuffer = "";
                submittedMode = false;
                refreshView();
            });
            ui.sp(b, 14f);
            b.setMinHeight(ui.dp(32));
            b.setMinimumHeight(ui.dp(32));
            b.setPadding(ui.dp(10), ui.dp(2), ui.dp(10), ui.dp(2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, ui.dp(32));
            if (i > 0) lp.leftMargin = ui.dp(6);
            candidateStrip.addView(b, lp);
        }
    }

    private void refreshView() {
        // 主线程仅更新输入框文字与显隐切换（<1ms），所有检索与排序全部异步执行，确保按键字母零延迟上屏
        refreshDisplayField();
        rebuildCandidateBar();

        String q = effectiveQuery();
        if (q.isEmpty()) {
            localGen++;
            if (pendingLocalLookup != null) {
                main.removeCallbacks(pendingLocalLookup);
                pendingLocalLookup = null;
            }
            if (pendingOnlineSuggest != null) {
                main.removeCallbacks(pendingOnlineSuggest);
                pendingOnlineSuggest = null;
            }
            discoveryBox.setVisibility(View.VISIBLE);
            suggestSection.setVisibility(View.GONE);
            filterBar.setVisibility(View.GONE);
            statusLine.setVisibility(View.GONE);
            resultsHeading.setText("热门发现");
            List<Catalog.Title> trending = trendingProvider != null ? trendingProvider.get() : new ArrayList<>();
            resultGrid.set(trending);
            return;
        }

        if (submittedMode) {
            discoveryBox.setVisibility(View.GONE);
            suggestSection.setVisibility(View.GONE);
            filterBar.setVisibility(View.VISIBLE);
            applySubmittedFilter();
            return;
        }

        // 实时输入态：立即切到输入视图，本地索引与在线联想均放到独立后台线程（绝不阻塞遥控器按键渲染）
        discoveryBox.setVisibility(View.GONE);
        filterBar.setVisibility(View.GONE);
        statusLine.setVisibility(View.GONE);

        scheduleLocalLookup(q);
        scheduleOnlineSuggestions(q);
    }

    private void scheduleLocalLookup(String q) {
        if (pendingLocalLookup != null) main.removeCallbacks(pendingLocalLookup);
        int gen = ++localGen;
        pendingLocalLookup = () -> localLookupPool.execute(() -> {
            if (gen != localGen || submittedMode || !q.equals(effectiveQuery())) return;
            SearchIndex.LocalLookup lookup = index.lookup(q);
            boolean wantsEnglish = SearchResultSorter.prefersEnglish(q);
            List<Catalog.Title> archiveHits = EnglishSources.matchLocalArchive(q);
            List<Catalog.Title> combined = Catalog.mergeCatalogTitles(
                    lookup.matches(), archiveHits, wantsEnglish);
            List<Catalog.Title> sortedLocal = SearchResultSorter.sort(combined, lookup.canonical(), wantsEnglish);
            main.post(() -> {
                if (gen != localGen || submittedMode || !q.equals(effectiveQuery())) return;
                lastLocalQuery = q;
                lastLocalCanonical = lookup.canonical();
                lastLocalSuggestions = lookup.suggestions();
                lastLocalMatches = sortedLocal;
                rebuildSuggestChips(q);
                renderLiveMatches(q);
            });
        });
        main.postDelayed(pendingLocalLookup, 35L);
    }

    private void renderLiveMatches(String q) {
        List<Catalog.Title> baseLocal = q.equals(lastLocalQuery) ? lastLocalMatches : Collections.emptyList();
        String canonical = q.equals(lastLocalQuery) && !lastLocalCanonical.isEmpty() ? lastLocalCanonical : q;
        boolean wantsEnglish = SearchResultSorter.prefersEnglish(q);
        List<Catalog.Title> sorted;
        if (liveOnlineTitles.isEmpty()) {
            sorted = baseLocal;
        } else {
            List<Catalog.Title> combined = Catalog.mergeCatalogTitles(liveOnlineTitles, baseLocal, wantsEnglish);
            sorted = SearchResultSorter.sort(combined, canonical, wantsEnglish);
        }
        if (sorted.size() > 16) sorted = new ArrayList<>(sorted.subList(0, 16));
        resultsHeading.setText(sorted.isEmpty() ? "实时匹配（按「搜索」在线全网检索）" : "实时匹配（" + sorted.size() + "）");
        resultGrid.set(sorted);
    }

    private void rebuildSuggestChips(String q) {
        List<String> terms = new ArrayList<>(10);
        Set<String> seen = new LinkedHashSet<>();
        if (q.equals(lastLocalQuery)) {
            for (String s : lastLocalSuggestions) {
                if (seen.add(s) && terms.size() < 10) terms.add(s);
            }
        }
        for (String s : onlineSuggestions) {
            if (seen.add(s) && terms.size() < 10) terms.add(s);
        }
        if (terms.isEmpty()) {
            suggestSection.setVisibility(View.GONE);
            lastSuggestTerms.clear();
            return;
        }
        suggestSection.setVisibility(View.VISIBLE);
        if (terms.equals(lastSuggestTerms)) {
            return;
        }
        lastSuggestTerms.clear();
        lastSuggestTerms.addAll(terms);

        // 复用最多 10 个预建胶囊按钮，杜绝每次按键反复 removeAllViews + 重建 Squircle 触发软件光栅化卡顿
        while (suggestChipPool.size() < terms.size()) {
            int idx = suggestChipPool.size();
            Button chip = ui.button("", () -> {
                if (idx < lastSuggestTerms.size()) runExternalQuery(lastSuggestTerms.get(idx));
            });
            ui.sp(chip, 12f);
            chip.setMinHeight(ui.dp(32));
            chip.setMinimumHeight(ui.dp(32));
            chip.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            if (idx > 0) lp.leftMargin = ui.dp(8);
            suggestChipPool.add(chip);
            suggestChipsRow.addView(chip, lp);
        }
        for (int i = 0; i < suggestChipPool.size(); i++) {
            Button chip = suggestChipPool.get(i);
            if (i < terms.size()) {
                String label = terms.get(i);
                if (!label.contentEquals(chip.getText())) chip.setText(label);
                if (chip.getVisibility() != View.VISIBLE) chip.setVisibility(View.VISIBLE);
            } else {
                if (chip.getVisibility() != View.GONE) chip.setVisibility(View.GONE);
            }
        }
    }

    private void scheduleOnlineSuggestions(String q) {
        if (pendingOnlineSuggest != null) main.removeCallbacks(pendingOnlineSuggest);
        onlineSuggestions.clear();
        liveOnlineTitles.clear();
        if (q.length() < 2) return;
        boolean roman = SearchResultSorter.isRomanized(q);
        int gen = ++suggestGeneration;
        pendingOnlineSuggest = () -> suggestPool.execute(() -> {
            if (gen != suggestGeneration || submittedMode || !q.equals(effectiveQuery())) return;
            String keyword = index.onlineQuery(q);
            List<String> resolved = new ArrayList<>();
            if (roman) {
                if (keyword.equals(q)) {
                    resolved.addAll(PinyinSuggestionResolver.resolve(q));
                    if (!resolved.isEmpty()) keyword = resolved.get(0);
                } else {
                    resolved.add(keyword);
                }
            }
            if (gen != suggestGeneration || submittedMode || !q.equals(effectiveQuery())) return;
            // 对齐 Apple TV onlineLiveLookup：同步预拉第 1 页并写入 4 分钟缓存，点搜索直接秒出
            List<Catalog.Title> fetched = new ArrayList<>();
            if (!keyword.isEmpty() && (!SearchResultSorter.isRomanized(keyword) || keyword.length() >= 3)) {
                try {
                    fetched = catalog.searchProgressive(SearchResultSorter.strippedBaseQuery(keyword), "", 1, null, null);
                    if (!fetched.isEmpty()) index.remember(fetched);
                } catch (Exception ignored) {
                }
            }
            List<Catalog.Title> finalFetched = fetched;
            String finalKw = keyword;
            main.post(() -> {
                if (gen != suggestGeneration || submittedMode || !q.equals(effectiveQuery())) return;
                onlineSuggestions.clear();
                onlineSuggestions.addAll(resolved);
                liveOnlineTitles.clear();
                liveOnlineTitles.addAll(finalFetched);
                if (!finalFetched.isEmpty()) {
                    List<Catalog.Title> sorted = SearchResultSorter.sort(finalFetched, finalKw, SearchResultSorter.prefersEnglish(q));
                    for (int i = 0; i < Math.min(6, sorted.size()); i++) {
                        onlineSuggestions.add(sorted.get(i).name());
                    }
                }
                rebuildSuggestChips(q);
                renderLiveMatches(q);
            });
        });
        main.postDelayed(pendingOnlineSuggest, 350L);
    }

    private void submitSearch(String raw) {
        String q = raw != null ? raw.trim() : "";
        if (q.isEmpty()) return;

        if (pendingLocalLookup != null) {
            main.removeCallbacks(pendingLocalLookup);
            pendingLocalLookup = null;
        }
        if (pendingOnlineSuggest != null) {
            main.removeCallbacks(pendingOnlineSuggest);
            pendingOnlineSuggest = null;
        }
        localGen++;
        suggestGeneration++;

        // 主线程仅用已缓存联想快速预判并立即渲染搜索态，耗时的全量索引解析放到后台执行
        String initialEffective = q;
        if (q.equals(lastLocalQuery) && !lastLocalCanonical.isEmpty() && !lastLocalCanonical.equals(q)) {
            initialEffective = lastLocalCanonical;
        } else if (SearchResultSorter.isRomanized(q) && q.length() >= 2 && q.length() <= 12) {
            if (q.equals(lastLocalQuery) && !lastLocalSuggestions.isEmpty()) {
                initialEffective = lastLocalSuggestions.get(0);
            } else if (!onlineSuggestions.isEmpty()) {
                initialEffective = onlineSuggestions.get(0);
            }
        }

        queryText = initialEffective;
        pinyinBuffer = "";
        submittedMode = true;
        recordRecentQuery(initialEffective);
        refreshDisplayField();
        rebuildCandidateBar();

        discoveryBox.setVisibility(View.GONE);
        suggestSection.setVisibility(View.GONE);
        filterBar.setVisibility(View.VISIBLE);
        searchingOnline = true;
        searchingStatusText = "正在极速检索…";
        resultsHeading.setText("搜索「" + initialEffective + "」");
        statusLine.setText(searchingStatusText);
        statusLine.setVisibility(View.VISIBLE);
        submittedResults = new ArrayList<>();
        resultGrid.set(submittedResults);

        int gen = ++searchGeneration;
        String rawInput = q;
        String preResolved = initialEffective;
        List<String> onlineSugSnapshot = new ArrayList<>(onlineSuggestions);

        network.execute(() -> {
            String effective = preResolved;
            if (effective.equals(rawInput) && SearchResultSorter.isRomanized(rawInput)
                    && rawInput.length() >= 2 && rawInput.length() <= 12) {
                SearchIndex.LocalLookup lookup = index.lookup(rawInput);
                if (!lookup.canonical().equals(rawInput)) {
                    effective = lookup.canonical();
                } else if (!lookup.suggestions().isEmpty()) {
                    effective = lookup.suggestions().get(0);
                } else if (!onlineSugSnapshot.isEmpty()) {
                    effective = onlineSugSnapshot.get(0);
                }
            }
            boolean wantsEnglish = SearchResultSorter.prefersEnglish(effective);
            String stripped = SearchResultSorter.strippedBaseQuery(effective);
            String canonical = SearchResultSorter.canonicalQuery(stripped);
            if (canonical.isEmpty()) canonical = effective;

            String finalQuery = effective;
            String finalCanonical = canonical;
            if (!finalQuery.equals(preResolved)) {
                main.post(() -> {
                    if (gen != searchGeneration) return;
                    queryText = finalQuery;
                    recordRecentQuery(finalQuery);
                    refreshDisplayField();
                    resultsHeading.setText("搜索「" + finalQuery + "」");
                });
            }

            java.util.concurrent.Future<List<Catalog.Title>> englishFuture =
                    suggestPool.submit(() -> EnglishSources.search(finalQuery, finalCanonical));

            // 先从本地索引与 Archive 取 0ms 命中并立即推送首屏
            List<Catalog.Title> instantLocal = Catalog.mergeCatalogTitles(
                    index.matches(finalQuery),
                    finalCanonical.equals(finalQuery) ? EnglishSources.matchLocalArchive(finalQuery)
                            : Catalog.mergeCatalogTitles(index.matches(finalCanonical), EnglishSources.matchLocalArchive(finalQuery), wantsEnglish),
                    wantsEnglish);
            instantLocal = filterFavoriteIfNeeded(instantLocal, finalCanonical);
            List<Catalog.Title> instantSorted = SearchResultSorter.sort(instantLocal, finalCanonical, wantsEnglish);
            List<Catalog.Title> cachedSnapshot = instantLocal;
            if (!instantSorted.isEmpty()) {
                main.post(() -> {
                    if (gen != searchGeneration) return;
                    if (submittedResults.isEmpty()) {
                        submittedResults = instantSorted;
                        searchingStatusText = "正在同步最新分季与英文片源…";
                        applySubmittedFilter();
                    }
                });
            }

            String errorMsg = null;
            List<Catalog.Title> primaryFull = new ArrayList<>();
            try {
                SearchIndex.Shortcut sc = index.shortcut(finalCanonical);
                String fallback = sc != null ? sc.fallback() : "";
                primaryFull = catalog.searchProgressive(finalCanonical, fallback, 3, network, partial -> {
                    List<Catalog.Title> p = filterFavoriteIfNeeded(partial, finalCanonical);
                    List<Catalog.Title> pMerged = Catalog.mergeCatalogTitles(
                            p, EnglishSources.matchLocalArchive(finalQuery), wantsEnglish);
                    pMerged = Catalog.mergeCatalogTitles(pMerged, cachedSnapshot, wantsEnglish);
                    List<Catalog.Title> pSorted = SearchResultSorter.sort(pMerged, finalCanonical, wantsEnglish);
                    main.post(() -> {
                        if (gen != searchGeneration) return;
                        submittedResults = pSorted;
                        searchingStatusText = "正在同步英文补充片源…";
                        applySubmittedFilter();
                    });
                });
                primaryFull = filterFavoriteIfNeeded(primaryFull, finalCanonical);
            } catch (Exception e) {
                errorMsg = Catalog.friendlyErrorMessage(e);
            }

            List<Catalog.Title> supplemental = new ArrayList<>();
            try {
                supplemental = englishFuture.get(2200, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                englishFuture.cancel(true);
            }

            List<Catalog.Title> mergedOnline = Catalog.mergeCatalogTitles(primaryFull, supplemental, wantsEnglish);
            mergedOnline = filterFavoriteIfNeeded(mergedOnline, finalCanonical);
            if (!mergedOnline.isEmpty()) {
                index.remember(mergedOnline);
            }
            List<Catalog.Title> matchingNames = new ArrayList<>();
            for (Catalog.Title t : mergedOnline) {
                if (SearchResultSorter.namesMatch(t.name(), finalCanonical)) matchingNames.add(t);
            }
            List<Catalog.Title> orderedBase = new ArrayList<>(matchingNames);
            orderedBase.addAll(mergedOnline);
            List<Catalog.Title> combined = Catalog.mergeCatalogTitles(orderedBase, cachedSnapshot, wantsEnglish);
            List<Catalog.Title> sorted = SearchResultSorter.sort(combined, finalCanonical, wantsEnglish);
            String finalError = errorMsg;

            main.post(() -> {
                if (gen != searchGeneration) return;
                searchingOnline = false;
                searchingStatusText = "";
                submittedResults = sorted;
                applySubmittedFilter();
                if (sorted.isEmpty() && finalError != null) {
                    statusLine.setText("搜索失败：" + finalError);
                    statusLine.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private static List<Catalog.Title> filterFavoriteIfNeeded(List<Catalog.Title> items, String canonical) {
        if (!SearchResultSorter.isCanonicalFavorite(canonical) || items == null) {
            return items == null ? new ArrayList<>() : items;
        }
        List<Catalog.Title> filtered = new ArrayList<>();
        for (Catalog.Title t : items) {
            if (SearchResultSorter.namesMatch(t.name(), canonical)) filtered.add(t);
        }
        return filtered.isEmpty() ? items : filtered;
    }

    private boolean isResultFavorited(Catalog.Title card) {
        if (card == null) return false;
        if (submittedMode && searchShortsSession.isKnownCard(card.id())) {
            for (Catalog.Title s : searchShortsSession.seasonsForCard(card.id())) {
                if (favorites.isFavorited(s.id())) return true;
            }
        }
        return favorites.isFavorited(card.id());
    }

    private void handleResultOpen(Catalog.Title card) {
        if (card == null) return;
        if (submittedMode && onOpenShortDrama != null && searchShortsSession.isKnownCard(card.id())) {
            List<Catalog.Title> seasons = searchShortsSession.seasonsForCard(card.id());
            if (!seasons.isEmpty()) {
                Catalog.Title initial = ShortDramaSeriesGrouper.pickInitialSeason(seasons, history);
                onOpenShortDrama.open(card.id(), initial != null ? initial : card, seasons);
                return;
            }
        }
        if (onOpen != null) onOpen.accept(card);
    }

    private void handleResultLongPress(Catalog.Title card) {
        if (card == null) return;
        if (submittedMode && searchShortsSession.isGroupedMultiSeason(card.id())) {
            Catalog.Title preferred = ShortDramaSeriesGrouper.pickInitialSeason(
                    searchShortsSession.seasonsForCard(card.id()), history);
            if (preferred != null && onLongPress != null) {
                onLongPress.accept(preferred);
                return;
            }
        }
        if (onLongPress != null) onLongPress.accept(card);
    }

    private void applySubmittedFilter() {
        filterAllBtn.setSelected(!englishOnly);
        filterEnglishBtn.setSelected(englishOnly);

        List<Catalog.Title> filtered = new ArrayList<>();
        for (Catalog.Title t : submittedResults) {
            if (!englishOnly || t.isEnglish()) filtered.add(t);
        }
        List<Catalog.Title> shown = searchShortsSession.groupMixedList(
                filtered, t -> catalog.isShortDrama(t.id()));
        resultsHeading.setText("「" + queryText + "」· 共 " + shown.size() + " 部");
        resultGrid.set(shown);
        if (shown.isEmpty()) {
            statusLine.setText(searchingOnline ? searchingStatusText
                    : (englishOnly ? "当前结果中暂无标注英文原声的条目，可切换回「全部」。" : "未找到相关影片，可尝试缩短关键词。"));
            statusLine.setVisibility(View.VISIBLE);
        } else if (searchingOnline && !searchingStatusText.isEmpty()) {
            statusLine.setText(searchingStatusText);
            statusLine.setVisibility(View.VISIBLE);
        } else {
            statusLine.setVisibility(View.GONE);
        }
    }

    private void openSystemInputDialog() {
        Dialog dialog = new Dialog(ui.context());
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(20));
        card.setBackground(ui.squircle(TvUi.DIALOG_BG, TvUi.RADIUS_PANEL));
        card.setElevation(ui.dpf(24f));
        card.setMinimumWidth(ui.dp(420));

        card.addView(ui.text("使用系统键盘 / 语音输入搜索", 16f, TvUi.INK, true));
        ui.gap(card, 12);

        EditText edit = new EditText(ui.context());
        edit.setText(effectiveQuery());
        edit.setSelection(edit.getText().length());
        edit.setHint("输入片名、演员或拼音首字母…");
        edit.setHintTextColor(TvUi.SUBTLE);
        edit.setTextColor(TvUi.INK);
        ui.sp(edit, 15f);
        edit.setSingleLine(true);
        edit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        edit.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        edit.setBackground(ui.squircle(TvUi.INPUT_IN_DIALOG_BG, TvUi.RADIUS_BUTTON));
        edit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                String text = edit.getText().toString().trim();
                dialog.dismiss();
                if (!text.isEmpty()) runExternalQuery(text);
                return true;
            }
            return false;
        });
        card.addView(edit, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));
        ui.gap(card, 16);

        LinearLayout row = ui.row();
        row.setGravity(Gravity.END);
        row.addView(ui.panelButton("取消", dialog::dismiss));
        ui.hgap(row, 10);
        row.addView(ui.primaryPill("搜索", () -> {
            String text = edit.getText().toString().trim();
            dialog.dismiss();
            if (!text.isEmpty()) runExternalQuery(text);
        }));
        card.addView(row, new LinearLayout.LayoutParams(TvUi.MATCH, TvUi.WRAP));

        dialog.setContentView(card, new ViewGroup.LayoutParams(ui.dp(440), TvUi.WRAP));
        ui.styleDialogWindow(dialog);
        dialog.show();
        edit.post(edit::requestFocus);
    }

    private List<String> recentQueries() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(recentPrefs.getString("items", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void recordRecentQuery(String q) {
        if (q == null || q.trim().isEmpty()) return;
        List<String> list = new ArrayList<>();
        list.add(q.trim());
        for (String old : recentQueries()) {
            if (!old.equals(q.trim()) && list.size() < 10) list.add(old);
        }
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        recentPrefs.edit().putString("items", arr.toString()).apply();
        refreshRecentChips();
    }

    private void refreshRecentChips() {
        List<String> recents = recentQueries();
        recentChipsRow.removeAllViews();
        if (recents.isEmpty()) {
            recentSection.setVisibility(View.GONE);
            return;
        }
        recentSection.setVisibility(View.VISIBLE);
        for (int i = 0; i < recents.size(); i++) {
            String q = recents.get(i);
            Button chip = ui.button(q, () -> runExternalQuery(q));
            ui.sp(chip, 11.5f);
            chip.setMinHeight(ui.dp(30));
            chip.setMinimumHeight(ui.dp(30));
            chip.setPadding(ui.dp(11), ui.dp(3), ui.dp(11), ui.dp(3));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.WRAP, TvUi.WRAP);
            if (i > 0) lp.leftMargin = ui.dp(8);
            recentChipsRow.addView(chip, lp);
        }
    }
}

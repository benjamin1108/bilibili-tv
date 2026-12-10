package tv.bilibili.lite.ui.page;

import android.app.Activity;
import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.LivePlayerActivity;
import tv.bilibili.lite.PgcDetailActivity;
import tv.bilibili.lite.UpSpaceActivity;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.ShareDialog;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.ShareHub;
import tv.bilibili.lite.util.Store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 零堆叠双态「搜索」工作台：
 * - 状态一（输入与发现台，一屏双栏零滚动）：左栏集成输入框 + 6×6 极速遥控键盘 + 手机扫码/链接投屏弹窗按钮；
 *   右栏展示最近搜索胶囊 + 2×5 全站实时热搜榜；
 * - 状态二（纯净结果舞台）：顶部显示「← 修改搜索词」与四大分类切换，下方全屏 4×2 虚拟化结果网格；按返回键一键退回输入台。
 */
public final class SearchPage extends ShellPage {
    private static final String[] RESULT_TABS = {"视频", "番剧影视", "直播间", "UP主"};
    private static final String[] MATRIX_KEYS = {
            "A", "B", "C", "D", "E", "F",
            "G", "H", "I", "J", "K", "L",
            "M", "N", "O", "P", "Q", "R",
            "S", "T", "U", "V", "W", "X",
            "Y", "Z", "1", "2", "3", "4",
            "5", "6", "7", "8", "9", "0"
    };

    // 状态一：输入与发现双栏舞台
    private final LinearLayout discoveryStage;
    private final EditText input;
    private final TextView searchBtn;
    private final TextView firstKeyBtn;
    private final TextView qrModalBtn;
    private final LinearLayout historyBox;
    private final LinearLayout historyRow;
    private final LinearLayout hotGridCol;

    // 状态二：纯净搜索结果舞台
    private final LinearLayout resultsStage;
    private final TextView backToInputBtn;
    private final TextView[] typeBtns = new TextView[RESULT_TABS.length];
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final CardGrid grid;

    private final List<VideoItem> videoResults = new ArrayList<>();
    private final List<PgcSeason> pgcResults = new ArrayList<>();
    private final List<LiveRoom> liveResults = new ArrayList<>();
    private final List<UserProfile> userResults = new ArrayList<>();

    private String activeKeyword = "";
    private int typeIdx = 0;
    private int searchPage = 1;
    private boolean searchLoading = false;
    private boolean searchHasMore = true;
    private boolean inResultsMode = false;
    private boolean hotLoaded = false;
    private boolean hotLoading = false;
    private int searchSeq = 0;

    public SearchPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        // ==================== 状态一：双栏输入与热搜发现台（零整页滚动） ====================
        discoveryStage = Ui.row(c);
        discoveryStage.setGravity(Gravity.TOP);
        Ui.padding(discoveryStage, 38, 12, 38, 18);
        addView(discoveryStage, new LayoutParams(-1, -1));

        // 左栏：紧凑搜索输入 + 6×6 键盘舱
        LinearLayout leftDock = Ui.column(c);
        leftDock.setBackground(Ui.roundStroke(c, Ui.SURFACE, 16, Ui.SEPARATOR, 1f));
        Ui.padding(leftDock, 16, 14, 16, 14);
        discoveryStage.addView(leftDock, Ui.margin(Ui.dp(c, 336), -1, 0, 0, Ui.dp(c, 22), 0));

        LinearLayout inputRow = Ui.row(c);
        input = new EditText(c);
        input.setHint("关键词 / UP主 / BV号");
        input.setHintTextColor(Ui.TEXT_4);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(14f);
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 12), 0);
        input.setBackground(Ui.round(c, Ui.SURFACE_2, 10));
        input.setOnFocusChangeListener((v, has) -> input.setBackground(has
                ? Ui.roundStroke(c, Ui.SURFACE_2, 10, Ui.FOCUS_RING, 2f)
                : Ui.round(c, Ui.SURFACE_2, 10)));
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideIme();
                performSearch(input.getText().toString());
                return true;
            }
            return false;
        });
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                hideIme();
                if (host != null) host.focusTopNav();
                return true;
            }
            return false;
        });
        inputRow.addView(input, Ui.lp(0, Ui.dp(c, 38), 1f));

        searchBtn = Ui.action(c, "搜索", IconView.SEARCH, true);
        searchBtn.setMinHeight(Ui.dp(c, 38));
        searchBtn.setTextSize(13f);
        Ui.padding(searchBtn, 14, 0, 14, 0);
        searchBtn.setOnClickListener(v -> {
            hideIme();
            performSearch(input.getText().toString());
        });
        searchBtn.setOnKeyListener(this::upToNavKey);
        inputRow.addView(searchBtn, Ui.margin(-2, Ui.dp(c, 38), Ui.dp(c, 8), 0, 0, 0));
        leftDock.addView(inputRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));

        // 6×6 字母数字矩阵（最多 3 步直达任意字母）
        TextView firstKey = null;
        for (int r = 0; r < 6; r++) {
            LinearLayout kr = Ui.row(c);
            for (int col = 0; col < 6; col++) {
                final String ch = MATRIX_KEYS[r * 6 + col];
                TextView kb = makeKeyBtn(c, ch);
                kb.setOnClickListener(v -> appendChar(ch));
                LinearLayout.LayoutParams klp = Ui.lp(0, Ui.dp(c, 34), 1f);
                if (col > 0) klp.leftMargin = Ui.dp(c, 5);
                kr.addView(kb, klp);
                if (firstKey == null) firstKey = kb;
            }
            leftDock.addView(kr, Ui.margin(-1, -2, 0, r == 0 ? 0 : Ui.dp(c, 5), 0, 0));
        }
        firstKeyBtn = firstKey;

        // 底部功能键：退格 / 清空 / 空格 / 手机扫码输入
        LinearLayout utilRow = Ui.row(c);
        TextView bkBtn = makeKeyBtn(c, "退格");
        bkBtn.setOnClickListener(v -> backspaceChar());
        utilRow.addView(bkBtn, Ui.lp(0, Ui.dp(c, 35), 1f));

        TextView clrBtn = makeKeyBtn(c, "清空");
        clrBtn.setOnClickListener(v -> input.setText(""));
        LinearLayout.LayoutParams clp = Ui.lp(0, Ui.dp(c, 35), 1f);
        clp.leftMargin = Ui.dp(c, 5);
        utilRow.addView(clrBtn, clp);

        TextView spBtn = makeKeyBtn(c, "空格");
        spBtn.setOnClickListener(v -> appendChar(" "));
        LinearLayout.LayoutParams slp = Ui.lp(0, Ui.dp(c, 35), 1f);
        slp.leftMargin = Ui.dp(c, 5);
        utilRow.addView(spBtn, slp);
        leftDock.addView(utilRow, Ui.margin(-1, -2, 0, Ui.dp(c, 6), 0, Ui.dp(c, 8)));

        qrModalBtn = Ui.action(c, "手机扫码中文输入 / 链接直投", IconView.SHARE, false);
        qrModalBtn.setMinHeight(Ui.dp(c, 36));
        qrModalBtn.setTextSize(12.5f);
        qrModalBtn.setGravity(Gravity.CENTER);
        qrModalBtn.setOnClickListener(v -> openPhoneQrDialog());
        leftDock.addView(qrModalBtn, Ui.lp(-1, Ui.dp(c, 36)));

        // 右栏：最近搜索 + 2×5 全站实时热搜一屏矩阵
        LinearLayout rightStage = Ui.column(c);
        discoveryStage.addView(rightStage, Ui.lp(0, -1, 1f));

        historyBox = Ui.column(c);
        historyBox.setVisibility(GONE);
        LinearLayout histHead = Ui.row(c);
        histHead.addView(Ui.bold(c, "最近搜索", 14f, Ui.TEXT_2), Ui.lp(0, -2, 1f));
        TextView clearHistBtn = Ui.action(c, "清空", IconView.TRASH, false);
        clearHistBtn.setMinHeight(Ui.dp(c, 30));
        clearHistBtn.setTextSize(11.5f);
        Ui.padding(clearHistBtn, 11, 0, 11, 0);
        clearHistBtn.setOnKeyListener(this::upToNavKey);
        clearHistBtn.setOnClickListener(v -> {
            App.get().store().clearSearchHistory();
            refreshHistoryChips();
        });
        histHead.addView(clearHistBtn, Ui.lp(-2, Ui.dp(c, 30)));
        historyBox.addView(histHead, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 7)));

        historyRow = Ui.row(c);
        historyBox.addView(historyRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));
        rightStage.addView(historyBox);

        rightStage.addView(Ui.bold(c, "全站实时热搜", 15f, Ui.TEXT),
                Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));

        hotGridCol = Ui.column(c);
        rightStage.addView(hotGridCol, Ui.lp(-1, 0, 1f));

        // ==================== 状态二：纯净搜索结果舞台 ====================
        resultsStage = Ui.column(c);
        resultsStage.setClipChildren(false);
        resultsStage.setClipToPadding(false);
        Ui.padding(resultsStage, 38, 10, 38, 16);
        resultsStage.setVisibility(GONE);
        addView(resultsStage, new LayoutParams(-1, -1));

        LinearLayout resBar = Ui.row(c);
        backToInputBtn = Ui.action(c, "修改搜索词", IconView.BACK, true);
        backToInputBtn.setMinHeight(Ui.dp(c, 36));
        backToInputBtn.setTextSize(13f);
        Ui.padding(backToInputBtn, 14, 0, 15, 0);
        backToInputBtn.setMaxWidth(Ui.dp(c, 260));
        backToInputBtn.setOnClickListener(v -> switchToDiscoveryMode());
        backToInputBtn.setOnKeyListener(this::resBarKey);
        resBar.addView(backToInputBtn, Ui.margin(-2, Ui.dp(c, 36), 0, 0, Ui.dp(c, 14), 0));

        for (int i = 0; i < RESULT_TABS.length; i++) {
            final int idx = i;
            TextView tb = Ui.action(c, RESULT_TABS[i], -1, i == 0);
            tb.setMinHeight(Ui.dp(c, 36));
            tb.setTextSize(13f);
            Ui.padding(tb, 15, 0, 15, 0);
            tb.setOnClickListener(v -> {
                typeIdx = idx;
                for (int k = 0; k < typeBtns.length; k++) Ui.setSelectedState(typeBtns[k], k == typeIdx);
                if (!activeKeyword.isEmpty()) performSearch(activeKeyword);
            });
            tb.setOnKeyListener(this::resBarKey);
            typeBtns[i] = tb;
            resBar.addView(tb, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 7), 0, 0, 0));
        }

        resBar.addView(new View(c), Ui.lp(0, 1, 1f));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        resBar.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.text(c, "", 12f, Ui.TEXT_3, true);
        resBar.addView(pageInfoText, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 10), 0));

        TextView resQrBtn = Ui.action(c, "手机扫码", IconView.SHARE, false);
        resQrBtn.setMinHeight(Ui.dp(c, 36));
        resQrBtn.setTextSize(12.5f);
        Ui.padding(resQrBtn, 13, 0, 13, 0);
        resQrBtn.setOnClickListener(v -> openPhoneQrDialog());
        resQrBtn.setOnKeyListener(this::resBarKey);
        resBar.addView(resQrBtn, Ui.lp(-2, Ui.dp(c, 36)));

        resultsStage.addView(resBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (card.payload instanceof VideoItem) {
                VideoPlayerActivity.openFeed(getContext(), videoResults, index,
                        VideoPlayerActivity.FeedContext.search(activeKeyword, searchPage));
            } else if (card.payload instanceof PgcSeason) {
                PgcSeason s = (PgcSeason) card.payload;
                PgcDetailActivity.open(getContext(), s.seasonId, 0L, s.title);
            } else if (card.payload instanceof LiveRoom) {
                LivePlayerActivity.openList(getContext(), liveResults, index);
            } else if (card.payload instanceof UserProfile) {
                UserProfile u = (UserProfile) card.payload;
                UpSpaceActivity.open(getContext(), u.mid, u.name, u.avatar);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!searchLoading && searchHasMore && !activeKeyword.isEmpty()) {
                loadSearchPage(false);
            }
        });
        grid.setOnExitTop(() -> Ui.forceFocus(typeBtns[typeIdx]));
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (totalItems > 0) {
                pageInfoText.setText(curPage + " / " + totalPages + (searchHasMore ? "+" : "") + " 页 · 已载 " + totalItems + " 条");
            }
        });
        resultsStage.addView(grid, Ui.lp(-1, 0, 1f));

        refreshHistoryChips();
    }

    private static TextView makeKeyBtn(Context c, String label) {
        TextView b = Ui.action(c, label, -1, false);
        b.setMinHeight(Ui.dp(c, 34));
        b.setTextSize(12.5f);
        b.setGravity(Gravity.CENTER);
        Ui.padding(b, 0, 0, 0, 0);
        return b;
    }

    private void appendChar(String s) {
        String cur = input.getText().toString();
        input.setText(cur + s);
        input.setSelection(input.getText().length());
    }

    private void backspaceChar() {
        String cur = input.getText().toString();
        if (!cur.isEmpty()) {
            input.setText(cur.substring(0, cur.length() - 1));
            input.setSelection(input.getText().length());
        }
    }

    private void openPhoneQrDialog() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        if (act == null) return;
        String url = ShareHub.get() != null ? ShareHub.get().searchUrl()
                : ("http://" + ShareHub.lanIp() + ":8899/search");
        ShareDialog.show(act, "手机连同一 Wi-Fi 扫码：输入中文搜索词或粘贴 B站分享链接即刻投屏", url, url);
    }

    private boolean upToNavKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        return false;
    }

    private boolean resBarKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && grid.size() > 0) {
            grid.focusFirst();
            return true;
        }
        return false;
    }

    public boolean handleBack() {
        if (inResultsMode) {
            switchToDiscoveryMode();
            return true;
        }
        return false;
    }

    private void switchToDiscoveryMode() {
        inResultsMode = false;
        resultsStage.setVisibility(GONE);
        discoveryStage.setVisibility(VISIBLE);
        refreshHistoryChips();
        if (firstKeyBtn != null) Ui.forceFocus(firstKeyBtn);
        else Ui.forceFocus(searchBtn);
    }

    private void switchToResultsMode(String kw) {
        inResultsMode = true;
        discoveryStage.setVisibility(GONE);
        resultsStage.setVisibility(VISIBLE);
        backToInputBtn.setText("重新输入：「" + kw + "」");
    }

    private void refreshHistoryChips() {
        Context c = getContext();
        historyRow.removeAllViews();
        List<String> hist = App.get().store().searchHistory();
        if (hist.isEmpty()) {
            historyBox.setVisibility(GONE);
            return;
        }
        historyBox.setVisibility(VISIBLE);
        int lim = Math.min(5, hist.size());
        for (int i = 0; i < lim; i++) {
            final String kw = hist.get(i);
            TextView chip = Ui.action(c, kw, -1, false);
            chip.setMinHeight(Ui.dp(c, 34));
            chip.setTextSize(12.5f);
            chip.setMaxWidth(Ui.dp(c, 120));
            Ui.padding(chip, 13, 0, 13, 0);
            chip.setOnKeyListener(this::upToNavKey);
            chip.setOnClickListener(v -> performSearch(kw));
            historyRow.addView(chip, Ui.margin(-2, Ui.dp(c, 34), i == 0 ? 0 : Ui.dp(c, 7), 0, 0, 0));
        }
    }

    private void ensureHotKeywords() {
        if (hotLoaded || hotLoading) return;
        hotLoading = true;
        Context ctx = getContext();
        if (hotGridCol.getChildCount() == 0) {
            hotGridCol.addView(Ui.text(ctx, "正在同步全站实时热搜…", 13f, Ui.TEXT_3, false),
                    Ui.margin(-2, -2, 0, Ui.dp(ctx, 8), 0, 0));
        }
        Async.run(() -> App.get().api().hotSearchKeywords(), (kws, err) -> {
            hotLoading = false;
            Context c = getContext();
            hotGridCol.removeAllViews();
            if (kws == null || kws.isEmpty()) {
                TextView retry = Ui.action(c, "刷新实时热搜", IconView.REFRESH, false);
                retry.setMinHeight(Ui.dp(c, 36));
                retry.setTextSize(12.5f);
                Ui.padding(retry, 14, 0, 14, 0);
                retry.setOnClickListener(v -> ensureHotKeywords());
                hotGridCol.addView(retry, Ui.margin(-2, Ui.dp(c, 36), 0, Ui.dp(c, 8), 0, 0));
                return;
            }
            hotLoaded = true;
            int lim = Math.min(10, kws.size());
            LinearLayout row = null;
            for (int i = 0; i < lim; i++) {
                if (i % 2 == 0) {
                    row = Ui.row(c);
                    hotGridCol.addView(row, Ui.margin(-1, -2, 0, i == 0 ? 0 : Ui.dp(c, 8), 0, 0));
                }
                final String kw = kws.get(i);
                final int rank = i + 1;
                View card = makeHotRankItem(c, rank, kw);
                if (i < 2 && historyBox.getVisibility() == GONE) {
                    card.setOnKeyListener(this::upToNavKey);
                }
                LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(c, 42), 1f);
                if (i % 2 == 1) lp.leftMargin = Ui.dp(c, 10);
                row.addView(card, lp);
            }
        });
    }

    private View makeHotRankItem(Context c, final int rank, final String kw) {
        LinearLayout item = Ui.row(c);
        item.setFocusable(true);
        item.setClickable(true);
        Ui.disableDefaultHighlight(item);
        Ui.padding(item, 14, 0, 14, 0);
        item.setBackground(Ui.round(c, Ui.SURFACE, 11));

        final int rankColor = rank == 1 ? Ui.BILI_PINK : (rank == 2 ? Ui.GOLD : (rank == 3 ? Ui.CYAN : Ui.TEXT_4));
        final TextView num = Ui.bold(c, String.valueOf(rank), 14f, rankColor);
        num.setMinWidth(Ui.dp(c, 22));
        item.addView(num);

        final TextView label = Ui.ellipsis(c, kw, 13.5f, Ui.TEXT, 1);
        item.addView(label, Ui.lp(0, -2, 1f));

        item.setOnFocusChangeListener((v, has) -> {
            item.setBackground(has ? Ui.round(c, Ui.FOCUS_FILL, 11) : Ui.round(c, Ui.SURFACE, 11));
            num.setTextColor(has ? Ui.ON_FOCUS : rankColor);
            label.setTextColor(has ? Ui.ON_FOCUS : Ui.TEXT);
            label.getPaint().setFakeBoldText(has);
            label.invalidate();
        });
        item.setOnClickListener(v -> performSearch(kw));
        return item;
    }

    public void triggerExternalSearch(String kw) {
        performSearch(kw);
    }

    public void performSearch(String rawKeyword) {
        if (rawKeyword == null) return;
        final String kw = rawKeyword.trim();
        if (kw.isEmpty()) return;
        input.setText(kw);
        input.setSelection(kw.length());
        App.get().store().addSearchHistory(kw);

        Store.ShareEntry direct = ShareHub.parseShareText(kw);
        if (direct != null && (kw.startsWith("BV") || kw.startsWith("bv")
                || kw.startsWith("ep") || kw.startsWith("ss") || kw.contains("bilibili.com") || kw.contains("b23.tv"))) {
            if ("video".equals(direct.targetType)) {
                VideoItem v = new VideoItem();
                v.bvid = direct.id;
                v.title = direct.title;
                VideoPlayerActivity.openSingle(getContext(), v);
                return;
            } else if ("pgc_ss".equals(direct.targetType)) {
                try { PgcDetailActivity.open(getContext(), Long.parseLong(direct.id), 0L, ""); return; } catch (Exception ignored) {}
            } else if ("pgc_ep".equals(direct.targetType)) {
                try { PgcDetailActivity.open(getContext(), 0L, Long.parseLong(direct.id), ""); return; } catch (Exception ignored) {}
            }
        }

        activeKeyword = kw;
        switchToResultsMode(kw);
        loadSearchPage(true);
    }

    private void loadSearchPage(final boolean reset) {
        if (searchLoading && !reset) return;
        final String kw = activeKeyword;
        if (kw == null || kw.isEmpty()) return;

        searchLoading = true;
        final int seq = ++searchSeq;
        final int mode = typeIdx;
        if (reset) {
            searchPage = 1;
            searchHasMore = true;
            grid.clear();
            pageInfoText.setText("搜索中…");
            grid.setMode(mode == 1 ? CardGrid.MODE_POSTER_3_4 : CardGrid.MODE_LANDSCAPE_16_9);
        }
        final int page = searchPage;
        spinner.setVisibility(VISIBLE);

        Async.run(() -> {
            if (mode == 0) return App.get().api().searchVideos(kw, page);
            if (mode == 1) return App.get().api().searchPgc(kw, page);
            if (mode == 2) return App.get().api().searchLive(kw, page);
            return App.get().api().searchUsers(kw, page);
        }, (res, err) -> {
            if (seq != searchSeq) return;
            searchLoading = false;
            spinner.setVisibility(GONE);
            if (res == null || ((List<?>) res).isEmpty()) {
                searchHasMore = false;
                if (reset) {
                    grid.clear();
                    pageInfoText.setText("未找到相关" + RESULT_TABS[mode]);
                    Ui.forceFocus(backToInputBtn);
                }
                return;
            }
            searchPage = page + 1;
            List<CardGrid.Card> cards = new ArrayList<>();
            if (mode == 0) {
                if (reset) videoResults.clear();
                Set<String> seen = new HashSet<>();
                for (VideoItem ev : videoResults) ev.registerKeys(seen);
                for (Object o : (List<?>) res) {
                    VideoItem v = (VideoItem) o;
                    if (v != null && !v.canonicalId().isEmpty() && !v.matchesAnyKey(seen)) {
                        v.registerKeys(seen);
                        videoResults.add(v);
                        cards.add(CardGrid.Card.fromVideo(v));
                    }
                }
            } else if (mode == 1) {
                if (reset) pgcResults.clear();
                Set<Long> seen = new HashSet<>();
                for (PgcSeason es : pgcResults) seen.add(es.seasonId);
                for (Object o : (List<?>) res) {
                    PgcSeason s = (PgcSeason) o;
                    if (s != null && s.seasonId > 0 && seen.add(s.seasonId)) {
                        pgcResults.add(s);
                        cards.add(CardGrid.Card.fromPgc(s));
                    }
                }
            } else if (mode == 2) {
                if (reset) liveResults.clear();
                Set<Long> seen = new HashSet<>();
                for (LiveRoom er : liveResults) seen.add(er.roomId);
                for (Object o : (List<?>) res) {
                    LiveRoom r = (LiveRoom) o;
                    if (r != null && r.roomId > 0 && seen.add(r.roomId)) {
                        liveResults.add(r);
                        cards.add(CardGrid.Card.fromLive(r));
                    }
                }
            } else {
                if (reset) userResults.clear();
                Set<Long> seen = new HashSet<>();
                for (UserProfile eu : userResults) seen.add(eu.mid);
                for (Object o : (List<?>) res) {
                    UserProfile u = (UserProfile) o;
                    if (u == null || u.mid <= 0 || !seen.add(u.mid)) continue;
                    userResults.add(u);
                    CardGrid.Card c = new CardGrid.Card();
                    c.id = "up" + u.mid;
                    c.cover = u.fixAvatar();
                    c.title = u.name + (u.level > 0 ? (" · Lv." + u.level) : "");
                    c.topBadge = "UP主";
                    c.bottomBadge = VideoItem.formatCount(u.follower) + "粉丝";
                    c.subtitle = u.archiveCount + "个投稿";
                    c.payload = u;
                    cards.add(c);
                }
            }
            if (cards.isEmpty()) {
                searchHasMore = false;
                return;
            }
            if (reset) {
                grid.setData(cards);
                grid.post(grid::focusFirst);
            } else {
                grid.append(cards);
            }
        });
    }

    private void hideIme() {
        try {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onShow() {
        refreshHistoryChips();
        ensureHotKeywords();
        if (inResultsMode) {
            grid.refreshProgress();
        }
    }

    @Override
    public boolean focusFirst() {
        if (inResultsMode) {
            if (grid.size() > 0 && grid.focusFirst()) return true;
            return Ui.forceFocus(backToInputBtn);
        }
        if (firstKeyBtn != null) return Ui.forceFocus(firstKeyBtn);
        return Ui.forceFocus(searchBtn);
    }
}

package tv.bilibili.lite.ui.page;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「热门」固定视口舞台（支持子榜单焦点悬停 120ms 自动切榜、干净清场与错误居中重试卡）。
 */
public final class HotPage extends ShellPage {
    private static final String[] SUB_TABS = {
            "综合热门", "全站榜", "每周必看", "入站必刷",
            "动画榜", "游戏榜", "知识榜", "科技榜", "影视榜", "音乐榜", "鬼畜榜"
    };
    private static final int[] RANK_RIDS = {
            -1, 0, -2, -3,
            1, 4, 36, 188, 181, 3, 119
    };
    private static final int PRIMARY_COUNT = 4;

    private final TextView[] primaryBtns = new TextView[PRIMARY_COUNT];
    private final TextView regionRankBtn;
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final FrameLayout emptyHost;
    private final CardGrid grid;

    private TextView emptyRetryBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int tabIdx = 0;
    private int pendingHoverTab = -1;
    private final Runnable commitHoverTabTask = () -> {
        if (pendingHoverTab >= 0 && pendingHoverTab != tabIdx) {
            selectSubTab(pendingHoverTab, false);
        }
        pendingHoverTab = -1;
    };

    private final List<VideoItem> videos = new ArrayList<>();
    private final SparseArray<List<VideoItem>> tabCache = new SparseArray<>();
    private final SparseIntArray tabNextPage = new SparseIntArray();
    private int nextPage = 1;
    private boolean hasMore = true;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;

    public HotPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);

        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 38, 10, 38, 16);
        addView(col, new LayoutParams(-1, -1));

        LinearLayout subBar = Ui.row(c);
        for (int i = 0; i < PRIMARY_COUNT; i++) {
            final int idx = i;
            TextView b = Ui.action(c, SUB_TABS[i], i == 0 ? IconView.HOT : -1, i == 0);
            b.setMinHeight(Ui.dp(c, 36));
            b.setTextSize(13f);
            Ui.padding(b, 15, 0, 15, 0);
            final View.OnFocusChangeListener baseFocus = b.getOnFocusChangeListener();
            b.setOnFocusChangeListener((v, has) -> {
                if (baseFocus != null) baseFocus.onFocusChange(v, has);
                if (has && tabIdx != idx) {
                    pendingHoverTab = idx;
                    handler.removeCallbacks(commitHoverTabTask);
                    handler.postDelayed(commitHoverTabTask, 120L);
                }
            });
            b.setOnClickListener(v -> {
                handler.removeCallbacks(commitHoverTabTask);
                pendingHoverTab = -1;
                if (tabIdx == idx) refresh();
                else selectSubTab(idx, false);
            });
            b.setOnKeyListener(this::subBarKey);
            primaryBtns[i] = b;
            subBar.addView(b, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 8), 0, 0, 0));
        }

        regionRankBtn = Ui.action(c, "分区榜单 ▾", -1, false);
        regionRankBtn.setMinHeight(Ui.dp(c, 36));
        regionRankBtn.setTextSize(13f);
        Ui.padding(regionRankBtn, 15, 0, 15, 0);
        final View.OnFocusChangeListener rbFocus = regionRankBtn.getOnFocusChangeListener();
        regionRankBtn.setOnFocusChangeListener((v, has) -> {
            if (rbFocus != null) rbFocus.onFocusChange(v, has);
            if (has) {
                handler.removeCallbacks(commitHoverTabTask);
                pendingHoverTab = -1;
            }
        });
        regionRankBtn.setOnClickListener(v -> openRegionRankDialog());
        regionRankBtn.setOnKeyListener(this::subBarKey);
        subBar.addView(regionRankBtn, Ui.margin(-2, Ui.dp(c, 36), Ui.dp(c, 8), 0, 0, 0));

        subBar.addView(new View(c), Ui.lp(0, 1, 1f));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        subBar.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.text(c, "", 12f, Ui.TEXT_3, true);
        subBar.addView(pageInfoText, Ui.lp(-2, -2));

        col.addView(subBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        FrameLayout stageFrame = new FrameLayout(c);
        stageFrame.setClipChildren(false);
        stageFrame.setClipToPadding(false);
        col.addView(stageFrame, Ui.lp(-1, 0, 1f));

        emptyHost = new FrameLayout(c);
        emptyHost.setVisibility(GONE);
        stageFrame.addView(emptyHost, new FrameLayout.LayoutParams(-1, -1));

        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                int code = RANK_RIDS[tabIdx];
                VideoPlayerActivity.FeedContext ctx;
                if (code == -1) {
                    ctx = VideoPlayerActivity.FeedContext.popular(nextPage);
                } else if (code == -2) {
                    ctx = VideoPlayerActivity.FeedContext.weekly(nextPage);
                } else if (code > 0) {
                    ctx = VideoPlayerActivity.FeedContext.region(code, Math.max(1, nextPage - 1));
                } else {
                    ctx = VideoPlayerActivity.FeedContext.popular(Math.max(1, nextPage - 1));
                }
                VideoPlayerActivity.openFeed(getContext(), videos, index, ctx);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && hasMore) {
                load(false);
            }
        });
        grid.setOnExitTop(() -> Ui.forceFocus(tabIdx < PRIMARY_COUNT ? primaryBtns[tabIdx] : regionRankBtn));
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (!loading && totalItems > 0) {
                pageInfoText.setText(SUB_TABS[tabIdx] + " · " + curPage + "/" + totalPages + (hasMore ? "+" : "") + " 页");
            }
        });
        stageFrame.addView(grid, new FrameLayout.LayoutParams(-1, -1));
    }

    private boolean subBarKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            handler.removeCallbacks(commitHoverTabTask);
            pendingHoverTab = -1;
            if (host != null) host.focusTopNav();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (pendingHoverTab >= 0 && pendingHoverTab != tabIdx) {
                handler.removeCallbacks(commitHoverTabTask);
                int target = pendingHoverTab;
                pendingHoverTab = -1;
                selectSubTab(target, false);
            }
            if (grid.getVisibility() == VISIBLE && grid.size() > 0) {
                grid.focusFirst();
                return true;
            }
            if (emptyHost.getVisibility() == VISIBLE && emptyRetryBtn != null) {
                Ui.forceFocus(emptyRetryBtn);
                return true;
            }
        }
        return false;
    }

    private void openRegionRankDialog() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        if (act == null) return;
        int extra = SUB_TABS.length - PRIMARY_COUNT;
        String[] labels = new String[extra];
        int sel = -1;
        for (int i = 0; i < extra; i++) {
            labels[i] = SUB_TABS[PRIMARY_COUNT + i];
            if (tabIdx == PRIMARY_COUNT + i) sel = i;
        }
        TvDialog.choose(act, "选择分区排行榜", null, labels, sel, regionRankBtn,
                pick -> selectSubTab(PRIMARY_COUNT + pick, false));
    }

    private void selectSubTab(int idx, boolean force) {
        tabIdx = idx;
        for (int i = 0; i < PRIMARY_COUNT; i++) Ui.setSelectedState(primaryBtns[i], i == tabIdx);
        boolean inExtra = tabIdx >= PRIMARY_COUNT;
        regionRankBtn.setText(inExtra ? (SUB_TABS[tabIdx] + " ▾") : "分区榜单 ▾");
        Ui.setSelectedState(regionRankBtn, inExtra);

        List<VideoItem> cached = force ? null : tabCache.get(idx);
        if (cached != null && !cached.isEmpty()) {
            reqVersion++;
            loading = false;
            hasMore = true;
            nextPage = Math.max(2, tabNextPage.get(idx, 2));
            spinner.setVisibility(GONE);
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            videos.clear();
            videos.addAll(cached);
            List<CardGrid.Card> cards = new ArrayList<>(cached.size());
            for (VideoItem v : cached) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
            return;
        }
        load(true);
    }

    private void showErrorState() {
        emptyHost.removeAllViews();
        TextView[] holder = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(getContext(), IconView.HOT,
                "「" + SUB_TABS[tabIdx] + "」加载失败",
                "请检查网络连接后按确认键重试", "重新加载", IconView.REFRESH, () -> load(true), holder);
        emptyRetryBtn = holder[0];
        if (emptyRetryBtn != null) {
            emptyRetryBtn.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    Ui.forceFocus(tabIdx < PRIMARY_COUNT ? primaryBtns[tabIdx] : regionRankBtn);
                    return true;
                }
                return false;
            });
        }
        emptyHost.addView(card, new FrameLayout.LayoutParams(Ui.dp(getContext(), 430), -2, Gravity.CENTER));
        emptyHost.setVisibility(VISIBLE);
        grid.setVisibility(GONE);
    }

    @Override
    public void onShow() {
        if (!initialized) {
            initialized = true;
            load(true);
        } else {
            grid.refreshProgress();
        }
    }

    @Override
    public void onHide() {
        handler.removeCallbacks(commitHoverTabTask);
        pendingHoverTab = -1;
    }

    @Override
    public void refresh() {
        tabCache.remove(tabIdx);
        load(true);
    }

    private void load(final boolean reset) {
        if (loading && !reset) return;
        loading = true;
        final int ver = ++reqVersion;
        final int targetTab = tabIdx;
        if (reset) {
            nextPage = 1;
            hasMore = true;
            videos.clear();
            grid.clear();
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            pageInfoText.setText("正在加载" + SUB_TABS[targetTab] + "…");
        }
        spinner.setVisibility(VISIBLE);

        final int code = RANK_RIDS[targetTab];
        final int page = nextPage;
        Async.run(() -> {
            if (code == -1) return App.get().api().popularFeed(page);
            if (code == -2) return App.get().api().weeklyMustWatch(page);
            if (code == -3) {
                return page == 1 ? App.get().api().preciousMustWatch() : App.get().api().popularFeed(page - 1);
            }
            if (code == 0) {
                return page == 1 ? App.get().api().rankingFeed(0) : App.get().api().popularFeed(page - 1);
            }
            return page == 1 ? App.get().api().rankingFeed(code) : App.get().api().regionFeed(code, page - 1);
        }, (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                hasMore = false;
                if (reset && videos.isEmpty()) {
                    pageInfoText.setText("");
                    showErrorState();
                }
                return;
            }
            nextPage = page + 1;
            tabNextPage.put(targetTab, nextPage);
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            if (reset) {
                videos.clear();
                Set<String> dedup = new HashSet<>();
                List<CardGrid.Card> cards = new ArrayList<>(list.size());
                for (VideoItem v : list) {
                    if (v != null && !v.canonicalId().isEmpty() && !v.matchesAnyKey(dedup)) {
                        v.registerKeys(dedup);
                        videos.add(v);
                        cards.add(CardGrid.Card.fromVideo(v));
                    }
                }
                grid.setData(cards);
            } else {
                Set<String> existing = new HashSet<>();
                for (VideoItem v : videos) if (v != null) v.registerKeys(existing);
                List<CardGrid.Card> cards = new ArrayList<>(list.size());
                for (VideoItem v : list) {
                    if (v != null && !v.canonicalId().isEmpty() && !v.matchesAnyKey(existing)) {
                        v.registerKeys(existing);
                        videos.add(v);
                        cards.add(CardGrid.Card.fromVideo(v));
                    }
                }
                if (cards.isEmpty()) {
                    // 当前页与榜单Top100完全重合时，自动跨页再探一页
                    if (page <= 3) load(false);
                    return;
                }
                grid.append(cards);
            }
            tabCache.put(targetTab, new ArrayList<>(videos));
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.getVisibility() == VISIBLE && grid.size() > 0 && grid.focusFirst()) return true;
        if (emptyHost.getVisibility() == VISIBLE && emptyRetryBtn != null) return Ui.forceFocus(emptyRetryBtn);
        return Ui.forceFocus(tabIdx < PRIMARY_COUNT ? primaryBtns[tabIdx] : regionRankBtn);
    }
}

package tv.bilibili.lite.ui.page;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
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
import java.util.List;
import java.util.Set;

/**
 * 首页「推荐」固定视口舞台：
 * - 顶部分区胶囊支持遥控器焦点悬停 120ms 自动切分区（与主导航体验完全一致），点击已选分区即刻换新；
 * - 切分区时干净清场并展示加载/错误居中重试卡，彻底杜绝旧分区卡片残留。
 */
public final class HomePage extends ShellPage {
    private static final String[] CAT_NAMES = {
            "推荐", "动画", "游戏", "知识", "科技", "影视", "音乐",
            "美食", "鬼畜", "生活", "运动"
    };
    private static final int[] CAT_RIDS = {
            0, 1, 4, 36, 188, 181, 3,
            211, 119, 160, 234
    };
    private static final int PRIMARY_COUNT = 7;

    private final TextView[] primaryBtns = new TextView[PRIMARY_COUNT];
    private final TextView moreCatBtn;
    private final TextView refreshBtn;
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final FrameLayout stageFrame;
    private final FrameLayout emptyHost;
    private final CardGrid grid;

    private TextView emptyRetryBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int catIndex = 0;
    private int pendingHoverCat = -1;
    private final Runnable commitHoverCatTask = () -> {
        if (pendingHoverCat >= 0 && pendingHoverCat != catIndex) {
            selectCategory(pendingHoverCat, false);
        }
        pendingHoverCat = -1;
    };

    private final List<VideoItem> videos = new ArrayList<>();
    private final SparseArray<List<VideoItem>> categoryCache = new SparseArray<>();
    private int nextPage = 1;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;
    private int boundSession = -1;

    public HomePage(Context c, ShellHost host) {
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
            TextView chip = makeSubChip(c, CAT_NAMES[i], i == 0);
            final View.OnFocusChangeListener baseFocus = chip.getOnFocusChangeListener();
            chip.setOnFocusChangeListener((v, has) -> {
                if (baseFocus != null) baseFocus.onFocusChange(v, has);
                if (has && catIndex != idx) {
                    pendingHoverCat = idx;
                    handler.removeCallbacks(commitHoverCatTask);
                    handler.postDelayed(commitHoverCatTask, 120L);
                }
            });
            chip.setOnClickListener(v -> {
                handler.removeCallbacks(commitHoverCatTask);
                pendingHoverCat = -1;
                if (catIndex == idx) refresh();
                else selectCategory(idx, false);
            });
            chip.setOnKeyListener(this::subBarKey);
            primaryBtns[i] = chip;
            subBar.addView(chip, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 7), 0, 0, 0));
        }

        moreCatBtn = makeSubChip(c, "更多分区 ▾", false);
        final View.OnFocusChangeListener moreBaseFocus = moreCatBtn.getOnFocusChangeListener();
        moreCatBtn.setOnFocusChangeListener((v, has) -> {
            if (moreBaseFocus != null) moreBaseFocus.onFocusChange(v, has);
            if (has) {
                handler.removeCallbacks(commitHoverCatTask);
                pendingHoverCat = -1;
            }
        });
        moreCatBtn.setOnClickListener(v -> openMoreCategoriesDialog());
        moreCatBtn.setOnKeyListener(this::subBarKey);
        subBar.addView(moreCatBtn, Ui.margin(-2, Ui.dp(c, 36), Ui.dp(c, 7), 0, 0, 0));

        subBar.addView(new View(c), Ui.lp(0, 1, 1f));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        subBar.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.text(c, "", 12f, Ui.TEXT_3, true);
        subBar.addView(pageInfoText, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 10), 0));

        refreshBtn = Ui.action(c, "换一换", IconView.REFRESH, false);
        refreshBtn.setMinHeight(Ui.dp(c, 36));
        Ui.padding(refreshBtn, 14, 0, 15, 0);
        refreshBtn.setTextSize(13f);
        refreshBtn.setOnClickListener(v -> refresh());
        refreshBtn.setOnKeyListener(this::subBarKey);
        subBar.addView(refreshBtn, Ui.lp(-2, Ui.dp(c, 36)));

        col.addView(subBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        stageFrame = new FrameLayout(c);
        stageFrame.setClipChildren(false);
        stageFrame.setClipToPadding(false);
        col.addView(stageFrame, Ui.lp(-1, 0, 1f));

        emptyHost = new FrameLayout(c);
        emptyHost.setVisibility(GONE);
        stageFrame.addView(emptyHost, new FrameLayout.LayoutParams(-1, -1));

        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                VideoPlayerActivity.openPlaylist(getContext(), videos, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading) loadData(false);
        });
        grid.setOnExitTop(() -> {
            if (catIndex < PRIMARY_COUNT) Ui.forceFocus(primaryBtns[catIndex]);
            else Ui.forceFocus(moreCatBtn);
        });
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (!loading && totalItems > 0) {
                pageInfoText.setText(CAT_NAMES[catIndex] + " · " + curPage + "/" + totalPages + " 页");
            }
        });
        stageFrame.addView(grid, new FrameLayout.LayoutParams(-1, -1));
    }

    private static TextView makeSubChip(Context c, String text, boolean selected) {
        TextView t = Ui.action(c, text, -1, selected);
        t.setMinHeight(Ui.dp(c, 36));
        t.setTextSize(13f);
        Ui.padding(t, 14, 0, 14, 0);
        return t;
    }

    private boolean subBarKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            handler.removeCallbacks(commitHoverCatTask);
            pendingHoverCat = -1;
            if (host != null) host.focusTopNav();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (pendingHoverCat >= 0 && pendingHoverCat != catIndex) {
                handler.removeCallbacks(commitHoverCatTask);
                int target = pendingHoverCat;
                pendingHoverCat = -1;
                selectCategory(target, false);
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

    private void openMoreCategoriesDialog() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        if (act == null) return;
        int extraCount = CAT_NAMES.length - PRIMARY_COUNT;
        String[] labels = new String[extraCount];
        int sel = -1;
        for (int i = 0; i < extraCount; i++) {
            labels[i] = CAT_NAMES[PRIMARY_COUNT + i];
            if (catIndex == PRIMARY_COUNT + i) sel = i;
        }
        TvDialog.choose(act, "选择更多内容分区", null, labels, sel, moreCatBtn,
                pick -> selectCategory(PRIMARY_COUNT + pick, false));
    }

    private void selectCategory(int idx, boolean forceReload) {
        if (idx < 0 || idx >= CAT_NAMES.length) return;
        catIndex = idx;
        paintCategoryChips();

        List<VideoItem> cached = forceReload ? null : categoryCache.get(idx);
        if (cached != null && !cached.isEmpty()) {
            reqVersion++;
            loading = false;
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
        loadData(true);
    }

    private void paintCategoryChips() {
        for (int i = 0; i < PRIMARY_COUNT; i++) {
            Ui.setSelectedState(primaryBtns[i], i == catIndex);
        }
        boolean inExtra = catIndex >= PRIMARY_COUNT;
        moreCatBtn.setText(inExtra ? (CAT_NAMES[catIndex] + " ▾") : "更多分区 ▾");
        Ui.setSelectedState(moreCatBtn, inExtra);
    }

    private void showErrorState(String msg) {
        emptyHost.removeAllViews();
        TextView[] holder = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(getContext(), IconView.REFRESH,
                "「" + CAT_NAMES[catIndex] + "」暂时无法加载",
                msg, "重新加载", IconView.REFRESH, () -> loadData(true), holder);
        emptyRetryBtn = holder[0];
        if (emptyRetryBtn != null) {
            emptyRetryBtn.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    Ui.forceFocus(catIndex < PRIMARY_COUNT ? primaryBtns[catIndex] : moreCatBtn);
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
        int curSession = App.get().api().sessionVersion();
        if (!initialized || curSession != boundSession) {
            initialized = true;
            boundSession = curSession;
            categoryCache.clear();
            loadData(true);
        } else {
            grid.refreshProgress();
        }
    }

    @Override
    public void onHide() {
        handler.removeCallbacks(commitHoverCatTask);
        pendingHoverCat = -1;
    }

    @Override
    public void refresh() {
        categoryCache.remove(catIndex);
        if (catIndex > 0) nextPage++;
        loadData(true);
    }

    private void loadData(final boolean reset) {
        if (loading && !reset) return;
        loading = true;
        final int ver = ++reqVersion;
        final int targetCat = catIndex;
        if (reset) {
            if (targetCat == 0) nextPage = 1;
            else if (nextPage > 5 || nextPage < 1) nextPage = 1;
            videos.clear();
            grid.clear();
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            pageInfoText.setText("正在加载" + CAT_NAMES[targetCat] + "…");
        }
        spinner.setVisibility(VISIBLE);

        final int rid = CAT_RIDS[targetCat];
        final int page = nextPage;
        final Set<String> seen = App.get().store().seenFeedIds();
        final int freshIdx = App.get().store().nextFreshIdx();

        Async.run(() -> {
            if (rid == 0) return App.get().api().recommendFeed(freshIdx, seen);
            return App.get().api().regionFeed(rid, page);
        }, (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                if (reset && videos.isEmpty()) {
                    pageInfoText.setText("");
                    showErrorState(err != null ? ("网络请求异常：" + err.getMessage()) : "当前分区暂时没有返回视频，请重试");
                }
                return;
            }
            nextPage++;
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (VideoItem v : list) cards.add(CardGrid.Card.fromVideo(v));
            if (reset) {
                videos.clear();
                videos.addAll(list);
                grid.setData(cards);
            } else {
                videos.addAll(list);
                grid.append(cards);
            }
            categoryCache.put(targetCat, new ArrayList<>(videos));
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.getVisibility() == VISIBLE && grid.size() > 0 && grid.focusFirst()) return true;
        if (emptyHost.getVisibility() == VISIBLE && emptyRetryBtn != null) return Ui.forceFocus(emptyRetryBtn);
        return Ui.forceFocus(catIndex < PRIMARY_COUNT ? primaryBtns[catIndex] : moreCatBtn);
    }
}

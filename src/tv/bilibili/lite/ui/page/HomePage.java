package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 首页「推荐」与全站核心分区页（同步网页版个性推荐 + 10 大分区最新投稿，支持无缝换一换与连续翻页）。
 */
public final class HomePage extends ShellPage {
    private static final String[] CAT_NAMES = {
            "个性推荐", "动画", "游戏", "知识", "科技数码", "影视", "音乐", "美食", "鬼畜", "生活", "运动"
    };
    private static final int[] CAT_RIDS = {
            0, 1, 4, 36, 188, 181, 3, 211, 119, 160, 234
    };

    private final FocusScrollView scroll;
    private final LinearLayout filterRow;
    private final TextView[] catBtns = new TextView[CAT_NAMES.length];
    private final TextView refreshBtn;
    private final ProgressBar spinner;
    private final TextView statusText;
    private final TextView retryBtn;
    private final CardGrid grid;

    private final List<VideoItem> videos = new ArrayList<>();
    private int catIndex = 0;
    private int nextPage = 1;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;
    private int boundSession = -1;

    public HomePage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        scroll = new FocusScrollView(c);
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 16, 44, 42);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));

        // 顶部子分区筛选栏 + 换一换按钮
        LinearLayout topBar = Ui.row(c);
        HorizontalScrollView chipScroll = new HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setClipToPadding(false);
        filterRow = Ui.row(c);
        for (int i = 0; i < CAT_NAMES.length; i++) {
            final int idx = i;
            TextView chip = Ui.action(c, CAT_NAMES[i], -1, i == 0);
            chip.setOnClickListener(v -> selectCategory(idx));
            chip.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (host != null) host.focusTopNav();
                    return true;
                }
                return false;
            });
            catBtns[i] = chip;
            filterRow.addView(chip, Ui.margin(-2, Ui.dp(c, 40), i == 0 ? 0 : Ui.dp(c, 8), 0, 0, 0));
        }
        chipScroll.addView(filterRow);
        topBar.addView(chipScroll, Ui.lp(0, -2, 1f));

        refreshBtn = Ui.action(c, "换一换", IconView.REFRESH, false);
        refreshBtn.setOnClickListener(v -> refresh());
        refreshBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (host != null) host.focusTopNav();
                return true;
            }
            return false;
        });
        topBar.addView(refreshBtn, Ui.margin(-2, Ui.dp(c, 40), Ui.dp(c, 12), 0, 0, 0));
        col.addView(topBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 16)));

        // 状态与重试层
        LinearLayout statusBox = Ui.row(c);
        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        statusBox.addView(spinner, Ui.margin(Ui.dp(c, 22), Ui.dp(c, 22), 0, 0, Ui.dp(c, 10), 0));
        statusText = Ui.text(c, "", 13.5f, Ui.TEXT_3, false);
        statusBox.addView(statusText, Ui.lp(-2, -2));
        retryBtn = Ui.action(c, "重试", IconView.REFRESH, true);
        retryBtn.setVisibility(GONE);
        retryBtn.setOnClickListener(v -> loadData(true));
        statusBox.addView(retryBtn, Ui.margin(-2, Ui.dp(c, 38), Ui.dp(c, 12), 0, 0, 0));
        col.addView(statusBox, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 8)));

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                VideoPlayerActivity.openPlaylist(getContext(), videos, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading) loadData(false);
        });
        col.addView(grid, Ui.lp(-1, -2));
    }

    private void selectCategory(int idx) {
        if (idx < 0 || idx >= CAT_NAMES.length) return;
        catIndex = idx;
        for (int i = 0; i < catBtns.length; i++) {
            Ui.setSelectedState(catBtns[i], i == catIndex);
        }
        loadData(true);
    }

    @Override
    public void onShow() {
        int curSession = App.get().api().sessionVersion();
        if (!initialized || curSession != boundSession) {
            initialized = true;
            boundSession = curSession;
            loadData(true);
        }
    }

    @Override
    public void refresh() {
        scroll.smoothScrollTo(0, 0);
        loadData(true);
    }

    private void loadData(final boolean reset) {
        if (loading && !reset) return;
        loading = true;
        final int ver = ++reqVersion;
        if (reset) {
            nextPage = 1;
        }
        spinner.setVisibility(VISIBLE);
        retryBtn.setVisibility(GONE);
        statusText.setText(reset ? ("正在加载" + CAT_NAMES[catIndex] + "…") : "正在加载更多…");

        final int rid = CAT_RIDS[catIndex];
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
                    statusText.setText(err != null ? ("加载失败：" + err.getMessage()) : "暂时没有更多推荐内容");
                    retryBtn.setVisibility(VISIBLE);
                } else {
                    statusText.setText("已加载 " + videos.size() + " 个视频");
                }
                return;
            }
            nextPage++;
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
            statusText.setText(CAT_NAMES[catIndex] + " · 已加载 " + videos.size() + " 个视频");
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(catBtns[catIndex]);
    }
}

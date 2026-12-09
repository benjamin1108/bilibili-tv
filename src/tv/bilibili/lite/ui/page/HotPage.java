package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.KeyEvent;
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

/**
 * 「热门」页：综合热门、全站排行榜 Top 100、每周必看、入站必刷 + 各核心分区排行榜。
 */
public final class HotPage extends ShellPage {
    private static final String[] SUB_TABS = {
            "综合热门", "全站排行榜", "每周必看", "入站必刷",
            "动画榜", "游戏榜", "知识榜", "科技榜", "影视榜", "音乐榜", "鬼畜榜"
    };
    private static final int[] RANK_RIDS = {
            -1, 0, -2, -3,
            1, 4, 36, 188, 181, 3, 119
    };

    private final FocusScrollView scroll;
    private final TextView[] tabBtns = new TextView[SUB_TABS.length];
    private final ProgressBar spinner;
    private final TextView statusText;
    private final CardGrid grid;

    private final List<VideoItem> videos = new ArrayList<>();
    private int tabIdx = 0;
    private int nextPage = 1;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;

    public HotPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        scroll = new FocusScrollView(c);
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 16, 44, 42);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));

        HorizontalScrollView chipScroll = new HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.row(c);
        for (int i = 0; i < SUB_TABS.length; i++) {
            final int idx = i;
            TextView b = Ui.action(c, SUB_TABS[i], i == 0 ? IconView.HOT : -1, i == 0);
            b.setOnClickListener(v -> selectSubTab(idx));
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (host != null) host.focusTopNav();
                    return true;
                }
                return false;
            });
            tabBtns[i] = b;
            row.addView(b, Ui.margin(-2, Ui.dp(c, 40), i == 0 ? 0 : Ui.dp(c, 8), 0, 0, 0));
        }
        chipScroll.addView(row);
        col.addView(chipScroll, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 16)));

        LinearLayout statusRow = Ui.row(c);
        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        statusRow.addView(spinner, Ui.margin(Ui.dp(c, 22), Ui.dp(c, 22), 0, 0, Ui.dp(c, 10), 0));
        statusText = Ui.text(c, "", 13.5f, Ui.TEXT_3, false);
        statusRow.addView(statusText);
        col.addView(statusRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 8)));

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                VideoPlayerActivity.openPlaylist(getContext(), videos, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && RANK_RIDS[tabIdx] == -1 && nextPage <= 8) {
                load(false);
            }
        });
        col.addView(grid, Ui.lp(-1, -2));
    }

    private void selectSubTab(int idx) {
        tabIdx = idx;
        for (int i = 0; i < tabBtns.length; i++) Ui.setSelectedState(tabBtns[i], i == tabIdx);
        load(true);
    }

    @Override
    public void onShow() {
        if (!initialized) {
            initialized = true;
            load(true);
        }
    }

    @Override
    public void refresh() {
        scroll.smoothScrollTo(0, 0);
        load(true);
    }

    private void load(final boolean reset) {
        if (loading && !reset) return;
        loading = true;
        final int ver = ++reqVersion;
        if (reset) nextPage = 1;
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在加载" + SUB_TABS[tabIdx] + "…");

        final int code = RANK_RIDS[tabIdx];
        final int page = nextPage;
        Async.run(() -> {
            if (code == -1) return App.get().api().popularFeed(page);
            if (code == -2) return App.get().api().weeklyMustWatch();
            if (code == -3) return App.get().api().preciousMustWatch();
            return App.get().api().rankingFeed(code);
        }, (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                if (reset) statusText.setText("暂无数据，请按确认键重试");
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
            statusText.setText(SUB_TABS[tabIdx] + " · 共 " + videos.size() + " 条");
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(tabBtns[tabIdx]);
    }
}

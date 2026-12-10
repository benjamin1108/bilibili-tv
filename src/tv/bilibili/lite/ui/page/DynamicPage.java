package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.BiliApi;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「动态」固定视口舞台：
 * - 未登录态：严格水平/垂直双居中引导卡片（适中宽度，杜绝全屏空黑框与标题偏左）；
 * - 已登录态：4×2 虚拟化投稿舞台 + 空动态/网络异常居中重试卡。
 */
public final class DynamicPage extends ShellPage {
    private final LinearLayout headerBar;
    private final FrameLayout centerStage;
    private final FrameLayout emptyHost;
    private final TextView refreshBtn;
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final CardGrid grid;

    private TextView activePromptBtn;
    private final List<VideoItem> videos = new ArrayList<>();
    private String nextOffset = "";
    private boolean hasMore = false;
    private boolean loading;
    private int boundSession = -1;

    public DynamicPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);

        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 38, 10, 38, 16);
        addView(col, new LayoutParams(-1, -1));

        headerBar = Ui.row(c);
        headerBar.addView(Ui.bold(c, "关注 UP 主最新投稿", 15.5f, Ui.TEXT), Ui.lp(0, -2, 1f));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        headerBar.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.text(c, "", 12f, Ui.TEXT_3, true);
        headerBar.addView(pageInfoText, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 10), 0));

        refreshBtn = Ui.action(c, "刷新", IconView.REFRESH, false);
        refreshBtn.setMinHeight(Ui.dp(c, 36));
        refreshBtn.setTextSize(13f);
        Ui.padding(refreshBtn, 14, 0, 15, 0);
        refreshBtn.setOnClickListener(v -> load(true));
        refreshBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (host != null) host.focusTopNav();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (grid.getVisibility() == VISIBLE && grid.size() > 0) grid.focusFirst();
                    else if (activePromptBtn != null) Ui.forceFocus(activePromptBtn);
                    return true;
                }
            }
            return false;
        });
        headerBar.addView(refreshBtn, Ui.lp(-2, Ui.dp(c, 36)));
        col.addView(headerBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        centerStage = new FrameLayout(c);
        centerStage.setClipChildren(false);
        centerStage.setClipToPadding(false);
        col.addView(centerStage, Ui.lp(-1, 0, 1f));

        emptyHost = new FrameLayout(c);
        emptyHost.setVisibility(GONE);
        centerStage.addView(emptyHost, new FrameLayout.LayoutParams(-1, -1));

        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                VideoPlayerActivity.openFeed(getContext(), videos, index,
                        VideoPlayerActivity.FeedContext.dynamic(hasMore ? nextOffset : ""));
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && hasMore && nextOffset != null && !nextOffset.isEmpty()) {
                load(false);
            }
        });
        grid.setOnExitTop(() -> {
            if (host != null) host.focusTopNav();
        });
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (!loading && totalItems > 0) {
                pageInfoText.setText(curPage + " / " + totalPages + (hasMore ? "+" : "") + " 页");
            }
        });
        centerStage.addView(grid, new FrameLayout.LayoutParams(-1, -1));
    }

    private void showCenteredPrompt(int icon, String title, String desc,
                                    String btnLabel, int btnIcon, Runnable action) {
        emptyHost.removeAllViews();
        TextView[] holder = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(getContext(), icon, title, desc, btnLabel, btnIcon, action, holder);
        activePromptBtn = holder[0];
        if (activePromptBtn != null) {
            activePromptBtn.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (headerBar.getVisibility() == VISIBLE) Ui.forceFocus(refreshBtn);
                    else if (host != null) host.focusTopNav();
                    return true;
                }
                return false;
            });
        }
        emptyHost.addView(card, new FrameLayout.LayoutParams(Ui.dp(getContext(), 460), -2, Gravity.CENTER));
        emptyHost.setVisibility(VISIBLE);
        grid.setVisibility(GONE);
    }

    @Override
    public void onShow() {
        boolean logged = App.get().api().loggedIn();
        headerBar.setVisibility(logged ? VISIBLE : GONE);
        if (!logged) {
            videos.clear();
            grid.clear();
            showCenteredPrompt(IconView.DYNAMIC,
                    "扫码登录后同步关注动态",
                    "使用手机哔哩哔哩扫码登录，即可在大屏第一时间追更关注 UP 主的新投稿，并解锁 1080P60 / 4K 超清画质。",
                    "手机扫码登录", IconView.USER,
                    () -> { if (host != null) host.openLogin(false); });
            return;
        }
        int s = App.get().api().sessionVersion();
        if (s != boundSession || videos.isEmpty()) {
            boundSession = s;
            load(true);
        } else {
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            grid.refreshProgress();
        }
    }

    @Override
    public void refresh() {
        if (App.get().api().loggedIn()) load(true);
    }

    private void load(final boolean reset) {
        if (loading || !App.get().api().loggedIn()) return;
        loading = true;
        if (reset) {
            nextOffset = "";
            hasMore = false;
            emptyHost.setVisibility(GONE);
            pageInfoText.setText("同步中…");
        }
        spinner.setVisibility(VISIBLE);
        final String reqOffset = reset ? "" : nextOffset;
        Async.run(() -> App.get().api().dynamicVideoFeedPage(reqOffset), (BiliApi.DynamicFeedPage dp, Exception err) -> {
            loading = false;
            spinner.setVisibility(GONE);
            List<VideoItem> list = dp == null ? null : dp.items;
            if (list == null || list.isEmpty()) {
                if (reset) {
                    videos.clear();
                    grid.clear();
                    pageInfoText.setText("");
                    showCenteredPrompt(IconView.DYNAMIC,
                            err != null ? "动态拉取失败" : "近期暂无视频动态",
                            err != null ? "请检查网络连接后重试" : "您关注的 UP 主近期还没有发布新视频投稿",
                            "重新加载", IconView.REFRESH, () -> load(true));
                } else {
                    hasMore = false;
                }
                return;
            }
            nextOffset = dp.nextOffset;
            hasMore = dp.hasMore && nextOffset != null && !nextOffset.isEmpty();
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
                if (!cards.isEmpty()) {
                    grid.append(cards);
                }
            }
        });
    }

    @Override
    public boolean focusFirst() {
        if (emptyHost.getVisibility() == VISIBLE && activePromptBtn != null) {
            return Ui.forceFocus(activePromptBtn);
        }
        if (grid.getVisibility() == VISIBLE && grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(refreshBtn);
    }
}

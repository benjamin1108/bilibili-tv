package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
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
 * 「动态」页：展示关注 UP 主的最新投稿视频流（未登录时提供一键扫码登录入口）。
 */
public final class DynamicPage extends ShellPage {
    private final FocusScrollView scroll;
    private final LinearLayout loginBox;
    private final TextView loginBtn;
    private final TextView refreshBtn;
    private final ProgressBar spinner;
    private final TextView statusText;
    private final CardGrid grid;

    private final List<VideoItem> videos = new ArrayList<>();
    private boolean loading;
    private int boundSession = -1;

    public DynamicPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        scroll = new FocusScrollView(c);
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 16, 44, 42);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));

        LinearLayout header = Ui.row(c);
        header.addView(Ui.bold(c, "关注 UP 主视频动态", 18.5f, Ui.TEXT), Ui.lp(0, -2, 1f));
        refreshBtn = Ui.action(c, "刷新动态", IconView.REFRESH, false);
        refreshBtn.setOnClickListener(v -> load());
        refreshBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (host != null) host.focusTopNav();
                return true;
            }
            return false;
        });
        header.addView(refreshBtn, Ui.lp(-2, Ui.dp(c, 40)));
        col.addView(header, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 16)));

        loginBox = Ui.column(c);
        loginBox.setGravity(Gravity.CENTER);
        loginBox.setBackground(Ui.roundStroke(c, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        Ui.padding(loginBox, 32, 36, 32, 36);
        loginBox.addView(Ui.bold(c, "扫码登录后同步关注的 UP 主动态", 18f, Ui.TEXT));
        loginBox.addView(Ui.text(c, "登录 B 站账号即可在大屏第一时间追更关注 UP 主的新投稿，并解锁大会员 4K / 1080P60 超清画质。",
                13.5f, Ui.TEXT_3, false), Ui.margin(-2, -2, 0, Ui.dp(c, 10), 0, Ui.dp(c, 20)));
        loginBtn = Ui.action(c, "手机 B 站扫码登录", IconView.USER, true);
        loginBtn.setOnClickListener(v -> {
            if (host != null) host.openLogin(false);
        });
        loginBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (host != null) host.focusTopNav();
                return true;
            }
            return false;
        });
        loginBox.addView(loginBtn, Ui.lp(-2, Ui.dp(c, 44)));
        col.addView(loginBox, Ui.margin(-1, -2, 0, Ui.dp(c, 16), 0, Ui.dp(c, 16)));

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
        col.addView(grid, Ui.lp(-1, -2));
    }

    @Override
    public void onShow() {
        boolean logged = App.get().api().loggedIn();
        loginBox.setVisibility(logged ? GONE : VISIBLE);
        refreshBtn.setVisibility(logged ? VISIBLE : GONE);
        grid.setVisibility(logged ? VISIBLE : GONE);
        statusText.setVisibility(logged ? VISIBLE : GONE);
        if (!logged) {
            videos.clear();
            grid.clear();
            return;
        }
        int s = App.get().api().sessionVersion();
        if (s != boundSession || videos.isEmpty()) {
            boundSession = s;
            load();
        }
    }

    @Override
    public void refresh() {
        if (App.get().api().loggedIn()) load();
    }

    private void load() {
        if (loading || !App.get().api().loggedIn()) return;
        loading = true;
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在拉取关注 UP 主最新投稿…");
        Async.run(() -> App.get().api().dynamicVideoFeed(""), (list, err) -> {
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                statusText.setText(err != null ? ("动态获取失败：" + err.getMessage()) : "近期暂无视频动态");
                return;
            }
            videos.clear();
            videos.addAll(list);
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (VideoItem v : list) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
            statusText.setText("最近更新 " + videos.size() + " 条投稿");
        });
    }

    @Override
    public boolean focusFirst() {
        if (!App.get().api().loggedIn()) return Ui.forceFocus(loginBtn);
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(refreshBtn);
    }
}

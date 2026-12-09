package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.KeyEvent;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.LivePlayerActivity;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.List;

/**
 * 「直播」页：B 站全站热门直播与各大直播分区（网游 / 手游 / 单机 / 虚拟主播 / 娱乐 / 生活 / 知识），
 * 点击进入全屏直播播放器，支持遥控器上下键像换电视频道一样秒切直播间并附带实时弹幕。
 */
public final class LivePage extends ShellPage {
    private static final String[] AREAS = {
            "推荐直播", "网游", "手游", "单机游戏", "虚拟主播", "娱乐", "生活", "知识"
    };
    private static final int[] AREA_IDS = {
            0, 2, 3, 6, 9, 1, 10, 11
    };

    private final FocusScrollView scroll;
    private final TextView[] areaBtns = new TextView[AREAS.length];
    private final ProgressBar spinner;
    private final TextView statusText;
    private final CardGrid grid;

    private final List<LiveRoom> rooms = new ArrayList<>();
    private int areaIdx = 0;
    private int nextPage = 1;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;

    public LivePage(Context c, ShellHost host) {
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
        for (int i = 0; i < AREAS.length; i++) {
            final int idx = i;
            TextView b = Ui.action(c, AREAS[i], i == 0 ? IconView.LIVE : -1, i == 0);
            b.setOnClickListener(v -> {
                areaIdx = idx;
                for (int k = 0; k < areaBtns.length; k++) Ui.setSelectedState(areaBtns[k], k == areaIdx);
                load(true);
            });
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (host != null) host.focusTopNav();
                    return true;
                }
                return false;
            });
            areaBtns[i] = b;
            row.addView(b, Ui.margin(-2, Ui.dp(c, 40), i == 0 ? 0 : Ui.dp(c, 10), 0, 0, 0));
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
            if (index >= 0 && index < rooms.size()) {
                LivePlayerActivity.openList(getContext(), rooms, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && nextPage <= 5) load(false);
        });
        col.addView(grid, Ui.lp(-1, -2));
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
        statusText.setText("正在连接" + AREAS[areaIdx] + "…");

        final int areaId = AREA_IDS[areaIdx];
        final int page = nextPage;
        Async.run(() -> App.get().api().liveRooms(areaId, page), (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                if (reset) statusText.setText(err != null ? "直播列表加载失败，请按确认键刷新" : "当前分区暂无直播");
                return;
            }
            nextPage++;
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (LiveRoom r : list) cards.add(CardGrid.Card.fromLive(r));
            if (reset) {
                rooms.clear();
                rooms.addAll(list);
                grid.setData(cards);
            } else {
                rooms.addAll(list);
                grid.append(cards);
            }
            statusText.setText(AREAS[areaIdx] + " · 在播 " + rooms.size() + " 间（进房后按 ↑ / ↓ 可直接换台）");
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(areaBtns[areaIdx]);
    }
}

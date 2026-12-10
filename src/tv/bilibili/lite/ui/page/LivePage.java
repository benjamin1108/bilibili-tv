package tv.bilibili.lite.ui.page;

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
import tv.bilibili.lite.LivePlayerActivity;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「直播」固定视口舞台（支持八大直播分区焦点悬停 120ms 自动切分区、干净清场与错误居中重试卡）。
 */
public final class LivePage extends ShellPage {
    private static final String[] AREAS = {
            "热门直播", "网游", "手游", "单机", "虚拟主播", "娱乐", "生活", "知识"
    };
    private static final int[] AREA_IDS = {
            0, 2, 3, 6, 9, 1, 10, 11
    };

    private final TextView[] areaBtns = new TextView[AREAS.length];
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final FrameLayout emptyHost;
    private final CardGrid grid;

    private TextView emptyRetryBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int areaIdx = 0;
    private int pendingHoverArea = -1;
    private final Runnable commitHoverAreaTask = () -> {
        if (pendingHoverArea >= 0 && pendingHoverArea != areaIdx) {
            selectArea(pendingHoverArea, false);
        }
        pendingHoverArea = -1;
    };

    private final List<LiveRoom> rooms = new ArrayList<>();
    private final SparseArray<List<LiveRoom>> areaCache = new SparseArray<>();
    private final SparseIntArray areaNextPage = new SparseIntArray();
    private int nextPage = 1;
    private boolean hasMore = true;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;

    public LivePage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        emptyHost = new FrameLayout(c);

        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 38, 10, 38, 16);
        addView(col, new LayoutParams(-1, -1));

        LinearLayout row = Ui.row(c);
        for (int i = 0; i < AREAS.length; i++) {
            final int idx = i;
            TextView b = Ui.action(c, AREAS[i], i == 0 ? IconView.LIVE : -1, i == 0);
            b.setMinHeight(Ui.dp(c, 36));
            b.setTextSize(13f);
            Ui.padding(b, 14, 0, 14, 0);
            final View.OnFocusChangeListener baseFocus = b.getOnFocusChangeListener();
            b.setOnFocusChangeListener((v, has) -> {
                if (baseFocus != null) baseFocus.onFocusChange(v, has);
                if (has && areaIdx != idx) {
                    pendingHoverArea = idx;
                    handler.removeCallbacks(commitHoverAreaTask);
                    handler.postDelayed(commitHoverAreaTask, 120L);
                }
            });
            b.setOnClickListener(v -> {
                handler.removeCallbacks(commitHoverAreaTask);
                pendingHoverArea = -1;
                if (areaIdx == idx) refresh();
                else selectArea(idx, false);
            });
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    handler.removeCallbacks(commitHoverAreaTask);
                    pendingHoverArea = -1;
                    if (host != null) host.focusTopNav();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (pendingHoverArea >= 0 && pendingHoverArea != areaIdx) {
                        handler.removeCallbacks(commitHoverAreaTask);
                        int target = pendingHoverArea;
                        pendingHoverArea = -1;
                        selectArea(target, false);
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
            });
            areaBtns[i] = b;
            row.addView(b, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 7), 0, 0, 0));
        }

        row.addView(new View(c), Ui.lp(0, 1, 1f));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        row.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.text(c, "", 12f, Ui.TEXT_3, true);
        row.addView(pageInfoText, Ui.lp(-2, -2));

        col.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        FrameLayout stageFrame = new FrameLayout(c);
        stageFrame.setClipChildren(false);
        stageFrame.setClipToPadding(false);
        col.addView(stageFrame, Ui.lp(-1, 0, 1f));

        emptyHost.setVisibility(GONE);
        stageFrame.addView(emptyHost, new FrameLayout.LayoutParams(-1, -1));

        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < rooms.size()) {
                LivePlayerActivity.openList(getContext(), rooms, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && hasMore) load(false);
        });
        grid.setOnExitTop(() -> Ui.forceFocus(areaBtns[areaIdx]));
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (!loading && totalItems > 0) {
                pageInfoText.setText(AREAS[areaIdx] + " · " + curPage + "/" + totalPages + (hasMore ? "+" : "") + " 页");
            }
        });
        stageFrame.addView(grid, new FrameLayout.LayoutParams(-1, -1));
    }

    private void selectArea(int idx, boolean force) {
        areaIdx = idx;
        for (int k = 0; k < areaBtns.length; k++) Ui.setSelectedState(areaBtns[k], k == areaIdx);
        List<LiveRoom> cached = force ? null : areaCache.get(idx);
        if (cached != null && !cached.isEmpty()) {
            reqVersion++;
            loading = false;
            hasMore = true;
            nextPage = Math.max(2, areaNextPage.get(idx, 2));
            spinner.setVisibility(GONE);
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            rooms.clear();
            rooms.addAll(cached);
            List<CardGrid.Card> cards = new ArrayList<>(cached.size());
            for (LiveRoom r : cached) cards.add(CardGrid.Card.fromLive(r));
            grid.setData(cards);
            return;
        }
        load(true);
    }

    private void showErrorState() {
        emptyHost.removeAllViews();
        TextView[] holder = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(getContext(), IconView.LIVE,
                "「" + AREAS[areaIdx] + "」连接失败",
                "请检查网络连接后按确认键重试", "重新连接", IconView.REFRESH, () -> load(true), holder);
        emptyRetryBtn = holder[0];
        if (emptyRetryBtn != null) {
            emptyRetryBtn.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    Ui.forceFocus(areaBtns[areaIdx]);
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
        }
    }

    @Override
    public void onHide() {
        handler.removeCallbacks(commitHoverAreaTask);
        pendingHoverArea = -1;
    }

    @Override
    public void refresh() {
        areaCache.remove(areaIdx);
        load(true);
    }

    private void load(final boolean reset) {
        if (loading && !reset) return;
        loading = true;
        final int ver = ++reqVersion;
        final int targetArea = areaIdx;
        if (reset) {
            nextPage = 1;
            hasMore = true;
            rooms.clear();
            grid.clear();
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            pageInfoText.setText("正在连接" + AREAS[targetArea] + "…");
        }
        spinner.setVisibility(VISIBLE);

        final int areaId = AREA_IDS[targetArea];
        final int page = nextPage;
        Async.run(() -> App.get().api().liveRooms(areaId, page), (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                hasMore = false;
                if (reset && rooms.isEmpty()) {
                    pageInfoText.setText("");
                    showErrorState();
                }
                return;
            }
            nextPage = page + 1;
            areaNextPage.put(targetArea, nextPage);
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            if (reset) rooms.clear();
            Set<Long> seen = new HashSet<>();
            for (LiveRoom er : rooms) seen.add(er.roomId);
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (LiveRoom r : list) {
                if (r != null && r.roomId > 0 && seen.add(r.roomId)) {
                    rooms.add(r);
                    cards.add(CardGrid.Card.fromLive(r));
                }
            }
            if (cards.isEmpty()) {
                hasMore = false;
                return;
            }
            if (reset) {
                grid.setData(cards);
            } else {
                grid.append(cards);
            }
            areaCache.put(targetArea, new ArrayList<>(rooms));
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.getVisibility() == VISIBLE && grid.size() > 0 && grid.focusFirst()) return true;
        if (emptyHost.getVisibility() == VISIBLE && emptyRetryBtn != null) return Ui.forceFocus(emptyRetryBtn);
        return Ui.forceFocus(areaBtns[areaIdx]);
    }
}

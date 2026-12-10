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
import tv.bilibili.lite.PgcDetailActivity;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「番剧影视」固定视口海报舞台（6×2 竖版海报自适应双行呈现 + 焦点悬停 120ms 自动切分类 + 加载清场）。
 */
public final class PgcPage extends ShellPage {
    private static final String[] TYPES = {"番剧", "国创", "电影", "纪录片", "电视剧", "综艺"};
    private static final int[] SEASON_TYPES = {1, 4, 2, 3, 5, 7};

    private final TextView[] typeBtns = new TextView[TYPES.length];
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final FrameLayout emptyHost;
    private final CardGrid grid;

    private TextView emptyRetryBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int typeIdx = 0;
    private int pendingHoverType = -1;
    private final Runnable commitHoverTypeTask = () -> {
        if (pendingHoverType >= 0 && pendingHoverType != typeIdx) {
            selectType(pendingHoverType, false);
        }
        pendingHoverType = -1;
    };

    private final List<PgcSeason> seasons = new ArrayList<>();
    private final SparseArray<List<PgcSeason>> typeCache = new SparseArray<>();
    private final SparseIntArray typeNextPage = new SparseIntArray();
    private int nextPage = 1;
    private boolean hasMore = true;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;

    public PgcPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        grid = new CardGrid(c, CardGrid.MODE_POSTER_3_4);
        emptyHost = new FrameLayout(c);

        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 38, 10, 38, 16);
        addView(col, new LayoutParams(-1, -1));

        LinearLayout row = Ui.row(c);
        for (int i = 0; i < TYPES.length; i++) {
            final int idx = i;
            TextView b = Ui.action(c, TYPES[i], i == 0 ? IconView.BANGUMI : -1, i == 0);
            b.setMinHeight(Ui.dp(c, 36));
            b.setTextSize(13f);
            Ui.padding(b, 15, 0, 15, 0);
            final View.OnFocusChangeListener baseFocus = b.getOnFocusChangeListener();
            b.setOnFocusChangeListener((v, has) -> {
                if (baseFocus != null) baseFocus.onFocusChange(v, has);
                if (has && typeIdx != idx) {
                    pendingHoverType = idx;
                    handler.removeCallbacks(commitHoverTypeTask);
                    handler.postDelayed(commitHoverTypeTask, 120L);
                }
            });
            b.setOnClickListener(v -> {
                handler.removeCallbacks(commitHoverTypeTask);
                pendingHoverType = -1;
                if (typeIdx == idx) refresh();
                else selectType(idx, false);
            });
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    handler.removeCallbacks(commitHoverTypeTask);
                    pendingHoverType = -1;
                    if (host != null) host.focusTopNav();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (pendingHoverType >= 0 && pendingHoverType != typeIdx) {
                        handler.removeCallbacks(commitHoverTypeTask);
                        int target = pendingHoverType;
                        pendingHoverType = -1;
                        selectType(target, false);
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
            typeBtns[i] = b;
            row.addView(b, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 8), 0, 0, 0));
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
            if (card.payload instanceof PgcSeason) {
                PgcSeason s = (PgcSeason) card.payload;
                PgcDetailActivity.open(getContext(), s.seasonId, 0L, s.title);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && hasMore) load(false);
        });
        grid.setOnExitTop(() -> Ui.forceFocus(typeBtns[typeIdx]));
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (!loading && totalItems > 0) {
                pageInfoText.setText(TYPES[typeIdx] + " · " + curPage + "/" + totalPages + (hasMore ? "+" : "") + " 页");
            }
        });
        stageFrame.addView(grid, new FrameLayout.LayoutParams(-1, -1));
    }

    private void selectType(int idx, boolean force) {
        typeIdx = idx;
        for (int k = 0; k < typeBtns.length; k++) Ui.setSelectedState(typeBtns[k], k == typeIdx);
        List<PgcSeason> cached = force ? null : typeCache.get(idx);
        if (cached != null && !cached.isEmpty()) {
            reqVersion++;
            loading = false;
            hasMore = true;
            nextPage = Math.max(2, typeNextPage.get(idx, 2));
            spinner.setVisibility(GONE);
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            seasons.clear();
            seasons.addAll(cached);
            List<CardGrid.Card> cards = new ArrayList<>(cached.size());
            for (PgcSeason s : cached) cards.add(CardGrid.Card.fromPgc(s));
            grid.setData(cards);
            return;
        }
        load(true);
    }

    private void showErrorState() {
        emptyHost.removeAllViews();
        TextView[] holder = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(getContext(), IconView.BANGUMI,
                "「" + TYPES[typeIdx] + "」加载失败",
                "请检查网络连接后按确认键重试", "重新加载", IconView.REFRESH, () -> load(true), holder);
        emptyRetryBtn = holder[0];
        if (emptyRetryBtn != null) {
            emptyRetryBtn.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    Ui.forceFocus(typeBtns[typeIdx]);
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
        handler.removeCallbacks(commitHoverTypeTask);
        pendingHoverType = -1;
    }

    @Override
    public void refresh() {
        typeCache.remove(typeIdx);
        load(true);
    }

    private void load(final boolean reset) {
        if (loading && !reset) return;
        loading = true;
        final int ver = ++reqVersion;
        final int targetType = typeIdx;
        if (reset) {
            nextPage = 1;
            hasMore = true;
            seasons.clear();
            grid.clear();
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            pageInfoText.setText("正在加载" + TYPES[targetType] + "…");
        }
        spinner.setVisibility(VISIBLE);

        final int st = SEASON_TYPES[targetType];
        final int page = nextPage;
        Async.run(() -> App.get().api().pgcIndex(st, page), (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                hasMore = false;
                if (reset && seasons.isEmpty()) {
                    pageInfoText.setText("");
                    showErrorState();
                }
                return;
            }
            nextPage = page + 1;
            typeNextPage.put(targetType, nextPage);
            emptyHost.setVisibility(GONE);
            grid.setVisibility(VISIBLE);
            if (reset) seasons.clear();
            Set<Long> seen = new HashSet<>();
            for (PgcSeason es : seasons) seen.add(es.seasonId);
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (PgcSeason s : list) {
                if (s != null && s.seasonId > 0 && seen.add(s.seasonId)) {
                    seasons.add(s);
                    cards.add(CardGrid.Card.fromPgc(s));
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
            typeCache.put(targetType, new ArrayList<>(seasons));
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.getVisibility() == VISIBLE && grid.size() > 0 && grid.focusFirst()) return true;
        if (emptyHost.getVisibility() == VISIBLE && emptyRetryBtn != null) return Ui.forceFocus(emptyRetryBtn);
        return Ui.forceFocus(typeBtns[typeIdx]);
    }
}

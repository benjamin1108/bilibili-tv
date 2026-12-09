package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.PgcDetailActivity;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.util.Async;

import java.util.ArrayList;
import java.util.List;

/**
 * 「番剧影视」页：番剧、国创、电影、纪录片、电视剧、综艺全量索引（6 列 3:4 竖版海报大屏展示）。
 */
public final class PgcPage extends ShellPage {
    private static final String[] TYPES = {"番剧", "国创", "电影", "纪录片", "电视剧", "综艺"};
    private static final int[] SEASON_TYPES = {1, 4, 2, 3, 5, 7};

    private final FocusScrollView scroll;
    private final TextView[] typeBtns = new TextView[TYPES.length];
    private final ProgressBar spinner;
    private final TextView statusText;
    private final CardGrid grid;

    private final List<PgcSeason> seasons = new ArrayList<>();
    private int typeIdx = 0;
    private int nextPage = 1;
    private boolean loading;
    private boolean initialized;
    private int reqVersion;

    public PgcPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        scroll = new FocusScrollView(c);
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 16, 44, 42);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));

        LinearLayout row = Ui.row(c);
        for (int i = 0; i < TYPES.length; i++) {
            final int idx = i;
            TextView b = Ui.action(c, TYPES[i], i == 0 ? IconView.BANGUMI : -1, i == 0);
            b.setOnClickListener(v -> {
                typeIdx = idx;
                for (int k = 0; k < typeBtns.length; k++) Ui.setSelectedState(typeBtns[k], k == typeIdx);
                load(true);
            });
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (host != null) host.focusTopNav();
                    return true;
                }
                return false;
            });
            typeBtns[i] = b;
            row.addView(b, Ui.margin(-2, Ui.dp(c, 40), i == 0 ? 0 : Ui.dp(c, 10), 0, 0, 0));
        }
        col.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 16)));

        LinearLayout statusRow = Ui.row(c);
        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        statusRow.addView(spinner, Ui.margin(Ui.dp(c, 22), Ui.dp(c, 22), 0, 0, Ui.dp(c, 10), 0));
        statusText = Ui.text(c, "", 13.5f, Ui.TEXT_3, false);
        statusRow.addView(statusText);
        col.addView(statusRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 8)));

        grid = new CardGrid(c, CardGrid.MODE_POSTER_3_4);
        grid.setOnPick((card, index) -> {
            if (card.payload instanceof PgcSeason) {
                PgcSeason s = (PgcSeason) card.payload;
                PgcDetailActivity.open(getContext(), s.seasonId, 0L, s.title);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && nextPage <= 6) load(false);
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
        statusText.setText("正在加载" + TYPES[typeIdx] + "…");

        final int st = SEASON_TYPES[typeIdx];
        final int page = nextPage;
        Async.run(() -> App.get().api().pgcIndex(st, page), (list, err) -> {
            if (ver != reqVersion) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (list == null || list.isEmpty()) {
                if (reset) statusText.setText("暂无剧集数据");
                return;
            }
            nextPage++;
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (PgcSeason s : list) cards.add(CardGrid.Card.fromPgc(s));
            if (reset) {
                seasons.clear();
                seasons.addAll(list);
                grid.setData(cards);
            } else {
                seasons.addAll(list);
                grid.append(cards);
            }
            statusText.setText(TYPES[typeIdx] + " · 按最高追番热度排序 · 已加载 " + seasons.size() + " 部");
        });
    }

    @Override
    public boolean focusFirst() {
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(typeBtns[typeIdx]);
    }
}

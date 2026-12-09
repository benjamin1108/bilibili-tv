package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.LivePlayerActivity;
import tv.bilibili.lite.PgcDetailActivity;
import tv.bilibili.lite.UpSpaceActivity;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.ShareHub;
import tv.bilibili.lite.util.Store;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 「搜索」页：
 * 1) 支持遥控器屏幕快捷字母/数字键盘、系统软键盘、手机同 Wi-Fi 扫码中文输入/投送链接三种输入方式；
 * 2) 内置 B 站实时热搜榜与搜索历史；
 * 3) 全量检索「视频 / 番剧影视 / 直播间 / UP主」四大类别（输入 BV/ep/ss 号还可直接跳转播放）。
 */
public final class SearchPage extends ShellPage {
    private static final String[] RESULT_TABS = {"视频", "番剧影视", "直播间", "UP主"};
    private static final String[] KEY_ROWS = {
            "A B C D E F G H I J K L M",
            "N O P Q R S T U V W X Y Z",
            "1 2 3 4 5 6 7 8 9 0 空格 退格 清空"
    };

    private final FocusScrollView scroll;
    private final EditText input;
    private final TextView searchBtn;
    private final TextView padToggleBtn;
    private final TextView qrToggleBtn;
    private final LinearLayout remotePadBox;
    private final LinearLayout qrBox;
    private final LinearLayout historyRow;
    private final LinearLayout hotRow;
    private final TextView[] typeBtns = new TextView[RESULT_TABS.length];
    private final ProgressBar spinner;
    private final TextView statusText;
    private final CardGrid grid;

    private final List<VideoItem> videoResults = new ArrayList<>();
    private final List<PgcSeason> pgcResults = new ArrayList<>();
    private final List<LiveRoom> liveResults = new ArrayList<>();
    private final List<UserProfile> userResults = new ArrayList<>();

    private String activeKeyword = "";
    private int typeIdx = 0;
    private boolean padVisible = false;
    private boolean qrVisible = true;
    private boolean hotLoaded = false;
    private int searchSeq = 0;

    public SearchPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        scroll = new FocusScrollView(c);
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 16, 44, 42);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));

        // 顶部搜索输入栏
        LinearLayout bar = Ui.row(c);
        input = new EditText(c);
        input.setHint("输入关键词、UP主名或 BV号（支持遥控键盘与手机扫码输入）");
        input.setHintTextColor(Ui.TEXT_3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(15f);
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0);
        input.setBackground(Ui.round(c, Ui.SURFACE, 12));
        input.setOnFocusChangeListener((v, has) -> input.setBackground(has
                ? Ui.roundStroke(c, Ui.SURFACE_2, 12, Ui.FOCUS_RING, 2f)
                : Ui.round(c, Ui.SURFACE, 12)));
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideIme();
                performSearch(input.getText().toString());
                return true;
            }
            return false;
        });
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                hideIme();
                if (host != null) host.focusTopNav();
                return true;
            }
            return false;
        });
        bar.addView(input, Ui.lp(0, Ui.dp(c, 44), 1f));

        searchBtn = Ui.action(c, "搜索", IconView.SEARCH, true);
        searchBtn.setOnClickListener(v -> {
            hideIme();
            performSearch(input.getText().toString());
        });
        searchBtn.setOnKeyListener(this::upToNavKey);
        bar.addView(searchBtn, Ui.margin(-2, Ui.dp(c, 44), Ui.dp(c, 10), 0, 0, 0));

        remotePadBox = Ui.column(c);
        qrBox = Ui.row(c);

        padToggleBtn = Ui.action(c, "遥控键盘", -1, false);
        padToggleBtn.setOnClickListener(v -> {
            padVisible = !padVisible;
            remotePadBox.setVisibility(padVisible ? VISIBLE : GONE);
            Ui.setSelectedState(padToggleBtn, padVisible);
        });
        padToggleBtn.setOnKeyListener(this::upToNavKey);
        bar.addView(padToggleBtn, Ui.margin(-2, Ui.dp(c, 44), Ui.dp(c, 8), 0, 0, 0));

        qrToggleBtn = Ui.action(c, "收起手机扫码", IconView.SHARE, true);
        qrToggleBtn.setOnClickListener(v -> {
            qrVisible = !qrVisible;
            qrBox.setVisibility(qrVisible ? VISIBLE : GONE);
            qrToggleBtn.setText(qrVisible ? "收起手机扫码" : "手机扫码输入");
            Ui.setSelectedState(qrToggleBtn, qrVisible);
        });
        qrToggleBtn.setOnKeyListener(this::upToNavKey);
        bar.addView(qrToggleBtn, Ui.margin(-2, Ui.dp(c, 44), Ui.dp(c, 8), 0, 0, 0));
        col.addView(bar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        // 内置遥控快捷键盘（无输入法电视盒救星）
        remotePadBox.setBackground(Ui.roundStroke(c, Ui.SURFACE, 14, Ui.SEPARATOR, 1f));
        Ui.padding(remotePadBox, 16, 12, 16, 12);
        remotePadBox.setVisibility(GONE);
        buildRemoteKeyboard(c);
        col.addView(remotePadBox, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        // 手机同 Wi-Fi 扫码输入中文与链接直投面板
        qrBox.setBackground(Ui.roundStroke(c, Ui.SURFACE, 16, Ui.SEPARATOR, 1f));
        Ui.padding(qrBox, 20, 14, 20, 14);
        buildQrHelperBox(c);
        col.addView(qrBox, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        // 搜索历史行
        HorizontalScrollView histScroll = new HorizontalScrollView(c);
        histScroll.setHorizontalScrollBarEnabled(false);
        historyRow = Ui.row(c);
        histScroll.addView(historyRow);
        col.addView(histScroll, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 8)));

        // 热搜词行
        HorizontalScrollView hotScroll = new HorizontalScrollView(c);
        hotScroll.setHorizontalScrollBarEnabled(false);
        hotRow = Ui.row(c);
        hotScroll.addView(hotRow);
        col.addView(hotScroll, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        // 搜索结果类别切换行
        LinearLayout typeRow = Ui.row(c);
        for (int i = 0; i < RESULT_TABS.length; i++) {
            final int idx = i;
            TextView tb = Ui.action(c, RESULT_TABS[i], -1, i == 0);
            tb.setOnClickListener(v -> {
                typeIdx = idx;
                for (int k = 0; k < typeBtns.length; k++) Ui.setSelectedState(typeBtns[k], k == typeIdx);
                if (!activeKeyword.isEmpty()) performSearch(activeKeyword);
            });
            typeBtns[i] = tb;
            typeRow.addView(tb, Ui.margin(-2, Ui.dp(c, 38), i == 0 ? 0 : Ui.dp(c, 10), 0, 0, 0));
        }
        col.addView(typeRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        LinearLayout statusRow = Ui.row(c);
        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        statusRow.addView(spinner, Ui.margin(Ui.dp(c, 22), Ui.dp(c, 22), 0, 0, Ui.dp(c, 10), 0));
        statusText = Ui.text(c, "提示：点击上方热搜词或用手机扫码即可快速搜索全站内容", 13.5f, Ui.TEXT_3, false);
        statusRow.addView(statusText);
        col.addView(statusRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (card.payload instanceof VideoItem) {
                VideoPlayerActivity.openPlaylist(getContext(), videoResults, index);
            } else if (card.payload instanceof PgcSeason) {
                PgcSeason s = (PgcSeason) card.payload;
                PgcDetailActivity.open(getContext(), s.seasonId, 0L, s.title);
            } else if (card.payload instanceof LiveRoom) {
                LivePlayerActivity.openList(getContext(), liveResults, index);
            } else if (card.payload instanceof UserProfile) {
                UserProfile u = (UserProfile) card.payload;
                UpSpaceActivity.open(getContext(), u.mid, u.name, u.avatar);
            }
        });
        col.addView(grid, Ui.lp(-1, -2));

        refreshHistoryChips();
    }

    private boolean upToNavKey(android.view.View v, int keyCode, KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        return false;
    }

    private void buildRemoteKeyboard(Context c) {
        for (int r = 0; r < KEY_ROWS.length; r++) {
            LinearLayout row = Ui.row(c);
            String[] keys = KEY_ROWS[r].split(" ");
            for (int k = 0; k < keys.length; k++) {
                final String key = keys[k];
                TextView btn = Ui.action(c, key, -1, false);
                Ui.padding(btn, 11, 0, 11, 0);
                btn.setMinHeight(Ui.dp(c, 34));
                btn.setOnClickListener(v -> {
                    String cur = input.getText().toString();
                    if ("清空".equals(key)) {
                        input.setText("");
                    } else if ("退格".equals(key)) {
                        if (!cur.isEmpty()) input.setText(cur.substring(0, cur.length() - 1));
                    } else if ("空格".equals(key)) {
                        input.setText(cur + " ");
                    } else {
                        input.setText(cur + key);
                    }
                    input.setSelection(input.getText().length());
                });
                row.addView(btn, Ui.margin(-2, Ui.dp(c, 34), k == 0 ? 0 : Ui.dp(c, 6), 0, 0, 0));
            }
            remotePadBox.addView(row, Ui.margin(-1, -2, 0, r == 0 ? 0 : Ui.dp(c, 6), 0, 0));
        }
    }

    private void buildQrHelperBox(Context c) {
        qrBox.removeAllViews();
        String url = ShareHub.get() != null ? ShareHub.get().searchUrl()
                : ("http://" + ShareHub.lanIp() + ":8899/search");
        int px = Ui.dp(c, 108);
        Bitmap qr = Images.qr(url, px);
        FrameLayout qf = new FrameLayout(c);
        qf.setBackground(Ui.round(c, Color.WHITE, 10));
        Ui.padding(qf, 6, 6, 6, 6);
        ImageView iv = new ImageView(c);
        if (qr != null) iv.setImageBitmap(qr);
        qf.addView(iv, new FrameLayout.LayoutParams(px, px));
        qrBox.addView(qf, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 18), 0));

        LinearLayout info = Ui.column(c);
        info.addView(Ui.bold(c, "手机扫码中文搜索 & B站链接直投电视", 16f, Ui.TEXT));
        info.addView(Ui.text(c, "手机连同一 Wi-Fi 扫码：既可直接在手机输入中文关键词搜索，也可粘贴手机 B 站分享链接立刻投屏播放。",
                12.5f, Ui.TEXT_3, false), Ui.margin(-1, -2, 0, Ui.dp(c, 5), 0, Ui.dp(c, 6)));
        info.addView(Ui.bold(c, url, 13.5f, Ui.ACCENT_TEXT));
        qrBox.addView(info, Ui.lp(0, -2, 1f));
    }

    private void refreshHistoryChips() {
        Context c = getContext();
        historyRow.removeAllViews();
        List<String> hist = App.get().store().searchHistory();
        if (hist.isEmpty()) return;
        historyRow.addView(Ui.text(c, "历史：", 12.5f, Ui.TEXT_3, true),
                Ui.margin(-2, -2, 0, 0, Ui.dp(c, 6), 0));
        for (String kw : hist) {
            TextView chip = Ui.action(c, kw, -1, false);
            chip.setMinHeight(Ui.dp(c, 34));
            chip.setOnClickListener(v -> performSearch(kw));
            historyRow.addView(chip, Ui.margin(-2, Ui.dp(c, 34), 0, 0, Ui.dp(c, 8), 0));
        }
        TextView clearBtn = Ui.action(c, "清除历史", IconView.TRASH, false);
        clearBtn.setMinHeight(Ui.dp(c, 34));
        clearBtn.setOnClickListener(v -> {
            App.get().store().clearSearchHistory();
            refreshHistoryChips();
        });
        historyRow.addView(clearBtn, Ui.lp(-2, Ui.dp(c, 34)));
    }

    private void ensureHotKeywords() {
        if (hotLoaded) return;
        hotLoaded = true;
        Async.run(() -> App.get().api().hotSearchKeywords(), (kws, err) -> {
            if (kws == null || kws.isEmpty()) return;
            Context c = getContext();
            hotRow.removeAllViews();
            hotRow.addView(Ui.text(c, "热搜：", 12.5f, Ui.BILI_PINK, true),
                    Ui.margin(-2, -2, 0, 0, Ui.dp(c, 6), 0));
            for (String kw : kws) {
                TextView chip = Ui.action(c, kw, -1, false);
                chip.setMinHeight(Ui.dp(c, 34));
                chip.setOnClickListener(v -> performSearch(kw));
                hotRow.addView(chip, Ui.margin(-2, Ui.dp(c, 34), 0, 0, Ui.dp(c, 8), 0));
            }
        });
    }

    public void triggerExternalSearch(String kw) {
        performSearch(kw);
    }

    public void performSearch(String rawKeyword) {
        if (rawKeyword == null) return;
        final String kw = rawKeyword.trim();
        if (kw.isEmpty()) return;
        input.setText(kw);
        input.setSelection(kw.length());
        App.get().store().addSearchHistory(kw);
        refreshHistoryChips();

        // Direct BV / ep / ss jump detection
        Store.ShareEntry direct = ShareHub.parseShareText(kw);
        if (direct != null && (kw.startsWith("BV") || kw.startsWith("bv")
                || kw.startsWith("ep") || kw.startsWith("ss") || kw.contains("bilibili.com") || kw.contains("b23.tv"))) {
            if ("video".equals(direct.targetType)) {
                VideoItem v = new VideoItem();
                v.bvid = direct.id;
                v.title = direct.title;
                VideoPlayerActivity.openSingle(getContext(), v);
                return;
            } else if ("pgc_ss".equals(direct.targetType)) {
                try { PgcDetailActivity.open(getContext(), Long.parseLong(direct.id), 0L, ""); return; } catch (Exception ignored) {}
            } else if ("pgc_ep".equals(direct.targetType)) {
                try { PgcDetailActivity.open(getContext(), 0L, Long.parseLong(direct.id), ""); return; } catch (Exception ignored) {}
            }
        }

        activeKeyword = kw;
        if (qrVisible) {
            qrVisible = false;
            qrBox.setVisibility(GONE);
            qrToggleBtn.setText("手机扫码输入");
            Ui.setSelectedState(qrToggleBtn, false);
        }

        final int seq = ++searchSeq;
        final int mode = typeIdx;
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在搜索「" + kw + "」(" + RESULT_TABS[mode] + ")…");
        grid.setMode(mode == 1 ? CardGrid.MODE_POSTER_3_4 : CardGrid.MODE_LANDSCAPE_16_9);

        Async.run(() -> {
            if (mode == 0) return App.get().api().searchVideos(kw, 1);
            if (mode == 1) return App.get().api().searchPgc(kw, 1);
            if (mode == 2) return App.get().api().searchLive(kw, 1);
            return App.get().api().searchUsers(kw, 1);
        }, (res, err) -> {
            if (seq != searchSeq) return;
            spinner.setVisibility(GONE);
            if (res == null || ((List<?>) res).isEmpty()) {
                grid.clear();
                statusText.setText(err != null ? ("搜索失败：" + err.getMessage()) : ("未找到与「" + kw + "」相关的" + RESULT_TABS[mode]));
                return;
            }
            List<CardGrid.Card> cards = new ArrayList<>();
            if (mode == 0) {
                videoResults.clear();
                for (Object o : (List<?>) res) {
                    VideoItem v = (VideoItem) o;
                    videoResults.add(v);
                    cards.add(CardGrid.Card.fromVideo(v));
                }
            } else if (mode == 1) {
                pgcResults.clear();
                for (Object o : (List<?>) res) {
                    PgcSeason s = (PgcSeason) o;
                    pgcResults.add(s);
                    cards.add(CardGrid.Card.fromPgc(s));
                }
            } else if (mode == 2) {
                liveResults.clear();
                for (Object o : (List<?>) res) {
                    LiveRoom r = (LiveRoom) o;
                    liveResults.add(r);
                    cards.add(CardGrid.Card.fromLive(r));
                }
            } else {
                userResults.clear();
                for (Object o : (List<?>) res) {
                    UserProfile u = (UserProfile) o;
                    userResults.add(u);
                    CardGrid.Card c = new CardGrid.Card();
                    c.id = "up" + u.mid;
                    c.cover = u.fixAvatar();
                    c.title = u.name + (u.level > 0 ? (" · Lv." + u.level) : "");
                    c.topBadge = "UP主";
                    c.bottomBadge = VideoItem.formatCount(u.follower) + "粉丝";
                    c.subtitle = u.archiveCount + "个投稿 · " + (u.sign == null ? "" : u.sign);
                    c.payload = u;
                    cards.add(c);
                }
            }
            grid.setData(cards);
            statusText.setText("「" + kw + "」共找到 " + cards.size() + " 条" + RESULT_TABS[mode] + "结果");
        });
    }

    private void hideIme() {
        try {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onShow() {
        buildQrHelperBox(getContext());
        refreshHistoryChips();
        ensureHotKeywords();
    }

    @Override
    public boolean focusFirst() {
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(searchBtn);
    }
}

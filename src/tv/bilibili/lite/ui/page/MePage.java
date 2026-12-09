package tv.bilibili.lite.ui.page;

import android.app.Activity;
import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.LivePlayerActivity;
import tv.bilibili.lite.PgcDetailActivity;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PlayStream;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.BiliDanmakuView;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.AccountVault;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Diag;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.Store;
import tv.bilibili.lite.util.VideoCache;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「我的」个人中心与全局播放/弹幕设置页：
 * - 多账号信息卡片（头像、昵称、大会员标、硬币/关注/粉丝、扫码登录/切换账号/添加账号）；
 * - 观看历史（云端历史 + 本地续播进度合并）、多收藏夹浏览、稍后再看、手机局域网投送收件箱；
 * - 完整的播放画质、H.264/H.265 解码器、弹幕防丢与显示参数设置。
 */
public final class MePage extends ShellPage {
    private static final String[] SECTIONS = {"历史记录", "我的收藏", "稍后再看", "手机投送", "播放与弹幕设置"};

    private final FocusScrollView scroll;
    private final ImageView avatarView;
    private final TextView nameText;
    private final TextView badgeText;
    private final TextView statsText;
    private final TextView primaryAuthBtn;
    private final TextView switchAcctBtn;
    private final TextView[] secBtns = new TextView[SECTIONS.length];
    private final HorizontalScrollView folderScroll;
    private final LinearLayout folderRow;
    private final ProgressBar spinner;
    private final TextView statusText;
    private final CardGrid grid;
    private final LinearLayout settingsCol;

    private final List<VideoItem> currentVideos = new ArrayList<>();
    private final List<UserProfile.FavFolder> folders = new ArrayList<>();
    private int secIdx = 0;
    private int folderIdx = 0;

    public MePage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        scroll = new FocusScrollView(c);
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 18, 44, 46);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));

        // 顶部个人卡片栏
        LinearLayout profileBar = Ui.row(c);
        profileBar.setBackground(Ui.roundStroke(c, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        Ui.padding(profileBar, 22, 16, 22, 16);

        avatarView = new ImageView(c);
        int avPx = Ui.dp(c, 58);
        avatarView.setBackground(Ui.pill(c, Ui.SURFACE_2));
        profileBar.addView(avatarView, Ui.margin(avPx, avPx, 0, 0, Ui.dp(c, 16), 0));

        LinearLayout metaCol = Ui.column(c);
        LinearLayout titleRow = Ui.row(c);
        nameText = Ui.bold(c, "游客浏览模式", 18.5f, Ui.TEXT);
        titleRow.addView(nameText);
        badgeText = Ui.text(c, "", 11.5f, 0xFF18060D, true);
        badgeText.setBackground(Ui.pill(c, Ui.BILI_PINK));
        Ui.padding(badgeText, 9, 2, 9, 2);
        badgeText.setVisibility(GONE);
        titleRow.addView(badgeText, Ui.margin(-2, -2, Ui.dp(c, 10), 0, 0, 0));
        metaCol.addView(titleRow);

        statsText = Ui.text(c, "免登录即可畅享全站视频与完整弹幕 · 扫码登录可同步大会员 4K/1080P60 与收藏动态",
                12.5f, Ui.TEXT_3, false);
        metaCol.addView(statsText, Ui.margin(-1, -2, 0, Ui.dp(c, 5), 0, 0));
        profileBar.addView(metaCol, Ui.lp(0, -2, 1f));

        primaryAuthBtn = Ui.action(c, "扫码登录", IconView.USER, true);
        primaryAuthBtn.setOnKeyListener(this::upToNavKey);
        primaryAuthBtn.setOnClickListener(v -> {
            if (App.get().api().loggedIn()) {
                if (host != null) host.openLogin(true);
            } else {
                if (host != null) host.openLogin(false);
            }
        });
        profileBar.addView(primaryAuthBtn, Ui.margin(-2, Ui.dp(c, 42), Ui.dp(c, 12), 0, 0, 0));

        switchAcctBtn = Ui.action(c, "切换账号", -1, false);
        switchAcctBtn.setOnKeyListener(this::upToNavKey);
        switchAcctBtn.setOnClickListener(v -> {
            if (host != null) host.openAccountSwitcher();
        });
        profileBar.addView(switchAcctBtn, Ui.margin(-2, Ui.dp(c, 42), Ui.dp(c, 10), 0, 0, 0));
        col.addView(profileBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 16)));

        // 子模块切换栏
        LinearLayout secRow = Ui.row(c);
        for (int i = 0; i < SECTIONS.length; i++) {
            final int idx = i;
            int ic = i == 0 ? IconView.HISTORY : (i == 1 ? IconView.STAR : (i == 4 ? IconView.SETTING : -1));
            TextView b = Ui.action(c, SECTIONS[i], ic, i == 0);
            b.setOnClickListener(v -> selectSection(idx));
            secBtns[i] = b;
            secRow.addView(b, Ui.margin(-2, Ui.dp(c, 40), i == 0 ? 0 : Ui.dp(c, 10), 0, 0, 0));
        }
        col.addView(secRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        // 收藏夹切换行（仅在「我的收藏」显示）
        folderScroll = new HorizontalScrollView(c);
        folderScroll.setHorizontalScrollBarEnabled(false);
        folderScroll.setVisibility(GONE);
        folderRow = Ui.row(c);
        folderScroll.addView(folderRow);
        col.addView(folderScroll, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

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
            if (card.payload instanceof VideoItem) {
                VideoPlayerActivity.openPlaylist(getContext(), currentVideos, index);
            } else if (card.payload instanceof Store.ShareEntry) {
                openShareEntry((Store.ShareEntry) card.payload);
            }
        });
        col.addView(grid, Ui.lp(-1, -2));

        settingsCol = Ui.column(c);
        settingsCol.setVisibility(GONE);
        col.addView(settingsCol, Ui.lp(-1, -2));
    }

    private boolean upToNavKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        return false;
    }

    @Override
    public void onShow() {
        refreshProfileHeader();
        selectSection(secIdx);
    }

    @Override
    public void refresh() {
        refreshProfileHeader();
        selectSection(secIdx);
    }

    private void refreshProfileHeader() {
        boolean logged = App.get().api().loggedIn();
        int savedCount = App.get().accounts().count();
        primaryAuthBtn.setText(logged ? "添加新账号" : "扫码登录");
        switchAcctBtn.setVisibility(savedCount > 0 ? VISIBLE : GONE);
        switchAcctBtn.setText(logged ? ("切换账号 (" + savedCount + ")") : ("已存账号 (" + savedCount + ")"));

        if (!logged) {
            avatarView.setImageDrawable(null);
            nameText.setText("游客浏览模式");
            badgeText.setVisibility(GONE);
            statsText.setText("免登录即可畅享全站视频与完整双源弹幕 · 扫码登录可同步大会员 4K/1080P60 与收藏动态");
            return;
        }

        AccountVault.AccountRecord rec = App.get().accounts().activeRecord();
        if (rec != null) {
            nameText.setText(rec.displayName());
            if (!rec.avatar.isEmpty()) Images.load(rec.avatar, avatarView, Ui.dp(getContext(), 58), -1);
            if (rec.isVip() || rec.level > 0) {
                badgeText.setText((rec.isVip() ? "大会员 " : "") + (rec.level > 0 ? ("Lv." + rec.level) : ""));
                badgeText.setVisibility(VISIBLE);
            }
        }

        Async.run(() -> App.get().api().fetchSelfProfile(), (u, err) -> {
            if (u == null) return;
            App.get().accounts().updateActiveProfile(u);
            nameText.setText(u.name);
            Images.load(u.fixAvatar(), avatarView, Ui.dp(getContext(), 58), -1);
            String badge = (u.isVip() ? (u.vipLabel.isEmpty() ? "大会员" : u.vipLabel) + " · " : "")
                    + "Lv." + u.level;
            badgeText.setText(badge);
            badgeText.setVisibility(VISIBLE);
            statsText.setText("UID " + u.mid + "  ·  硬币 " + u.coins
                    + "  ·  关注 " + VideoItem.formatCount(u.following)
                    + "  ·  粉丝 " + VideoItem.formatCount(u.follower));
        });
    }

    public void selectSection(int idx) {
        secIdx = idx;
        for (int i = 0; i < secBtns.length; i++) Ui.setSelectedState(secBtns[i], i == secIdx);
        folderScroll.setVisibility(secIdx == 1 ? VISIBLE : GONE);
        boolean isSettings = (secIdx == 4);
        grid.setVisibility(isSettings ? GONE : VISIBLE);
        statusText.setVisibility(isSettings ? GONE : VISIBLE);
        settingsCol.setVisibility(isSettings ? VISIBLE : GONE);

        if (isSettings) {
            spinner.setVisibility(GONE);
            rebuildSettingsList();
        } else if (secIdx == 0) {
            loadHistory();
        } else if (secIdx == 1) {
            loadFavorites();
        } else if (secIdx == 2) {
            loadToView();
        } else if (secIdx == 3) {
            loadLanInbox();
        }
    }

    private void loadHistory() {
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在同步观看历史…");
        final List<VideoItem> local = App.get().store().localHistory();
        Async.run(() -> App.get().api().cloudHistory(), (cloud, err) -> {
            spinner.setVisibility(GONE);
            Map<String, VideoItem> merged = new LinkedHashMap<>();
            for (VideoItem v : local) merged.put(v.canonicalId(), v);
            if (cloud != null) {
                for (VideoItem cv : cloud) {
                    if (!merged.containsKey(cv.canonicalId())) {
                        merged.put(cv.canonicalId(), cv);
                    }
                }
            }
            currentVideos.clear();
            currentVideos.addAll(merged.values());
            List<CardGrid.Card> cards = new ArrayList<>();
            for (VideoItem v : currentVideos) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
            statusText.setText(currentVideos.isEmpty()
                    ? "暂无观看记录"
                    : ("最近观看 " + currentVideos.size() + " 条（点击自动从上次进度续播）"));
        });
    }

    private void loadFavorites() {
        if (!App.get().api().loggedIn()) {
            grid.clear();
            folderRow.removeAllViews();
            statusText.setText("扫码登录后即可在大屏浏览所有收藏夹");
            return;
        }
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在加载收藏夹…");
        Async.run(() -> App.get().api().favFolders(), (list, err) -> {
            if (list == null || list.isEmpty()) {
                spinner.setVisibility(GONE);
                grid.clear();
                statusText.setText("暂无收藏夹");
                return;
            }
            folders.clear();
            folders.addAll(list);
            if (folderIdx >= folders.size()) folderIdx = 0;
            rebuildFolderChips();
            loadSingleFavFolder(folders.get(folderIdx));
        });
    }

    private void rebuildFolderChips() {
        Context c = getContext();
        folderRow.removeAllViews();
        for (int i = 0; i < folders.size(); i++) {
            final int idx = i;
            UserProfile.FavFolder f = folders.get(i);
            TextView b = Ui.action(c, f.title + " (" + f.mediaCount + ")", -1, i == folderIdx);
            b.setMinHeight(Ui.dp(c, 36));
            b.setOnClickListener(v -> {
                folderIdx = idx;
                rebuildFolderChips();
                loadSingleFavFolder(folders.get(idx));
            });
            folderRow.addView(b, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 8), 0, 0, 0));
        }
    }

    private void loadSingleFavFolder(final UserProfile.FavFolder folder) {
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在加载「" + folder.title + "」…");
        Async.run(() -> App.get().api().favFolderVideos(folder.id, 1), (list, err) -> {
            spinner.setVisibility(GONE);
            currentVideos.clear();
            if (list != null) currentVideos.addAll(list);
            List<CardGrid.Card> cards = new ArrayList<>();
            for (VideoItem v : currentVideos) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
            statusText.setText("收藏夹「" + folder.title + "」· " + currentVideos.size() + " 个视频");
        });
    }

    private void loadToView() {
        if (!App.get().api().loggedIn()) {
            grid.clear();
            statusText.setText("扫码登录后可同步「稍后再看」列表");
            return;
        }
        spinner.setVisibility(VISIBLE);
        statusText.setText("正在加载稍后再看…");
        Async.run(() -> App.get().api().toViewList(), (list, err) -> {
            spinner.setVisibility(GONE);
            currentVideos.clear();
            if (list != null) currentVideos.addAll(list);
            List<CardGrid.Card> cards = new ArrayList<>();
            for (VideoItem v : currentVideos) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
            statusText.setText(currentVideos.isEmpty() ? "稍后再看列表为空" : ("稍后再看 · 共 " + currentVideos.size() + " 条"));
        });
    }

    private void loadLanInbox() {
        spinner.setVisibility(GONE);
        List<Store.ShareEntry> entries = App.get().store().shares();
        List<CardGrid.Card> cards = new ArrayList<>();
        for (Store.ShareEntry e : entries) {
            CardGrid.Card c = new CardGrid.Card();
            c.id = e.id;
            c.title = e.title.isEmpty() ? e.id : e.title;
            c.topBadge = "live".equals(e.targetType) ? "直播投送" : "手机投送";
            c.bottomBadge = e.id;
            c.subtitle = e.from;
            c.payload = e;
            cards.add(c);
        }
        grid.setData(cards);
        statusText.setText(entries.isEmpty()
                ? "暂无投送记录（在「搜索」页用手机扫码粘贴 B 站分享链接即可直投电视）"
                : ("手机局域网投送收件箱 · 共 " + entries.size() + " 条"));
    }

    private void openShareEntry(Store.ShareEntry e) {
        if (e == null) return;
        if ("live".equals(e.targetType)) {
            try {
                LiveRoom r = new LiveRoom();
                r.roomId = Long.parseLong(e.id);
                r.title = e.title;
                LivePlayerActivity.openSingle(getContext(), r);
            } catch (Exception ignored) {}
        } else if ("pgc_ss".equals(e.targetType)) {
            try { PgcDetailActivity.open(getContext(), Long.parseLong(e.id), 0L, e.title); } catch (Exception ignored) {}
        } else if ("pgc_ep".equals(e.targetType)) {
            try { PgcDetailActivity.open(getContext(), 0L, Long.parseLong(e.id), e.title); } catch (Exception ignored) {}
        } else {
            VideoItem v = new VideoItem();
            if ("av".equals(e.targetType)) {
                try { v.aid = Long.parseLong(e.id); } catch (Exception ignored) {}
            } else {
                v.bvid = e.id;
            }
            v.title = e.title;
            VideoPlayerActivity.openSingle(getContext(), v);
        }
    }

    private void rebuildSettingsList() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        Store s = App.get().store();
        settingsCol.removeAllViews();

        final int[] qns = {120, 116, 112, 80, 64, 32};
        final String[] qnLabels = {"4K 超清 (需大会员)", "1080P 60帧 (推荐)", "1080P 高码率", "1080P 高清", "720P 高清", "480P 清晰"};
        int curQnIdx = 1;
        for (int i = 0; i < qns.length; i++) if (qns[i] == s.preferredQualityQn()) curQnIdx = i;
        final int selQnIdx = curQnIdx;

        addSettingRow("默认首选清晰度", PlayStream.qualityName(s.preferredQualityQn()), row -> {
            if (act == null) return;
            TvDialog.choose(act, "默认首选清晰度", "若当前视频无该档位将自动降级匹配最佳可用流",
                    qnLabels, selQnIdx, row, pick -> {
                        s.setPreferredQualityQn(qns[pick]);
                        rebuildSettingsList();
                    });
        });

        addSettingRow("视频硬件编码偏好", s.preferHevc() ? "H.265 (HEVC 省流超清)" : "H.264 (AVC 全电视兼容最佳)", row -> {
            s.setPreferHevc(!s.preferHevc());
            rebuildSettingsList();
        });

        addSettingRow("播放完自动连播下一集", s.autoNext() ? "开启" : "关闭", row -> {
            s.setAutoNext(!s.autoNext());
            rebuildSettingsList();
        });

        addSettingRow("弹幕总开关（双源防丢守护已启用）", s.danmakuOn() ? "开启" : "关闭", row -> {
            s.setDanmakuOn(!s.danmakuOn());
            rebuildSettingsList();
        });

        addSettingRow("弹幕显示区域", BiliDanmakuView.AREA_LABELS[Math.min(3, Math.max(0, s.danmakuArea()))], row -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕显示区域", null, BiliDanmakuView.AREA_LABELS, s.danmakuArea(), row, pick -> {
                s.setDanmakuArea(pick);
                rebuildSettingsList();
            });
        });

        addSettingRow("弹幕字号大小", BiliDanmakuView.SIZE_LABELS[Math.min(3, Math.max(0, s.danmakuSize()))], row -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕字号大小", null, BiliDanmakuView.SIZE_LABELS, s.danmakuSize(), row, pick -> {
                s.setDanmakuSize(pick);
                rebuildSettingsList();
            });
        });

        addSettingRow("弹幕不透明度", BiliDanmakuView.ALPHA_LABELS[Math.min(3, Math.max(0, s.danmakuAlpha()))], row -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕不透明度", null, BiliDanmakuView.ALPHA_LABELS, s.danmakuAlpha(), row, pick -> {
                s.setDanmakuAlpha(pick);
                rebuildSettingsList();
            });
        });

        addSettingRow("弹幕滚动速度", BiliDanmakuView.SPEED_LABELS[Math.min(2, Math.max(0, s.danmakuSpeed()))], row -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕滚动速度", null, BiliDanmakuView.SPEED_LABELS, s.danmakuSpeed(), row, pick -> {
                s.setDanmakuSpeed(pick);
                rebuildSettingsList();
            });
        });

        addSettingRow("弹幕智能屏蔽等级", BiliDanmakuView.SHIELD_LABELS[Math.min(2, Math.max(0, s.danmakuShieldLevel()))], row -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕智能屏蔽等级", "基于 B 站云端弹幕 AI 权重过滤低质刷屏",
                    BiliDanmakuView.SHIELD_LABELS, s.danmakuShieldLevel(), row, pick -> {
                        s.setDanmakuShieldLevel(pick);
                        rebuildSettingsList();
                    });
        });

        addSettingRow("顶部 / 底部 / 彩色弹幕显示",
                (s.danmakuAllowTop() ? "顶✓ " : "顶× ")
                        + (s.danmakuAllowBottom() ? "底✓ " : "底× ")
                        + (s.danmakuAllowColor() ? "彩✓" : "纯白"), row -> {
                    if (act == null) return;
                    String[] opts = {
                            "顶部固定弹幕\t" + (s.danmakuAllowTop() ? "显示" : "隐藏"),
                            "底部固定弹幕\t" + (s.danmakuAllowBottom() ? "显示" : "隐藏"),
                            "彩色弹幕\t" + (s.danmakuAllowColor() ? "保留原色" : "统一纯白")
                    };
                    TvDialog.options(act, "弹幕类型开关", null, opts, -1, 0, row, pick -> {
                        if (pick == 0) s.setDanmakuAllowTop(!s.danmakuAllowTop());
                        else if (pick == 1) s.setDanmakuAllowBottom(!s.danmakuAllowBottom());
                        else s.setDanmakuAllowColor(!s.danmakuAllowColor());
                        rebuildSettingsList();
                    });
                });

        addSettingRow("界面外观主题", Ui.THEME_LABELS[Ui.themeMode(c)], row -> {
            int next = Ui.themeMode(c) == Ui.THEME_DARK ? Ui.THEME_LIGHT : Ui.THEME_DARK;
            Ui.saveTheme(c, next);
            if (host != null) host.applyThemeInPlace();
        });

        addSettingRow("清理图片与视频磁盘缓存", "释放电视存储空间", row -> {
            Images.clear();
            VideoCache.clearCache(c);
            if (host != null) host.notice("缓存已清理完毕");
        });

        String logPath = Diag.logFile() != null ? Diag.logFile().getAbsolutePath() : "内置诊断日志已开启";
        addSettingRow("关于 哔哩哔哩 TV v1.0.0", "全架构通用包 · 双源防丢弹幕 · " + logPath, row -> {
            if (host != null) host.notice("哔哩哔哩 TV v1.0.0 · 专为智能电视与投影仪打造");
        });
    }

    private interface RowAction { void run(View rowView); }

    private void addSettingRow(String title, String value, RowAction action) {
        Context c = getContext();
        LinearLayout row = Ui.row(c);
        row.setFocusable(true);
        row.setClickable(true);
        Ui.disableDefaultHighlight(row);
        Ui.padding(row, 20, 14, 18, 14);
        row.setBackground(Ui.round(c, Ui.SURFACE, 14));

        final TextView t = Ui.bold(c, title, 15f, Ui.TEXT);
        row.addView(t, Ui.lp(0, -2, 1f));
        final TextView v = Ui.text(c, value, 13.5f, Ui.ACCENT_TEXT, true);
        row.addView(v, Ui.margin(-2, -2, Ui.dp(c, 12), 0, Ui.dp(c, 8), 0));
        final IconView arrow = new IconView(c, IconView.CHEVRON_RIGHT, 16);
        arrow.setColor(Ui.TEXT_3);
        row.addView(arrow);

        row.setOnFocusChangeListener((view, has) -> {
            row.setBackground(has ? Ui.round(c, Ui.FOCUS_FILL, 14) : Ui.round(c, Ui.SURFACE, 14));
            t.setTextColor(has ? Ui.ON_FOCUS : Ui.TEXT);
            v.setTextColor(has ? Ui.ON_FOCUS : Ui.ACCENT_TEXT);
            arrow.setColor(has ? Ui.ON_FOCUS : Ui.TEXT_3);
        });
        row.setOnClickListener(view -> {
            if (action != null) action.run(row);
        });
        settingsCol.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 8)));
    }

    @Override
    public boolean focusFirst() {
        if (secIdx == 4 && settingsCol.getChildCount() > 0) {
            return Ui.forceFocus(settingsCol.getChildAt(0));
        }
        if (grid.size() > 0 && grid.focusFirst()) return true;
        return Ui.forceFocus(primaryAuthBtn);
    }
}

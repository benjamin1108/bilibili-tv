package tv.bilibili.lite.ui.page;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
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
import tv.bilibili.lite.ui.IconDrawable;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.AccountVault;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.PlaybackMemory;
import tv.bilibili.lite.util.RecommendMixer;
import tv.bilibili.lite.util.Store;
import tv.bilibili.lite.util.VideoCache;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零堆叠分栏式「我的」工作台（左侧固定侧边导航栏 + 右侧一屏内容/双列设置矩阵，全页零外层滚动）：
 * - 左栏：紧凑用户卡片（扫码登录 / 多账号秒切）+ 六大功能模块垂直导航；
 * - 右栏内容态：3×2 虚拟化大卡片舞台（收藏夹切换采用顶栏下拉浮层，告别多层胶囊堆叠）；
 * - 右栏设置态：将原 13 行长滚列表拆分为「画质与系统」「弹幕偏好」两组 2×3 宫格卡片，一屏全显零滚动。
 */
public final class MePage extends ShellPage {
    private static final String[] SECTIONS = {
            "最近观看", "我的收藏", "稍后再看", "手机投屏箱", "画质与系统", "弹幕偏好"
    };
    private static final int[] SECTION_ICONS = {
            IconView.HISTORY, IconView.STAR, IconView.PLAY, IconView.SHARE, IconView.QUALITY, IconView.DANMAKU_ON
    };
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1.0x 正常", "1.25x", "1.5x", "2.0x"};

    private final ImageView avatarView;
    private final TextView nameText;
    private final TextView badgeText;
    private final TextView statsText;
    private final TextView primaryAuthBtn;
    private final TextView switchAcctBtn;
    private final TextView[] secBtns = new TextView[SECTIONS.length];

    private final TextView stageTitle;
    private final TextView folderPickerBtn;
    private final TextView clearHistoryBtn;
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final FrameLayout contentStage;
    private final FrameLayout emptyHost;
    private final CardGrid grid;
    private final LinearLayout bentoCol;
    private TextView emptyActionBtn;

    private final List<VideoItem> currentVideos = new ArrayList<>();
    private final List<UserProfile.FavFolder> folders = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int secIdx = 0;
    private int folderIdx = 0;
    private int pendingHoverSec = -1;
    private final Runnable commitHoverSecTask = () -> {
        if (pendingHoverSec >= 0 && pendingHoverSec != secIdx) {
            selectSection(pendingHoverSec);
        }
        pendingHoverSec = -1;
    };

    public MePage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        LinearLayout split = Ui.row(c);
        split.setGravity(Gravity.TOP);
        split.setClipChildren(false);
        split.setClipToPadding(false);
        Ui.padding(split, 38, 10, 38, 16);
        addView(split, new LayoutParams(-1, -1));

        // ==================== 左侧固定导航侧栏 ====================
        LinearLayout rail = Ui.column(c);
        rail.setBackground(Ui.roundStroke(c, Ui.SURFACE, 16, Ui.SEPARATOR, 1f));
        Ui.padding(rail, 14, 14, 14, 14);
        split.addView(rail, Ui.margin(Ui.dp(c, 224), -1, 0, 0, Ui.dp(c, 22), 0));

        // 紧凑账号头卡
        LinearLayout userRow = Ui.row(c);
        int avPx = Ui.dp(c, 40);
        avatarView = new ImageView(c);
        avatarView.setScaleType(ImageView.ScaleType.FIT_XY);
        avatarView.setBackground(Ui.pill(c, Ui.SURFACE_2));
        userRow.addView(avatarView, Ui.margin(avPx, avPx, 0, 0, Ui.dp(c, 10), 0));

        LinearLayout nameCol = Ui.column(c);
        nameText = Ui.ellipsis(c, "游客模式", 14.5f, Ui.TEXT, 1);
        nameText.getPaint().setFakeBoldText(true);
        nameCol.addView(nameText);

        badgeText = Ui.text(c, "未登录", 10.5f, Ui.ACCENT_TEXT, true);
        nameCol.addView(badgeText, Ui.margin(-2, -2, 0, Ui.dp(c, 2), 0, 0));
        userRow.addView(nameCol, Ui.lp(0, -2, 1f));
        rail.addView(userRow);

        statsText = Ui.ellipsis(c, "免登录畅看全站与双源弹幕", 11f, Ui.TEXT_3, 1);
        rail.addView(statsText, Ui.margin(-1, -2, 0, Ui.dp(c, 7), 0, Ui.dp(c, 9)));

        LinearLayout authRow = Ui.row(c);
        primaryAuthBtn = Ui.action(c, "扫码登录", -1, true);
        primaryAuthBtn.setMinHeight(Ui.dp(c, 32));
        primaryAuthBtn.setTextSize(12f);
        primaryAuthBtn.setGravity(Gravity.CENTER);
        Ui.padding(primaryAuthBtn, 10, 0, 10, 0);
        primaryAuthBtn.setOnKeyListener(this::upToNavKey);
        primaryAuthBtn.setOnClickListener(v -> {
            if (host != null) host.openLogin(App.get().api().loggedIn());
        });
        authRow.addView(primaryAuthBtn, Ui.lp(0, Ui.dp(c, 32), 1f));

        switchAcctBtn = Ui.action(c, "切号", -1, false);
        switchAcctBtn.setMinHeight(Ui.dp(c, 32));
        switchAcctBtn.setTextSize(12f);
        switchAcctBtn.setGravity(Gravity.CENTER);
        Ui.padding(switchAcctBtn, 10, 0, 10, 0);
        switchAcctBtn.setOnKeyListener(this::upToNavKey);
        switchAcctBtn.setOnClickListener(v -> {
            if (host != null) host.openAccountSwitcher();
        });
        authRow.addView(switchAcctBtn, Ui.margin(-2, Ui.dp(c, 32), Ui.dp(c, 6), 0, 0, 0));
        rail.addView(authRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        View sep = new View(c);
        sep.setBackgroundColor(Ui.SEPARATOR);
        rail.addView(sep, Ui.margin(-1, Math.max(1, Ui.dp(c, 1)), 0, 0, 0, Ui.dp(c, 10)));

        // 六大模块侧边菜单（保持左对齐图标与文本轴线）
        for (int i = 0; i < SECTIONS.length; i++) {
            final int idx = i;
            TextView b = Ui.action(c, SECTIONS[i], SECTION_ICONS[i], i == 0);
            b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            b.setMinHeight(Ui.dp(c, 37));
            b.setTextSize(13f);
            Ui.padding(b, 14, 0, 12, 0);
            final View.OnFocusChangeListener baseFocus = b.getOnFocusChangeListener();
            b.setOnFocusChangeListener((v, has) -> {
                if (baseFocus != null) baseFocus.onFocusChange(v, has);
                if (has && secIdx != idx) {
                    pendingHoverSec = idx;
                    handler.removeCallbacks(commitHoverSecTask);
                    handler.postDelayed(commitHoverSecTask, 110L);
                }
            });
            b.setOnClickListener(v -> {
                handler.removeCallbacks(commitHoverSecTask);
                pendingHoverSec = -1;
                selectSection(idx);
            });
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (pendingHoverSec >= 0 && pendingHoverSec != secIdx) {
                        handler.removeCallbacks(commitHoverSecTask);
                        int target = pendingHoverSec;
                        pendingHoverSec = -1;
                        selectSection(target);
                    }
                    focusRightWorkspace();
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP && idx == 0) {
                    handler.removeCallbacks(commitHoverSecTask);
                    pendingHoverSec = -1;
                    Ui.forceFocus(primaryAuthBtn);
                    return true;
                }
                return false;
            });
            secBtns[i] = b;
            rail.addView(b, Ui.margin(-1, Ui.dp(c, 37), 0, i == 0 ? 0 : Ui.dp(c, 5), 0, 0));
        }

        TextView update = Ui.action(c, "检查更新", IconView.REFRESH, false);
        update.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        update.setMinHeight(Ui.dp(c, 37));
        update.setTextSize(13f);
        Ui.padding(update, 14, 0, 12, 0);
        update.setOnFocusChangeListener((v, has) -> {
            Ui.buttonState(update, has, false);
            if (has) {
                handler.removeCallbacks(commitHoverSecTask);
                pendingHoverSec = -1;
            }
        });
        update.setOnClickListener(v -> host.checkForUpdates());
        rail.addView(update, Ui.margin(-1, Ui.dp(c, 37), 0, Ui.dp(c, 5), 0, 0));

        // ==================== 右侧固定一屏工作台 ====================
        LinearLayout rightStage = Ui.column(c);
        rightStage.setClipChildren(false);
        rightStage.setClipToPadding(false);
        split.addView(rightStage, Ui.lp(0, -1, 1f));

        LinearLayout stageHead = Ui.row(c);
        stageTitle = Ui.bold(c, SECTIONS[0], 17f, Ui.TEXT);
        stageHead.addView(stageTitle);

        folderPickerBtn = Ui.action(c, "默认收藏夹 ▾", -1, false);
        folderPickerBtn.setMinHeight(Ui.dp(c, 34));
        folderPickerBtn.setTextSize(12.5f);
        Ui.padding(folderPickerBtn, 13, 0, 13, 0);
        folderPickerBtn.setVisibility(GONE);
        folderPickerBtn.setOnKeyListener(this::upToNavKey);
        folderPickerBtn.setOnClickListener(v -> openFolderPickerDialog());
        stageHead.addView(folderPickerBtn, Ui.margin(-2, Ui.dp(c, 34), Ui.dp(c, 12), 0, 0, 0));

        clearHistoryBtn = Ui.action(c, "清空记录", IconView.TRASH, false);
        clearHistoryBtn.setMinHeight(Ui.dp(c, 34));
        clearHistoryBtn.setTextSize(12f);
        Ui.padding(clearHistoryBtn, 12, 0, 12, 0);
        clearHistoryBtn.setVisibility(GONE);
        clearHistoryBtn.setOnKeyListener(this::upToNavKey);
        clearHistoryBtn.setOnClickListener(v -> {
            App.get().store().clearLocalHistory();
            PlaybackMemory.clearAll();
            loadHistory();
        });
        stageHead.addView(clearHistoryBtn, Ui.margin(-2, Ui.dp(c, 34), Ui.dp(c, 12), 0, 0, 0));

        stageHead.addView(new View(c), Ui.lp(0, 1, 1f));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        stageHead.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.text(c, "", 12f, Ui.TEXT_3, true);
        stageHead.addView(pageInfoText);

        rightStage.addView(stageHead, Ui.margin(-1, Ui.dp(c, 36), 0, 0, 0, Ui.dp(c, 12)));

        contentStage = new FrameLayout(c);
        contentStage.setClipChildren(false);
        contentStage.setClipToPadding(false);
        rightStage.addView(contentStage, Ui.lp(-1, 0, 1f));

        emptyHost = new FrameLayout(c);
        emptyHost.setVisibility(GONE);
        contentStage.addView(emptyHost, new FrameLayout.LayoutParams(-1, -1));

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setCustomColumns(3);
        grid.setOnPick((card, index) -> {
            if (card.payload instanceof VideoItem) {
                VideoPlayerActivity.openPlaylist(getContext(), currentVideos, index);
            } else if (card.payload instanceof Store.ShareEntry) {
                openShareEntry((Store.ShareEntry) card.payload);
            }
        });
        grid.setOnExitLeft(() -> Ui.forceFocus(secBtns[secIdx]));
        grid.setOnExitTop(() -> {
            if (folderPickerBtn.getVisibility() == VISIBLE) Ui.forceFocus(folderPickerBtn);
            else if (clearHistoryBtn.getVisibility() == VISIBLE) Ui.forceFocus(clearHistoryBtn);
            else if (host != null) host.focusTopNav();
        });
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (secIdx < 4 && totalItems > 0) {
                pageInfoText.setText(curPage + " / " + totalPages + " 页 · 共 " + totalItems + " 条");
            }
        });
        contentStage.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        bentoCol = Ui.column(c);
        bentoCol.setVisibility(GONE);
        rightStage.addView(bentoCol, Ui.lp(-1, 0, 1f));
    }

    private void showWorkspaceEmpty(int icon, String title, String desc,
                                    String actionLabel, int actionIcon, Runnable onAction) {
        emptyHost.removeAllViews();
        TextView[] holder = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(getContext(), icon, title, desc,
                actionLabel, actionIcon, onAction, holder);
        emptyActionBtn = holder[0];
        if (emptyActionBtn != null) {
            emptyActionBtn.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        Ui.forceFocus(secBtns[secIdx]);
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        if (host != null) host.focusTopNav();
                        return true;
                    }
                }
                return false;
            });
        }
        emptyHost.addView(card, new FrameLayout.LayoutParams(Ui.dp(getContext(), 430), -2, Gravity.CENTER));
        emptyHost.setVisibility(VISIBLE);
        grid.setVisibility(GONE);
    }

    private void hideWorkspaceEmpty() {
        emptyHost.setVisibility(GONE);
        emptyActionBtn = null;
        grid.setVisibility(VISIBLE);
    }

    private boolean upToNavKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        return false;
    }

    private void focusRightWorkspace() {
        if (secIdx >= 4 && bentoCol.getChildCount() > 0) {
            View firstRow = bentoCol.getChildAt(0);
            if (firstRow instanceof LinearLayout && ((LinearLayout) firstRow).getChildCount() > 0) {
                Ui.forceFocus(((LinearLayout) firstRow).getChildAt(0));
                return;
            }
        }
        if (emptyHost.getVisibility() == VISIBLE && emptyActionBtn != null) {
            Ui.forceFocus(emptyActionBtn);
            return;
        }
        if (grid.getVisibility() == VISIBLE && grid.size() > 0) {
            grid.focusFirst();
        } else if (folderPickerBtn.getVisibility() == VISIBLE) {
            Ui.forceFocus(folderPickerBtn);
        }
    }

    @Override
    public void onShow() {
        refreshProfileHeader();
        selectSection(secIdx);
    }

    @Override
    public void onHide() {
        handler.removeCallbacks(commitHoverSecTask);
        pendingHoverSec = -1;
    }

    @Override
    public void refresh() {
        refreshProfileHeader();
        selectSection(secIdx);
    }

    private void refreshProfileHeader() {
        boolean logged = App.get().api().loggedIn();
        int savedCount = App.get().accounts().count();
        primaryAuthBtn.setText(logged ? "+ 新账号" : "扫码登录");
        switchAcctBtn.setVisibility(savedCount > 0 ? VISIBLE : GONE);
        switchAcctBtn.setText("切号(" + savedCount + ")");

        if (!logged) {
            int pad = Ui.dp(getContext(), 10);
            avatarView.setPadding(pad, pad, pad, pad);
            avatarView.setTag(null);
            avatarView.setImageDrawable(new IconDrawable(IconView.USER, Ui.BILI_PINK));
            nameText.setText("游客模式");
            badgeText.setText("未登录");
            statsText.setText("扫码同步 4K 与大会员收藏");
            return;
        }
        avatarView.setPadding(0, 0, 0, 0);

        AccountVault.AccountRecord rec = App.get().accounts().activeRecord();
        if (rec != null) {
            nameText.setText(rec.displayName());
            if (!rec.avatar.isEmpty()) Images.load(rec.avatar, avatarView, Ui.dp(getContext(), 40), -1);
            badgeText.setText((rec.isVip() ? "大会员 " : "") + (rec.level > 0 ? ("Lv." + rec.level) : "已登录"));
        }

        Async.run(() -> App.get().api().fetchSelfProfile(), (u, err) -> {
            if (u == null) return;
            App.get().accounts().updateActiveProfile(u);
            nameText.setText(u.name);
            Images.load(u.fixAvatar(), avatarView, Ui.dp(getContext(), 40), -1);
            badgeText.setText((u.isVip() ? (u.vipLabel.isEmpty() ? "大会员" : u.vipLabel) + " · " : "") + "Lv." + u.level);
            statsText.setText("硬币 " + u.coins + " · 关注 " + VideoItem.formatCount(u.following));
        });
    }

    public void selectSection(int idx) {
        secIdx = Math.max(0, Math.min(SECTIONS.length - 1, idx));
        for (int i = 0; i < secBtns.length; i++) Ui.setSelectedState(secBtns[i], i == secIdx);
        stageTitle.setText(SECTIONS[secIdx]);

        boolean isSettings = (secIdx >= 4);
        folderPickerBtn.setVisibility(secIdx == 1 && !folders.isEmpty() ? VISIBLE : GONE);
        clearHistoryBtn.setVisibility(secIdx == 0 && !currentVideos.isEmpty() ? VISIBLE : GONE);
        contentStage.setVisibility(isSettings ? GONE : VISIBLE);
        bentoCol.setVisibility(isSettings ? VISIBLE : GONE);

        if (secIdx == 4) {
            spinner.setVisibility(GONE);
            pageInfoText.setText("一屏直调 · 点击切换");
            rebuildPlaybackSettingsBento();
        } else if (secIdx == 5) {
            spinner.setVisibility(GONE);
            pageInfoText.setText("双源 60fps 防丢引擎已启用");
            rebuildDanmakuSettingsBento();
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
        pageInfoText.setText("同步中…");
        final List<VideoItem> local = App.get().store().localHistory();
        PlaybackMemory.hydrateFromHistory(local);
        Async.run(() -> App.get().api().cloudHistory(), (cloud, err) -> {
            spinner.setVisibility(GONE);
            Map<String, VideoItem> merged = new LinkedHashMap<>();
            PlaybackMemory.Record lastMem = PlaybackMemory.sessionLast();
            if (lastMem != null && !lastMem.canonicalId.isEmpty()) {
                merged.put(lastMem.canonicalId, lastMem.toVideoItem());
            }
            for (VideoItem v : local) {
                if (!merged.containsKey(v.canonicalId())) merged.put(v.canonicalId(), v);
            }
            if (cloud != null) {
                PlaybackMemory.hydrateFromCloudHistory(cloud);
                for (VideoItem cv : cloud) {
                    if (!merged.containsKey(cv.canonicalId())) merged.put(cv.canonicalId(), cv);
                }
            }
            currentVideos.clear();
            currentVideos.addAll(merged.values());
            clearHistoryBtn.setVisibility(secIdx == 0 && !currentVideos.isEmpty() ? VISIBLE : GONE);
            if (currentVideos.isEmpty()) {
                grid.clear();
                pageInfoText.setText("");
                showWorkspaceEmpty(IconView.HISTORY, "暂无观看记录",
                        "您播放过的视频会自动在此记录观看进度，随时点击即可精准续播。",
                        null, -1, null);
                return;
            }
            hideWorkspaceEmpty();
            List<CardGrid.Card> cards = new ArrayList<>();
            for (VideoItem v : currentVideos) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
        });
    }

    private void loadFavorites() {
        if (!App.get().api().loggedIn()) {
            grid.clear();
            folderPickerBtn.setVisibility(GONE);
            pageInfoText.setText("");
            showWorkspaceEmpty(IconView.STAR, "扫码登录后同步收藏夹",
                    "登录 B 站账号即可在大屏同步全部收藏夹与视频合集。",
                    "手机扫码登录", IconView.USER,
                    () -> { if (host != null) host.openLogin(false); });
            return;
        }
        emptyHost.setVisibility(GONE);
        spinner.setVisibility(VISIBLE);
        pageInfoText.setText("加载收藏夹…");
        Async.run(() -> App.get().api().favFolders(), (list, err) -> {
            if (list == null || list.isEmpty()) {
                spinner.setVisibility(GONE);
                grid.clear();
                folderPickerBtn.setVisibility(GONE);
                pageInfoText.setText("");
                showWorkspaceEmpty(IconView.STAR, "暂无收藏夹内容",
                        "在手机或网页端收藏的视频会自动同步到此处。",
                        "刷新", IconView.REFRESH, this::loadFavorites);
                return;
            }
            folders.clear();
            folders.addAll(list);
            if (folderIdx >= folders.size()) folderIdx = 0;
            updateFolderPickerLabel();
            loadSingleFavFolder(folders.get(folderIdx));
        });
    }

    private void updateFolderPickerLabel() {
        if (folders.isEmpty() || secIdx != 1) {
            folderPickerBtn.setVisibility(GONE);
            return;
        }
        UserProfile.FavFolder f = folders.get(folderIdx);
        folderPickerBtn.setText(f.title + " (" + f.mediaCount + ") ▾");
        folderPickerBtn.setVisibility(VISIBLE);
    }

    private void openFolderPickerDialog() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        if (act == null || folders.isEmpty()) return;
        String[] labels = new String[folders.size()];
        for (int i = 0; i < folders.size(); i++) {
            UserProfile.FavFolder f = folders.get(i);
            labels[i] = f.title + " (" + f.mediaCount + ")";
        }
        TvDialog.choose(act, "切换收藏夹", null, labels, folderIdx, folderPickerBtn, pick -> {
            folderIdx = pick;
            updateFolderPickerLabel();
            loadSingleFavFolder(folders.get(pick));
        });
    }

    private void loadSingleFavFolder(final UserProfile.FavFolder folder) {
        spinner.setVisibility(VISIBLE);
        pageInfoText.setText("加载中…");
        Async.run(() -> App.get().api().favFolderVideos(folder.id, 1), (list, err) -> {
            spinner.setVisibility(GONE);
            currentVideos.clear();
            if (list != null) currentVideos.addAll(list);
            if (currentVideos.isEmpty()) {
                grid.clear();
                pageInfoText.setText("");
                showWorkspaceEmpty(IconView.STAR, "该收藏夹暂无视频",
                        "可点击上方按钮切换其他收藏夹浏览。",
                        null, -1, null);
                return;
            }
            hideWorkspaceEmpty();
            List<CardGrid.Card> cards = new ArrayList<>();
            for (VideoItem v : currentVideos) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
        });
    }

    private void loadToView() {
        if (!App.get().api().loggedIn()) {
            grid.clear();
            pageInfoText.setText("");
            showWorkspaceEmpty(IconView.PLAY, "扫码登录后同步稍后再看",
                    "在手机或网页端添加至「稍后再看」的视频将自动同步到大屏。",
                    "手机扫码登录", IconView.USER,
                    () -> { if (host != null) host.openLogin(false); });
            return;
        }
        emptyHost.setVisibility(GONE);
        spinner.setVisibility(VISIBLE);
        pageInfoText.setText("加载中…");
        Async.run(() -> App.get().api().toViewList(), (list, err) -> {
            spinner.setVisibility(GONE);
            currentVideos.clear();
            if (list != null) currentVideos.addAll(list);
            if (currentVideos.isEmpty()) {
                grid.clear();
                pageInfoText.setText("");
                showWorkspaceEmpty(IconView.PLAY, "稍后再看列表为空",
                        "遇到想留到大屏慢慢看的视频，在手机端加入稍后再看即可。",
                        "刷新", IconView.REFRESH, this::loadToView);
                return;
            }
            hideWorkspaceEmpty();
            List<CardGrid.Card> cards = new ArrayList<>();
            for (VideoItem v : currentVideos) cards.add(CardGrid.Card.fromVideo(v));
            grid.setData(cards);
        });
    }

    private void loadLanInbox() {
        spinner.setVisibility(GONE);
        List<Store.ShareEntry> entries = App.get().store().shares();
        if (entries.isEmpty()) {
            grid.clear();
            pageInfoText.setText("");
            showWorkspaceEmpty(IconView.SHARE, "手机投屏收件箱为空",
                    "手机与电视连接同一 Wi-Fi，扫码即可粘贴 B 站分享链接或 BV 号一键投送到电视播放。",
                    "显示手机投屏二维码", IconView.SHARE, () -> host.openPhoneHelper(false));
            return;
        }
        hideWorkspaceEmpty();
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

    // ==================== 一屏 2×3 宫格设置（零纵向滚动） ====================
    private interface BentoAction { void run(View cardView); }

    private static final class BentoItem {
        final String title;
        final String value;
        final String hint;
        final BentoAction action;

        BentoItem(String title, String value, String hint, BentoAction action) {
            this.title = title;
            this.value = value;
            this.hint = hint;
            this.action = action;
        }
    }

    private void rebuildPlaybackSettingsBento() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        Store s = App.get().store();

        final int[] qns = {120, 116, 112, 80, 64, 32};
        final String[] qnLabels = {"4K 超清 (大会员)", "1080P 60帧 (推荐)", "1080P 高码率", "1080P 高清", "720P 高清", "480P 清晰"};
        int curQnIdx = 1;
        for (int i = 0; i < qns.length; i++) if (qns[i] == s.preferredQualityQn()) curQnIdx = i;
        final int selQnIdx = curQnIdx;
        int spIdx = Math.max(0, Math.min(SPEED_LABELS.length - 1, s.speedIndex()));

        List<BentoItem> items = new ArrayList<>();
        items.add(new BentoItem("默认首选清晰度", PlayStream.qualityName(s.preferredQualityQn()),
                "无对应档位时自动匹配最高可用流", card -> {
            if (act == null) return;
            TvDialog.choose(act, "默认首选清晰度", null, qnLabels, selQnIdx, card, pick -> {
                s.setPreferredQualityQn(qns[pick]);
                rebuildPlaybackSettingsBento();
            });
        }));

        items.add(new BentoItem("推荐流破圈探索比例", s.exploreShortLabel(),
                "在兴趣流中零重复穿插热门与少看分区内容", card -> {
            if (act == null) return;
            TvDialog.choose(act, "推荐流破圈探索比例",
                    "在您的个人兴趣推荐流中，无重复穿插全站热门与平时少看分区的优质视频",
                    Store.EXPLORE_OPTION_LINES, s.exploreRatioIndex(), card, pick -> {
                        s.setExploreRatioIndex(pick);
                        RecommendMixer.shared().onRatioChanged();
                        rebuildPlaybackSettingsBento();
                        if (host != null) host.notice("推荐流策略已更新：" + s.exploreShortLabel());
                    });
        }));

        items.add(new BentoItem("视频硬件解码器", s.preferHevc() ? "H.265 (HEVC 省流)" : "H.264 (AVC 兼容最佳)",
                "老款电视盒建议保持 H.264", card -> {
            s.setPreferHevc(!s.preferHevc());
            rebuildPlaybackSettingsBento();
        }));

        items.add(new BentoItem("倍速与自动连播",
                SPEED_LABELS[spIdx] + " · " + (s.autoNext() ? "连播开" : "连播关"),
                "全屏播放按 ↑ / ↓ 可随时无限切视频", card -> {
            if (act == null) return;
            String[] subOpts = {
                    "默认播放倍速\t" + SPEED_LABELS[spIdx],
                    "播完自动连播下一条\t" + (s.autoNext() ? "开启" : "关闭")
            };
            TvDialog.options(act, "倍速与连播设置", null, subOpts, -1, 0, card, sub -> {
                if (sub == 0) {
                    TvDialog.choose(act, "默认播放倍速", null, SPEED_LABELS, spIdx, card, pick -> {
                        s.setSpeedIndex(pick);
                        rebuildPlaybackSettingsBento();
                    });
                } else {
                    s.setAutoNext(!s.autoNext());
                    rebuildPlaybackSettingsBento();
                }
            });
        }));

        items.add(new BentoItem("界面外观主题", Ui.THEME_LABELS[Ui.themeMode(c)],
                "深色影院护眼 / 浅色日间清爽", card -> {
            int next = Ui.themeMode(c) == Ui.THEME_DARK ? Ui.THEME_LIGHT : Ui.THEME_DARK;
            Ui.saveTheme(c, next);
            if (host != null) host.applyThemeInPlace();
        }));

        items.add(new BentoItem("清理磁盘缓存", "释放图片与视频空间",
                "保留登录状态、搜索和观看记录", card -> {
            Images.clear();
            VideoCache.clearCache(c);
            if (host != null) host.notice("图片与视频缓存已清理完毕");
        }));

        renderBentoGrid(items);
    }

    private void rebuildDanmakuSettingsBento() {
        Context c = getContext();
        Activity act = (c instanceof Activity) ? (Activity) c : App.get().currentActivity();
        Store s = App.get().store();

        List<BentoItem> items = new ArrayList<>();
        items.add(new BentoItem("弹幕总开关", s.danmakuOn() ? "已开启" : "已关闭",
                "Protobuf 分片 + XML 全量双源守护", card -> {
            s.setDanmakuOn(!s.danmakuOn());
            rebuildDanmakuSettingsBento();
        }));

        items.add(new BentoItem("显示区域占比",
                BiliDanmakuView.AREA_LABELS[Math.min(3, Math.max(0, s.danmakuArea()))],
                "控制同屏弹幕占用的纵向画面高度", card -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕显示区域", null, BiliDanmakuView.AREA_LABELS, s.danmakuArea(), card, pick -> {
                s.setDanmakuArea(pick);
                rebuildDanmakuSettingsBento();
            });
        }));

        items.add(new BentoItem("弹幕字号大小",
                BiliDanmakuView.SIZE_LABELS[Math.min(3, Math.max(0, s.danmakuSize()))],
                "大屏远距离观看推荐「标准」或「大」", card -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕字号大小", null, BiliDanmakuView.SIZE_LABELS, s.danmakuSize(), card, pick -> {
                s.setDanmakuSize(pick);
                rebuildDanmakuSettingsBento();
            });
        }));

        items.add(new BentoItem("弹幕不透明度",
                BiliDanmakuView.ALPHA_LABELS[Math.min(3, Math.max(0, s.danmakuAlpha()))],
                "降低透明度可减少对字幕与人物遮挡", card -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕不透明度", null, BiliDanmakuView.ALPHA_LABELS, s.danmakuAlpha(), card, pick -> {
                s.setDanmakuAlpha(pick);
                rebuildDanmakuSettingsBento();
            });
        }));

        items.add(new BentoItem("弹幕飞行速度",
                BiliDanmakuView.SPEED_LABELS[Math.min(2, Math.max(0, s.danmakuSpeed()))],
                "运动学防追尾碰撞引擎自动排轨", card -> {
            if (act == null) return;
            TvDialog.choose(act, "弹幕飞行速度", null, BiliDanmakuView.SPEED_LABELS, s.danmakuSpeed(), card, pick -> {
                s.setDanmakuSpeed(pick);
                rebuildDanmakuSettingsBento();
            });
        }));

        String typeVal = BiliDanmakuView.SHIELD_LABELS[Math.min(2, Math.max(0, s.danmakuShieldLevel()))]
                + " · " + (s.danmakuAllowTop() ? "顶✓" : "顶×")
                + (s.danmakuAllowBottom() ? " 底✓" : " 底×")
                + (s.danmakuAllowColor() ? " 彩✓" : " 白");
        items.add(new BentoItem("智能屏蔽与类型过滤", typeVal,
                "云端 AI 权重防刷屏 + 顶/底/彩色开关", card -> {
            if (act == null) return;
            String[] opts = {
                    "智能防刷屏等级\t" + BiliDanmakuView.SHIELD_LABELS[s.danmakuShieldLevel()],
                    "顶部固定弹幕\t" + (s.danmakuAllowTop() ? "显示" : "隐藏"),
                    "底部固定弹幕\t" + (s.danmakuAllowBottom() ? "显示" : "隐藏"),
                    "彩色弹幕\t" + (s.danmakuAllowColor() ? "保留原色" : "统一纯白")
            };
            TvDialog.options(act, "智能屏蔽与类型过滤", null, opts, -1, 0, card, pick -> {
                if (pick == 0) {
                    TvDialog.choose(act, "智能防刷屏等级", null, BiliDanmakuView.SHIELD_LABELS, s.danmakuShieldLevel(), card, p -> {
                        s.setDanmakuShieldLevel(p);
                        rebuildDanmakuSettingsBento();
                    });
                } else if (pick == 1) {
                    s.setDanmakuAllowTop(!s.danmakuAllowTop());
                    rebuildDanmakuSettingsBento();
                } else if (pick == 2) {
                    s.setDanmakuAllowBottom(!s.danmakuAllowBottom());
                    rebuildDanmakuSettingsBento();
                } else {
                    s.setDanmakuAllowColor(!s.danmakuAllowColor());
                    rebuildDanmakuSettingsBento();
                }
            });
        }));

        renderBentoGrid(items);
    }

    private void renderBentoGrid(List<BentoItem> items) {
        Context c = getContext();
        bentoCol.removeAllViews();
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            final int colIdx = i % 2;
            final int rowIdx = i / 2;
            if (colIdx == 0) {
                row = Ui.row(c);
                LinearLayout.LayoutParams rlp = Ui.lp(-1, 0, 1f);
                if (rowIdx > 0) rlp.topMargin = Ui.dp(c, 12);
                bentoCol.addView(row, rlp);
            }
            final BentoItem item = items.get(i);
            final LinearLayout card = Ui.column(c);
            card.setFocusable(true);
            card.setClickable(true);
            card.setGravity(Gravity.CENTER_VERTICAL);
            Ui.disableDefaultHighlight(card);
            Ui.padding(card, 20, 14, 20, 14);
            card.setBackground(Ui.roundStroke(c, Ui.SURFACE, 14, Ui.SEPARATOR, 1f));

            LinearLayout topLine = Ui.row(c);
            final TextView title = Ui.bold(c, item.title, 15f, Ui.TEXT);
            topLine.addView(title, Ui.lp(0, -2, 1f));
            final TextView val = Ui.text(c, item.value, 13f, Ui.ACCENT_TEXT, true);
            val.setSingleLine(true);
            topLine.addView(val, Ui.margin(-2, -2, Ui.dp(c, 8), 0, 0, 0));
            card.addView(topLine);

            final TextView hint = Ui.ellipsis(c, item.hint, 11.5f, Ui.TEXT_3, 1);
            card.addView(hint, Ui.margin(-1, -2, 0, Ui.dp(c, 6), 0, 0));

            card.setOnFocusChangeListener((v, has) -> {
                card.setBackground(has
                        ? Ui.round(c, Ui.FOCUS_FILL, 14)
                        : Ui.roundStroke(c, Ui.SURFACE, 14, Ui.SEPARATOR, 1f));
                title.setTextColor(has ? Ui.ON_FOCUS : Ui.TEXT);
                val.setTextColor(has ? Ui.ON_FOCUS : Ui.ACCENT_TEXT);
                hint.setTextColor(has ? 0xCC18060D : Ui.TEXT_3);
            });
            card.setOnClickListener(v -> {
                if (item.action != null) item.action.run(card);
            });
            card.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && colIdx == 0) {
                    Ui.forceFocus(secBtns[secIdx]);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && rowIdx == 0) {
                    if (host != null) host.focusTopNav();
                    return true;
                }
                return false;
            });

            LinearLayout.LayoutParams clp = Ui.lp(0, -1, 1f);
            if (colIdx > 0) clp.leftMargin = Ui.dp(c, 12);
            row.addView(card, clp);
        }
    }

    @Override
    public boolean focusFirst() {
        return Ui.forceFocus(secBtns[secIdx]);
    }
}

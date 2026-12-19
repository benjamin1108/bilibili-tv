package tv.bilibili.lite;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.page.DynamicPage;
import tv.bilibili.lite.ui.page.HomePage;
import tv.bilibili.lite.ui.page.HotPage;
import tv.bilibili.lite.ui.page.LivePage;
import tv.bilibili.lite.ui.page.MePage;
import tv.bilibili.lite.ui.page.PgcPage;
import tv.bilibili.lite.ui.page.SearchPage;
import tv.bilibili.lite.ui.page.ShellHost;
import tv.bilibili.lite.ui.page.ShellPage;
import tv.bilibili.lite.ui.widget.ShareDialog;
import tv.bilibili.lite.update.AppUpdater;
import tv.bilibili.lite.util.AccountVault;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.PlaybackMemory;
import tv.bilibili.lite.util.ShareHub;
import tv.bilibili.lite.util.Store;
import tv.bilibili.lite.util.Theme;

/**
 * 哔哩哔哩 TV 主舞台：
 * - 极简固定顶栏（左品牌标 · 中七大频道无抖动防抖切换 · 右本次会话「继续播放」胶囊 + 账号胶囊）；
 * - 频道焦点横扫 0ms 高亮响应 + 100ms 页面延迟挂载，彻底消除顶栏连续按左右键卡顿。
 */
public final class MainActivity extends Activity implements ShellHost, ShareHub.Listener {
    private static final int TOP_BAR_H_DP = 54;
    private static final String[] TAB_NAMES = {"推荐", "热门", "番剧", "直播", "动态", "搜索", "我的"};
    private static final int TAB_HOME = 0, TAB_HOT = 1, TAB_PGC = 2,
            TAB_LIVE = 3, TAB_DYNAMIC = 4, TAB_SEARCH = 5, TAB_ME = 6;

    private FrameLayout root;
    private FrameLayout topBar;
    private LinearLayout tabGroup;
    private FrameLayout pageHost;
    private TextView resumePill;
    private LinearLayout userPill;
    private ImageView userAvatar;
    private TextView userLabel;

    private final FrameLayout[] tabViews = new FrameLayout[TAB_NAMES.length];
    private final TextView[] tabLabels = new TextView[TAB_NAMES.length];
    private final View[] tabLines = new View[TAB_NAMES.length];
    private final ShellPage[] pages = new ShellPage[TAB_NAMES.length];
    private final View[] lastContentFocus = new View[TAB_NAMES.length];

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int selected = TAB_HOME;
    private int tabGeneration;
    private boolean resumed;
    private Dialog phoneHelper;
    private AppUpdater updater;
    private long lastInput;
    private int pendingHoverTab = -1;
    private final Runnable commitHoverTabTask = () -> {
        if (pendingHoverTab >= 0 && pendingHoverTab != selected && !isFinishing()
                && tabViews[pendingHoverTab].hasFocus()) {
            selectTab(pendingHoverTab, false);
        }
        pendingHoverTab = -1;
    };

    private boolean backDown;
    private boolean backLong;
    private int backTabGeneration;
    private long lastBackPressMs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        App.get().accounts().syncCurrentSessionToVault();
        if (savedInstanceState == null && !App.isColdStartPicked() && App.get().accounts().count() >= 2) {
            startActivity(new Intent(this, AccountPickerActivity.class)
                    .putExtra(AccountPickerActivity.EXTRA_COLD_START, true));
            overridePendingTransition(0, 0);
            finish();
            return;
        }
        App.markColdStartPicked();

        Theme.applyWindow(this);
        buildShell();
        updater = new AppUpdater(this,
                () -> selected == TAB_HOME && pendingHoverTab < 0 && hasWindowFocus()
                        && !isFinishing() && SystemClock.uptimeMillis() - lastInput >= 3000, savedInstanceState);
        int initialTab = savedInstanceState != null ? savedInstanceState.getInt("tab", TAB_HOME) : TAB_HOME;
        selectTab(initialTab, false);
        Ui.forceFocus(tabViews[initialTab]);
        root.post(() -> {
            if (getCurrentFocus() == null && tabViews[selected] != null) {
                Ui.forceFocus(tabViews[selected]);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUserPill();
        refreshResumePill();
        if (pages[selected] != null) {
            pages[selected].onShow();
        }
        if (getCurrentFocus() == null && tabViews[selected] != null) {
            Ui.forceFocus(tabViews[selected]);
        }
        resumed = true;
        if (updater != null) updater.resume();
        ShareHub hub = ShareHub.get();
        if (hub != null) hub.setListener(this);
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (updater != null) updater.pause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (updater != null) updater.destroy();
        ShareHub hub = ShareHub.get();
        if (hub != null) hub.clearListener(this);
        dismissPhoneHelper();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && getCurrentFocus() == null && tabViews[selected] != null) {
            Ui.forceFocus(tabViews[selected]);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putInt("tab", selected);
        if (updater != null) updater.save(outState);
        super.onSaveInstanceState(outState);
    }

    @Override
    public void checkForUpdates() {
        if (updater != null) updater.manual();
    }

    @Override
    public void openPhoneHelper(boolean search) {
        ShareHub hub = ShareHub.get();
        if (hub == null || !hub.isReady()) {
            notice("手机助手尚未连接，请稍后再试");
            return;
        }
        if ("127.0.0.1".equals(ShareHub.lanIp())) {
            notice("请先将电视和手机连接到同一 Wi-Fi");
            return;
        }
        dismissPhoneHelper();
        String url = search ? hub.searchUrl() : hub.homeUrl();
        phoneHelper = ShareDialog.show(this, search
                ? "手机连接同一 Wi-Fi，扫码搜索。发送后可继续在手机上换词。"
                : "手机连接同一 Wi-Fi，扫码粘贴 B 站分享链接即可投送。", url, url);
        if (phoneHelper != null) {
            phoneHelper.setOnDismissListener(d -> { if (phoneHelper == d) phoneHelper = null; });
        }
    }

    private void dismissPhoneHelper() {
        if (phoneHelper != null) phoneHelper.dismiss();
        phoneHelper = null;
    }

    @Override
    public boolean canSearch() {
        return resumed && !isFinishing() && !isDestroyed()
                && (hasWindowFocus() || (phoneHelper != null && phoneHelper.isShowing()));
    }

    @Override
    public void onSearchKeyword(String keyword) {
        if (!canSearch()) return;
        dismissPhoneHelper();
        // 搜索页自己决定新结果的焦点，不能再异步恢复上一次选中的卡片。
        selectTab(TAB_SEARCH, false);
        ((SearchPage) pages[TAB_SEARCH]).triggerExternalSearch(keyword);
    }

    @Override
    public void onPlayTarget(Store.ShareEntry entry) {
        if (isFinishing() || isDestroyed() || entry == null) return;
        dismissPhoneHelper();
        notice("已收到手机投送：" + entry.id);
        try {
            if ("live".equals(entry.targetType)) {
                LiveRoom r = new LiveRoom();
                r.roomId = Long.parseLong(entry.id);
                r.title = entry.title;
                LivePlayerActivity.openSingle(this, r);
            } else if ("pgc_ss".equals(entry.targetType)) {
                PgcDetailActivity.open(this, Long.parseLong(entry.id), 0L, entry.title);
            } else if ("pgc_ep".equals(entry.targetType)) {
                PgcDetailActivity.open(this, 0L, Long.parseLong(entry.id), entry.title);
            } else {
                VideoItem v = new VideoItem();
                if ("av".equals(entry.targetType)) v.aid = Long.parseLong(entry.id);
                else v.bvid = entry.id;
                v.title = entry.title;
                VideoPlayerActivity.openSingle(this, v);
            }
        } catch (NumberFormatException e) {
            notice("投送的编号无效，请检查链接");
        }
    }

    private void buildShell() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        topBar = new FrameLayout(this);
        topBar.setBackgroundColor(Ui.BG);
        Ui.padding(topBar, 38, 0, 38, 0);

        // 左上角品牌标识
        LinearLayout brand = Ui.row(this);
        brand.addView(Ui.brandIcon(this, 30), Ui.lp(Ui.dp(this, 30), Ui.dp(this, 30)));
        brand.addView(Ui.wordmark(this, 16f), Ui.margin(-2, -2, Ui.dp(this, 9), 0, 0, 0));
        topBar.addView(brand, new FrameLayout.LayoutParams(-2, -2, Gravity.LEFT | Gravity.CENTER_VERTICAL));

        // 居中七大频道导航
        tabGroup = Ui.row(this);
        tabGroup.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int idx = i;
            FrameLayout tab = new FrameLayout(this);
            tab.setId(View.generateViewId());
            tab.setFocusable(true);
            tab.setClickable(true);
            tab.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            Ui.disableDefaultHighlight(tab);
            Ui.padding(tab, 15, 0, 15, 0);

            TextView label = Ui.text(this, TAB_NAMES[i], 14.5f, Ui.TEXT_2, false);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            tab.addView(label, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

            View line = new View(this);
            FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                    Ui.dp(this, 18), Ui.dp(this, 2.5f), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            llp.bottomMargin = Ui.dp(this, 2);
            tab.addView(line, llp);

            tabViews[i] = tab;
            tabLabels[i] = label;
            tabLines[i] = line;

            tab.setOnFocusChangeListener((v, has) -> {
                paintTabs();
                if (has && selected != idx) {
                    pendingHoverTab = idx;
                    handler.removeCallbacks(commitHoverTabTask);
                    handler.postDelayed(commitHoverTabTask, 105L);
                }
            });
            tab.setOnClickListener(v -> {
                handler.removeCallbacks(commitHoverTabTask);
                pendingHoverTab = -1;
                if (idx == TAB_SEARCH && selected == idx) {
                    enterCurrentPage();
                } else if (selected == idx && pages[idx] != null) {
                    pages[idx].refresh();
                    notice("已刷新「" + TAB_NAMES[idx] + "」");
                } else {
                    selectTab(idx, true);
                }
            });
            tab.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    handler.removeCallbacks(commitHoverTabTask);
                    pendingHoverTab = -1;
                    if (selected != idx) selectTab(idx, true);
                    else enterCurrentPage();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && idx > 0) {
                    Ui.forceFocus(tabViews[idx - 1]);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx < tabViews.length - 1) {
                        Ui.forceFocus(tabViews[idx + 1]);
                    } else if (resumePill != null && resumePill.getVisibility() == View.VISIBLE) {
                        Ui.forceFocus(resumePill);
                    } else {
                        Ui.forceFocus(userPill);
                    }
                    return true;
                }
                return false;
            });
            tabGroup.addView(tab, Ui.margin(-2, Ui.dp(this, 34), i == 0 ? 0 : Ui.dp(this, 4), 0, 0, 0));
        }
        topBar.addView(tabGroup, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // 右上角：本次冷启动会话「继续播放」胶囊 + 用户胶囊
        LinearLayout rightGroup = Ui.row(this);

        resumePill = Ui.action(this, "继续播放", IconView.PLAY, true);
        resumePill.setMinHeight(Ui.dp(this, 34));
        Ui.padding(resumePill, 13, 0, 14, 0);
        resumePill.setTextSize(12.5f);
        resumePill.setMaxWidth(Ui.dp(this, 168));
        resumePill.setVisibility(View.GONE);
        resumePill.setOnClickListener(v -> {
            PlaybackMemory.Record rec = PlaybackMemory.sessionLast();
            if (rec != null) {
                VideoPlayerActivity.openSingle(this, rec.toVideoItem());
            }
        });
        resumePill.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    Ui.forceFocus(tabViews[tabViews.length - 1]);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    Ui.forceFocus(userPill);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    enterCurrentPage();
                    return true;
                }
            }
            return false;
        });
        rightGroup.addView(resumePill, Ui.margin(-2, Ui.dp(this, 34), 0, 0, Ui.dp(this, 8), 0));

        userPill = Ui.row(this);
        userPill.setFocusable(true);
        userPill.setClickable(true);
        Ui.disableDefaultHighlight(userPill);
        Ui.padding(userPill, 12, 4, 14, 4);
        userAvatar = new ImageView(this);
        int avPx = Ui.dp(this, 22);
        userAvatar.setVisibility(View.GONE);
        userPill.addView(userAvatar, Ui.margin(avPx, avPx, 0, 0, Ui.dp(this, 6), 0));
        userLabel = Ui.text(this, "登录", 12.5f, Ui.TEXT, true);
        userLabel.setMaxWidth(Ui.dp(this, 96));
        userLabel.setSingleLine(true);
        userPill.addView(userLabel);
        userPill.setOnFocusChangeListener((v, has) -> styleUserPill(has));
        userPill.setOnClickListener(v -> {
            if (App.get().api().loggedIn()) {
                selectTab(TAB_ME, true);
            } else {
                openLogin(false);
            }
        });
        userPill.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (resumePill != null && resumePill.getVisibility() == View.VISIBLE) {
                        Ui.forceFocus(resumePill);
                    } else {
                        Ui.forceFocus(tabViews[tabViews.length - 1]);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    enterCurrentPage();
                    return true;
                }
            }
            return false;
        });
        styleUserPill(false);
        rightGroup.addView(userPill, Ui.lp(-2, Ui.dp(this, 34)));
        topBar.addView(rightGroup, new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT | Gravity.CENTER_VERTICAL));

        root.addView(topBar, new FrameLayout.LayoutParams(-1, Ui.dp(this, TOP_BAR_H_DP), Gravity.TOP));

        pageHost = new FrameLayout(this);
        pageHost.setBackgroundColor(Ui.BG);
        FrameLayout.LayoutParams phLp = new FrameLayout.LayoutParams(-1, -1);
        phLp.topMargin = Ui.dp(this, TOP_BAR_H_DP);
        root.addView(pageHost, phLp);

        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldF, newF) -> {
            if (isDescendantOf(pageHost, newF)) {
                lastContentFocus[selected] = newF;
            }
        });

        setContentView(root);
        refreshUserPill();
        refreshResumePill();
    }

    public void onPlaybackMemoryHydrated() {
        refreshResumePill();
        if (pages[selected] != null) {
            pages[selected].onShow();
        }
    }

    private void refreshResumePill() {
        if (resumePill == null) return;
        PlaybackMemory.Record rec = PlaybackMemory.sessionLast();
        if (rec == null || (rec.positionMs < 1000L && !rec.finished)) {
            resumePill.setVisibility(View.GONE);
            return;
        }
        String pos = rec.finished ? "重看" : VideoItem.formatSeconds(Math.max(1L, rec.positionMs / 1000L));
        resumePill.setText("续播 " + pos);
        resumePill.setVisibility(View.VISIBLE);
    }

    private void styleUserPill(boolean focused) {
        if (focused) {
            userPill.setBackground(Ui.pill(this, Ui.FOCUS_FILL));
            userLabel.setTextColor(Ui.ON_FOCUS);
        } else {
            boolean logged = App.get().api().loggedIn();
            userPill.setBackground(Ui.roundStroke(this, logged ? Ui.SURFACE_2 : Ui.TINT_PRIMARY, 100,
                    logged ? Ui.SEPARATOR : 0x55FF6699, 1f));
            userLabel.setTextColor(logged ? Ui.TEXT : Ui.ACCENT_TEXT);
        }
    }

    private void refreshUserPill() {
        if (userPill == null) return;
        boolean logged = App.get().api().loggedIn();
        if (!logged) {
            userAvatar.setVisibility(View.GONE);
            userLabel.setText("扫码登录");
            styleUserPill(userPill.hasFocus());
            return;
        }
        AccountVault.AccountRecord rec = App.get().accounts().activeRecord();
        if (rec != null) {
            userLabel.setText(rec.displayName());
            if (!rec.avatar.isEmpty()) {
                userAvatar.setVisibility(View.VISIBLE);
                Images.load(rec.avatar, userAvatar, Ui.dp(this, 22), -1);
            }
        } else {
            userLabel.setText("已登录");
        }
        styleUserPill(userPill.hasFocus());
        if (App.get().api().cachedSelfProfile() == null) {
            Async.runBg(() -> App.get().api().fetchSelfProfile(), (u, err) -> {
                if (u != null && !isFinishing()) {
                    App.get().accounts().updateActiveProfile(u);
                    userLabel.setText(u.name);
                    userAvatar.setVisibility(View.VISIBLE);
                    Images.load(u.fixAvatar(), userAvatar, Ui.dp(this, 22), -1);
                }
            });
        }
    }

    private void selectTab(int index, boolean focusIntoContent) {
        if (index < 0 || index >= TAB_NAMES.length) return;
        handler.removeCallbacks(commitHoverTabTask);
        pendingHoverTab = -1;
        tabGeneration++;
        selected = index;
        ShellPage target = ensurePage(index);
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) {
                if (i != index && pages[i].getVisibility() == View.VISIBLE) {
                    pages[i].onHide();
                }
                pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
        }
        paintTabs();
        target.onShow();
        if (focusIntoContent) {
            enterCurrentPage();
        }
    }

    private void enterCurrentPage() {
        final int idx = selected;
        final int generation = tabGeneration;
        final ShellPage page = pages[idx];
        if (page == null) return;
        page.post(() -> {
            if (generation != tabGeneration || !page.isShown()) return;
            View prev = lastContentFocus[idx];
            if (prev != null && prev.isShown() && prev.isFocusable()
                    && isDescendantOf(page, prev) && Ui.forceFocus(prev)) {
                return;
            }
            page.focusFirst();
        });
    }

    private ShellPage ensurePage(int index) {
        if (pages[index] != null) return pages[index];
        ShellPage p;
        switch (index) {
            case TAB_HOT:     p = new HotPage(this, this); break;
            case TAB_PGC:     p = new PgcPage(this, this); break;
            case TAB_LIVE:    p = new LivePage(this, this); break;
            case TAB_DYNAMIC: p = new DynamicPage(this, this); break;
            case TAB_SEARCH:  p = new SearchPage(this, this); break;
            case TAB_ME:      p = new MePage(this, this); break;
            case TAB_HOME:
            default:          p = new HomePage(this, this); break;
        }
        p.setVisibility(View.GONE);
        pageHost.addView(p, new FrameLayout.LayoutParams(-1, -1));
        pages[index] = p;
        return p;
    }

    private void paintTabs() {
        for (int i = 0; i < tabViews.length; i++) {
            boolean focused = tabViews[i].hasFocus();
            boolean active = (i == selected);
            if (focused) {
                tabViews[i].setBackground(Ui.pill(this, Ui.FOCUS_FILL));
                tabLabels[i].setTextColor(Ui.ON_FOCUS);
                tabLabels[i].getPaint().setFakeBoldText(true);
                tabLabels[i].invalidate();
                tabLines[i].setVisibility(View.INVISIBLE);
            } else {
                tabViews[i].setBackground(null);
                tabLabels[i].setTextColor(active ? Ui.ACCENT_TEXT : Ui.TEXT_3);
                tabLabels[i].getPaint().setFakeBoldText(active);
                tabLabels[i].invalidate();
                tabLines[i].setBackground(Ui.round(this, Ui.ACCENT_TEXT, 2));
                tabLines[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            }
        }
    }

    @Override
    public void focusTopNav() {
        Ui.forceFocus(tabViews[selected]);
    }

    @Override
    public void openLogin(boolean addAccount) {
        startActivity(new Intent(this, LoginActivity.class)
                .putExtra(LoginActivity.EXTRA_ADD_ACCOUNT, addAccount));
    }

    @Override
    public void openAccountSwitcher() {
        startActivity(new Intent(this, AccountPickerActivity.class));
    }

    @Override
    public void applyThemeInPlace() {
        final int keepTab = selected;
        Theme.applyWindow(this);
        for (int i = 0; i < pages.length; i++) {
            pages[i] = null;
            lastContentFocus[i] = null;
        }
        buildShell();
        selectTab(keepTab, true);
        if (keepTab == TAB_ME && pages[TAB_ME] instanceof MePage) {
            ((MePage) pages[TAB_ME]).selectSection(4);
        }
    }

    @Override
    public void notice(String message) {
        Ui.notice(root, message);
    }

    private View activeFocus() {
        View cur = getCurrentFocus();
        return (cur != null || root == null) ? cur : root.findFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        lastInput = SystemClock.uptimeMillis();
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && key == KeyEvent.KEYCODE_DPAD_UP) {
            View cur = activeFocus();
            if (cur != null && isDescendantOf(pageHost, cur)) {
                View next = FocusFinder.getInstance().findNextFocus(pageHost, cur, View.FOCUS_UP);
                if (next == null) {
                    focusTopNav();
                    return true;
                }
            }
        }
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    backDown = true;
                    backLong = false;
                    backTabGeneration = tabGeneration;
                } else if (event.isLongPress()) {
                    backLong = true;
                }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean fire = backDown && !event.isCanceled() && backTabGeneration == tabGeneration;
                backDown = false;
                if (fire) handleBack(key == KeyEvent.KEYCODE_BACK && !backLong
                        && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout());
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void handleBack(boolean allowDelete) {
        if (selected == TAB_SEARCH && pages[TAB_SEARCH] instanceof SearchPage) {
            if (((SearchPage) pages[TAB_SEARCH]).handleBack(allowDelete)) return;
        }
        View cur = activeFocus();
        if (cur != null && isDescendantOf(pageHost, cur)) {
            focusTopNav();
            return;
        }
        if (selected != TAB_HOME) {
            selectTab(TAB_HOME, false);
            Ui.forceFocus(tabViews[TAB_HOME]);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastBackPressMs < 2000L) {
            finish();
        } else {
            lastBackPressMs = now;
            notice("再按一次返回键退出 哔哩哔哩 TV");
        }
    }

    private static boolean isDescendantOf(View parent, View child) {
        if (parent == null || child == null) return false;
        View cur = child;
        while (cur != null) {
            if (cur == parent) return true;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return false;
    }
}

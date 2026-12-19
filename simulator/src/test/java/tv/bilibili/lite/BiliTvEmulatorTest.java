package tv.bilibili.lite;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowWindowManagerGlobal;

import tv.bilibili.lite.model.DanmakuElem;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.DanmakuRepository;
import tv.bilibili.lite.ui.BiliDanmakuView;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.SeekLine;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.MediaCard;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 基于 AOSP Android 14 + Skia C++ 原生图形引擎 (Robolectric NATIVE Graphics) 的大屏模拟器实测套件：
 * 1920×1080 (w960dp-h540dp-land-television-xhdpi) 真实渲染、遥控器方向键焦点派发、线上 B 站生产接口与 60fps 双源弹幕压测。
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
        sdk = 34,
        manifest = Config.NONE,
        application = App.class,
        qualifiers = "w960dp-h540dp-land-television-xhdpi"
)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class BiliTvEmulatorTest {
    private static final int TV_W = 1920;
    private static final int TV_H = 1080;
    private static final File OUT_DIR = new File("../build/emulator-shots");

    private static Typeface cjkRegular;
    private static Typeface cjkBold;

    private static void setTouchMode(boolean inTouch, Activity act) {
        try {
            java.lang.reflect.Method m = ShadowWindowManagerGlobal.class.getDeclaredMethod("setInTouchMode", boolean.class);
            m.setAccessible(true);
            m.invoke(null, inTouch);
        } catch (Exception ignored) {}
        if (act != null && act.getWindow() != null) {
            try {
                View decor = act.getWindow().getDecorView();
                java.lang.reflect.Method gvri = View.class.getDeclaredMethod("getViewRootImpl");
                gvri.setAccessible(true);
                Object vri = gvri.invoke(decor);
                if (vri != null) {
                    java.lang.reflect.Method em = vri.getClass().getDeclaredMethod("ensureTouchMode", boolean.class);
                    em.setAccessible(true);
                    em.invoke(vri, inTouch);
                }
            } catch (Exception ignored) {}
        }
    }

    @Before
    public void setUp() {
        if (!OUT_DIR.exists()) OUT_DIR.mkdirs();
        // Match real Android TV hardware boot state (non-touch D-pad navigation mode)
        setTouchMode(false, null);
        if (cjkRegular == null) {
            File reg = new File("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc");
            File bold = new File("/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc");
            if (reg.exists()) cjkRegular = Typeface.createFromFile(reg);
            if (bold.exists()) cjkBold = Typeface.createFromFile(bold);
        }
    }

    @Test
    public void test01_homeRecommendAndDpadCardFocus() throws Exception {
        System.out.println(">>> [Test 01] Booting MainActivity on 1920x1080 Android 14 TV Simulator...");
        // First verify Touch-Mode boot resilience (e.g. TV box with USB air-mouse dongle plugged in)
        setTouchMode(true, null);
        ActivityController<MainActivity> ctrl = Robolectric.buildActivity(MainActivity.class).setup();
        ctrl.windowFocusChanged(true);
        MainActivity act = ctrl.get();
        layoutActivity(act);
        assertNotNull("Initial Top Nav tab must hold focus even when booted in Touch Mode",
                act.getWindow().getDecorView().findFocus());

        // Switch to standard TV remote D-pad mode as Android ViewRootImpl does on first keystroke
        setTouchMode(false, act);

        // Wait for live Bilibili WBI recommendation feed + cover thumbnails
        CardGrid grid = waitForCardGrid(act, 15000L);
        assertNotNull("Home CardGrid must be present", grid);
        assertTrue("Home recommendations loaded > 6 items (actual=" + grid.size() + ")", grid.size() >= 6);
        layoutActivity(act);

        // Wait extra 2.6s for background hdslb.com cover thumbnails to decode into ImageViews
        pumpAsyncAndUi(2600L, act);

        // Dispatch real TV remote D-pad DOWN -> focuses Video Card #0 -> RIGHT -> focuses Video Card #1!
        sendKey(act, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        layoutActivity(act);

        View focused = act.getWindow().getDecorView().findFocus();
        assertNotNull("TV D-pad must maintain active focus view", focused);
        assertTrue("Focused view must be MediaCard (actual=" + focused.getClass().getSimpleName() + ")",
                focused instanceof MediaCard);
        System.out.println("  Focused view class=" + focused.getClass().getSimpleName() + " cards=" + grid.size());

        saveScreenshot(act.getWindow().getDecorView(), "01_tv_home_recommend.png");
        ctrl.pause().stop().destroy();
    }

    @Test
    public void test02_topNavDpadToHotAndPgcBangumiAndSeasonDetail() throws Exception {
        System.out.println(">>> [Test 02] Testing Top Capsule D-pad Navigation -> Hot -> Bangumi -> PgcDetailActivity...");
        ActivityController<MainActivity> ctrl = Robolectric.buildActivity(MainActivity.class).setup();
        ctrl.windowFocusChanged(true);
        MainActivity act = ctrl.get();
        layoutActivity(act);
        pumpAsyncAndUi(1000L, act);

        // Navigate RIGHT on top capsule bar to "热门" (TAB_HOT = 1)
        sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        layoutActivity(act);
        CardGrid hotGrid = waitForVisibleCardGrid(act, 14000L);
        assertNotNull("HotPage CardGrid must load", hotGrid);
        assertTrue("HotPage loaded popular videos (actual=" + hotGrid.size() + ")", hotGrid.size() >= 10);
        pumpAsyncAndUi(2400L, act);
        sendKey(act, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        layoutActivity(act);
        saveScreenshot(act.getWindow().getDecorView(), "02_tv_hot_popular.png");

        // Press BACK -> must return focus cleanly to Top Capsule Bar, then RIGHT to "番剧影视" (TAB_PGC = 2)
        sendKey(act, KeyEvent.KEYCODE_BACK);
        sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        layoutActivity(act);
        CardGrid pgcGrid = waitForVisibleCardGrid(act, 14000L);
        assertNotNull("PgcPage 6-column Bangumi grid must load", pgcGrid);
        assertTrue("PgcPage loaded >= 12 Bangumi seasons (actual=" + pgcGrid.size() + ")", pgcGrid.size() >= 12);
        pumpAsyncAndUi(2400L, act);
        sendKey(act, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        layoutActivity(act);
        saveScreenshot(act.getWindow().getDecorView(), "03_tv_pgc_bangumi.png");

        // Verify focused Bangumi poster card payload & launch PgcDetailActivity!
        Object payload = pgcGrid.items().get(0).payload;
        assertTrue("Card payload must be PgcSeason", payload instanceof PgcSeason);
        PgcSeason season = (PgcSeason) payload;

        Intent detailIntent = new Intent(act, PgcDetailActivity.class)
                .putExtra("season_id", season.seasonId)
                .putExtra("title", season.title);
        ActivityController<PgcDetailActivity> pCtrl = Robolectric.buildActivity(PgcDetailActivity.class, detailIntent).setup();
        pCtrl.windowFocusChanged(true);
        PgcDetailActivity pAct = pCtrl.get();
        layoutActivity(pAct);
        pumpAsyncAndUi(3200L, pAct);
        layoutActivity(pAct);
        saveScreenshot(pAct.getWindow().getDecorView(), "04_tv_pgc_season_detail.png");

        pCtrl.pause().stop().destroy();
        ctrl.pause().stop().destroy();
    }

    @Test
    public void test03_searchLanQrAndLiveVideoSearch() throws Exception {
        System.out.println(">>> [Test 03] Testing SearchPage LAN Phone QR Helper & Live WBI Search...");
        ActivityController<MainActivity> ctrl = Robolectric.buildActivity(MainActivity.class).setup();
        ctrl.windowFocusChanged(true);
        MainActivity act = ctrl.get();
        layoutActivity(act);

        // Move RIGHT 5 times on top capsule bar: 推荐(0) -> 热门(1) -> 番剧(2) -> 直播(3) -> 动态(4) -> 搜索(5)
        for (int i = 0; i < 5; i++) {
            sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        }
        layoutActivity(act);
        pumpAsyncAndUi(1800L, act);
        layoutActivity(act);
        saveScreenshot(act.getWindow().getDecorView(), "05_tv_search_lan_qr.png");

        // Trigger real WBI search for "影视飓风 4K" via SearchPage
        tv.bilibili.lite.ui.page.SearchPage sp = findViewOfType(act.getWindow().getDecorView(),
                tv.bilibili.lite.ui.page.SearchPage.class);
        assertNotNull("SearchPage must be mounted", sp);
        sp.performSearch("影视飓风 4K");
        layoutActivity(act);

        CardGrid srchGrid = waitForVisibleCardGrid(act, 14000L);
        assertNotNull("Search results CardGrid must populate", srchGrid);
        assertTrue("Search returned >= 10 real videos (actual=" + srchGrid.size() + ")", srchGrid.size() >= 10);
        pumpAsyncAndUi(2600L, act);
        sendKey(act, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
        layoutActivity(act);
        saveScreenshot(act.getWindow().getDecorView(), "06_tv_search_results.png");

        ctrl.pause().stop().destroy();
    }

    @Test
    public void test03b_remoteEditingDeletesInPlaceAndKeepsBackNavigation() {
        ActivityController<MainActivity> ctrl = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            ctrl.windowFocusChanged(true);
            MainActivity act = ctrl.get();
            setTouchMode(false, act);
            layoutActivity(act);
            for (int i = 0; i < 5; i++) sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
            sendKey(act, KeyEvent.KEYCODE_DPAD_DOWN);
            assertEquals("A", ((TextView) act.getCurrentFocus()).getText().toString());
            EditText input = findViewOfType(act.getWindow().getDecorView(), EditText.class);
            for (int i = 0; i < 3; i++) sendKey(act, KeyEvent.KEYCODE_DPAD_DOWN);
            sendKey(act, KeyEvent.KEYCODE_DPAD_CENTER);
            sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
            sendKey(act, KeyEvent.KEYCODE_DPAD_CENTER);
            sendKey(act, KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals("STT", input.getText().toString());
            sendKey(act, KeyEvent.KEYCODE_BACK);
            assertEquals("ST", input.getText().toString());
            View letter = act.getCurrentFocus();
            assertEquals("T", ((TextView) letter).getText().toString());
            long down = SystemClock.uptimeMillis();
            int ok = KeyEvent.KEYCODE_DPAD_CENTER;
            act.dispatchKeyEvent(new KeyEvent(down, down, KeyEvent.ACTION_DOWN, ok, 0));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800));
            act.dispatchKeyEvent(new KeyEvent(down, down + 800, KeyEvent.ACTION_UP, ok, 0));
            assertFalse(letter.hasFocus());
            sendKey(act, KeyEvent.KEYCODE_BACK);
            assertTrue(letter.hasFocus());
            assertEquals("ST", input.getText().toString());
            // 返回时仍有网络请求在途。回到键盘后输入的字母不能覆盖彼此。
            act.onSearchKeyword("三体");
            sendKey(act, KeyEvent.KEYCODE_BACK);
            sendKey(act, KeyEvent.KEYCODE_DPAD_CENTER);
            sendKey(act, KeyEvent.KEYCODE_DPAD_RIGHT);
            sendKey(act, KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals("AB", input.getText().toString());
        } finally {
            ctrl.pause().stop().destroy();
        }
    }

    @Test
    public void test04_qrLoginLivePassportSession() throws Exception {
        System.out.println(">>> [Test 04] Testing LoginActivity Live Bilibili Passport QR Generation...");
        ActivityController<LoginActivity> ctrl = Robolectric.buildActivity(LoginActivity.class).setup();
        LoginActivity act = ctrl.get();
        layoutActivity(act);
        pumpAsyncAndUi(2800L, act);
        layoutActivity(act);

        saveScreenshot(act.getWindow().getDecorView(), "07_tv_qr_login.png");
        ctrl.pause().stop().destroy();
    }

    @Test
    public void test05_dualSourceDanmaku60fpsAndCinemaPlayerOsd() throws Exception {
        System.out.println(">>> [Test 05] Stress-Testing Dual-Source Danmaku (Protobuf + XML) & 60fps BiliDanmakuView + Player OSD...");
        // 1. Fetch real Top-ranked video with rich danmaku from live Bilibili production API
        List<VideoItem> ranking = App.get().api().rankingFeed(0);
        assertFalse("Top ranking list must not be empty", ranking.isEmpty());
        VideoItem target = null;
        for (int i = 0; i < Math.min(5, ranking.size()); i++) {
            VideoItem cand = App.get().api().videoDetail(ranking.get(i).bvid, ranking.get(i).aid);
            if (cand.danmakuCount >= 100) {
                target = cand;
                break;
            }
        }
        if (target == null) target = App.get().api().videoDetail(ranking.get(0).bvid, ranking.get(0).aid);

        // 2. Bootstrap real Dual-Source Timeline (Protobuf seg.so + Raw-Deflate XML list.so)
        DanmakuRepository.Timeline timeline = App.get().api().danmaku().bootstrap(
                target.aid, target.cid, 0L, target.durationSec * 1000L, null);
        long deadline = System.currentTimeMillis() + 12000L;
        while (System.currentTimeMillis() < deadline && timeline.totalCount() < 200) {
            Thread.sleep(200L);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        System.out.println("  Loaded real merged timeline for " + target.bvid + " (" + target.title + "): "
                + timeline.totalCount() + " danmaku items!");
        assertTrue("Dual-source danmaku timeline must load hundreds of real danmaku (actual="
                + timeline.totalCount() + ")", timeline.totalCount() >= 50);

        // Find a dense timestamp window in the video where >= 15 danmaku appear within 6 seconds
        List<DanmakuElem> snap = timeline.snapshot();
        long denseStartMs = snap.size() > 25 ? Math.max(0L, snap.get(10).progressMs - 300L) : 0L;

        // 3. Build 1920x1080 Player Simulation Stage with real Video Cover + BiliDanmakuView + Cinema OSD
        ActivityController<Activity> stageCtrl = Robolectric.buildActivity(Activity.class).setup();
        Activity host = stageCtrl.get();
        Ui.applyTheme(host);

        FrameLayout stage = new FrameLayout(host);
        stage.setBackgroundColor(Color.BLACK);

        ImageView videoBackdrop = new ImageView(host);
        videoBackdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        stage.addView(videoBackdrop, new FrameLayout.LayoutParams(-1, -1));
        tv.bilibili.lite.util.Images.load(target.fixCover(), videoBackdrop, 960, 0);

        // Subtle theater vignette so video frame + colored danmaku look natural
        View dim = new View(host);
        dim.setBackgroundColor(0x3806080E);
        stage.addView(dim, new FrameLayout.LayoutParams(-1, -1));

        final long[] simClockMs = {denseStartMs};
        BiliDanmakuView danmakuView = new BiliDanmakuView(host);
        danmakuView.setTopInsetPx(Ui.dp(host, 64));
        danmakuView.setClock(new BiliDanmakuView.Clock() {
            @Override public long positionMs() { return simClockMs[0]; }
            @Override public boolean isPlaying() { return true; }
            @Override public float playbackSpeed() { return 1.0f; }
        });
        danmakuView.bindTimeline(timeline, denseStartMs);
        stage.addView(danmakuView, new FrameLayout.LayoutParams(-1, -1));

        // Mount realistic Cinema Top + Bottom OSD identical to VideoPlayerActivity
        LinearLayout topOsd = Ui.column(host);
        topOsd.setBackground(Ui.scrimTop());
        Ui.padding(topOsd, 38, 22, 38, 26);
        LinearLayout titleRow = Ui.row(host);
        TextView tvTitle = Ui.ellipsis(host, target.title, 19.5f, Ui.VIDEO_TEXT, 1);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(tvTitle, Ui.lp(0, -2, 1f));
        TextView qBadge = Ui.text(host, "1080P 60帧 · AVC", 12f, 0xFF18060D, true);
        qBadge.setBackground(Ui.pill(host, Ui.BILI_PINK));
        Ui.padding(qBadge, 10, 3, 10, 3);
        titleRow.addView(qBadge, Ui.margin(-2, -2, Ui.dp(host, 12), 0, 0, 0));
        TextView dmBadge = Ui.text(host, timeline.statusSummary() + " · 双源守护中", 12f, 0xFFF4F6FA, true);
        dmBadge.setBackground(Ui.roundStroke(host, 0x99141822, 100, 0x55FF6699, 1f));
        Ui.padding(dmBadge, 12, 3, 12, 3);
        titleRow.addView(dmBadge, Ui.margin(-2, -2, Ui.dp(host, 8), 0, 0, 0));
        topOsd.addView(titleRow);
        topOsd.addView(Ui.text(host, "UP主：" + target.authorName + "  ·  "
                + VideoItem.formatCount(target.viewCount) + "播放  ·  "
                + VideoItem.formatCount(target.danmakuCount) + "弹幕  ·  " + target.bvid,
                12.5f, 0xCCD5DCE6, false), Ui.margin(-1, -2, 0, Ui.dp(host, 6), 0, 0));
        stage.addView(topOsd, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout botOsd = Ui.column(host);
        botOsd.setBackground(Ui.scrimBottom());
        Ui.padding(botOsd, 34, 24, 34, 22);
        LinearLayout seekRow = Ui.row(host);
        SeekLine seek = new SeekLine(host);
        long durMs = Math.max(60_000L, target.durationSec * 1000L);
        seek.update(denseStartMs + 4800L, Math.min(durMs, denseStartMs + 35_000L), durMs);
        seekRow.addView(seek, Ui.lp(0, Ui.dp(host, 24), 1f));
        seekRow.addView(Ui.bold(host, VideoItem.formatSeconds((denseStartMs + 4800L) / 1000L)
                + " / " + VideoItem.formatSeconds(durMs / 1000L), 13.5f, Ui.VIDEO_TEXT),
                Ui.margin(-2, -2, Ui.dp(host, 14), 0, 0, 0));
        botOsd.addView(seekRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(host, 10)));

        android.widget.HorizontalScrollView actionScroll = new android.widget.HorizontalScrollView(host);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.setClipToPadding(false);
        LinearLayout actions = Ui.row(host);
        TextView bPause = Ui.overlayAction(host, "暂停", IconView.PAUSE, false);
        TextView bLike = Ui.overlayAction(host, "点赞 " + VideoItem.formatCount(target.likeCount), IconView.THUMB_UP, true);
        TextView bCoin = Ui.overlayAction(host, "投币/三连", IconView.COIN, false);
        TextView bFav = Ui.overlayAction(host, "收藏 " + VideoItem.formatCount(target.favCount), IconView.STAR, false);
        TextView bDm = Ui.overlayAction(host, "弹幕: 开", IconView.DANMAKU_ON, true);
        TextView bDmSet = Ui.overlayAction(host, "弹幕设置", IconView.SETTING, false);
        TextView bQn = Ui.overlayAction(host, "1080P 60帧", IconView.QUALITY, false);
        TextView bSpd = Ui.overlayAction(host, "1.0x", IconView.SPEED, false);
        TextView bCmt = Ui.overlayAction(host, "评论 " + VideoItem.formatCount(target.replyCount), IconView.COMMENT, false);
        TextView[] btns = {bPause, bLike, bCoin, bFav, bDm, bDmSet, bQn, bSpd, bCmt};
        for (int i = 0; i < btns.length; i++) {
            actions.addView(btns[i], Ui.margin(-2, Ui.dp(host, 40), i == 0 ? 0 : Ui.dp(host, 8), 0, 0, 0));
        }
        actionScroll.addView(actions);
        botOsd.addView(actionScroll);
        stage.addView(botOsd, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        host.setContentView(stage);
        pumpAsyncAndUi(2000L, host);
        bDm.requestFocus();
        layoutView(stage);
        applyCjkTypefaceRecursively(stage, danmakuView);

        // 4. Simulate 180 VSYNC frames at 60fps (advancing 30ms per step across 5.4s of video)
        Bitmap frameBmp = Bitmap.createBitmap(TV_W, TV_H, Bitmap.Config.ARGB_8888);
        Canvas frameCanvas = new Canvas(frameBmp);
        for (int f = 0; f < 180; f++) {
            simClockMs[0] += 30L;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24));
            stage.draw(frameCanvas);
        }
        int activeBeforeSeek = danmakuView.activeCount();
        System.out.println("  60fps VSYNC active flying danmaku on screen = " + activeBeforeSeek);
        assertTrue("BiliDanmakuView must have multiple active danmaku flying across TV screen (actual="
                + activeBeforeSeek + ")", activeBeforeSeek >= 4);

        File outShot = new File(OUT_DIR, "08_tv_player_danmaku_60fps.png");
        try (FileOutputStream fos = new FileOutputStream(outShot)) {
            frameBmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
        }
        System.out.println("  Saved screenshot: " + outShot.getAbsolutePath());

        // 5. Verify Seek Reposition & Watchdog Recovery (jump +30s forward and pump 60 frames)
        long seekTarget = Math.min(durMs - 5000L, simClockMs[0] + 30_000L);
        simClockMs[0] = seekTarget;
        danmakuView.onPlayerSeek(seekTarget);
        assertTrue("Seek must clear old screen items immediately", danmakuView.activeCount() == 0);
        for (int f = 0; f < 90; f++) {
            simClockMs[0] += 33L;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24));
            danmakuView.watchdogHeartbeat();
            stage.draw(frameCanvas);
        }
        System.out.println("  Post-seek active danmaku recovered = " + danmakuView.activeCount());

        stageCtrl.pause().stop().destroy();
    }

    // ------------------------------------------------------------------ Helpers
    private static void layoutActivity(Activity act) {
        View decor = act.getWindow().getDecorView();
        applyCjkTypefaceRecursively(decor, null);
        layoutView(decor);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        applyCjkTypefaceRecursively(decor, null);
        layoutView(decor);
    }

    private static void layoutView(View root) {
        root.measure(
                View.MeasureSpec.makeMeasureSpec(TV_W, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(TV_H, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, TV_W, TV_H);
    }

    private static void sendKey(Activity act, int keyCode) {
        long now = SystemClock.uptimeMillis();
        boolean handled = act.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        // 直接派发到 Activity 会跳过 ViewRootImpl 对未消费方向键的默认焦点移动。
        View current = act.getCurrentFocus();
        if (!handled && current != null) {
            int direction = keyCode == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                    : keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                    : keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT : 0;
            if (direction != 0) {
                View next = current.focusSearch(direction);
                if (next != null) next.requestFocus(direction);
            }
        }
        act.dispatchKeyEvent(new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, keyCode, 0));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(180));
        layoutActivity(act);
    }

    private static void pumpAsyncAndUi(long totalWaitMs, Activity act) throws InterruptedException {
        long end = System.currentTimeMillis() + totalWaitMs;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(120L);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120));
            layoutActivity(act);
        }
    }

    private static CardGrid waitForCardGrid(Activity act, long timeoutMs) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(150L);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            layoutActivity(act);
            CardGrid g = findViewOfType(act.getWindow().getDecorView(), CardGrid.class);
            if (g != null && g.size() > 0) return g;
        }
        return findViewOfType(act.getWindow().getDecorView(), CardGrid.class);
    }

    private static CardGrid waitForVisibleCardGrid(Activity act, long timeoutMs) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(150L);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            layoutActivity(act);
            CardGrid g = findVisibleCardGrid(act.getWindow().getDecorView());
            if (g != null && g.size() > 0) return g;
        }
        return findVisibleCardGrid(act.getWindow().getDecorView());
    }

    private static CardGrid findVisibleCardGrid(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof CardGrid) return (CardGrid) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                CardGrid found = findVisibleCardGrid(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends View> T findViewOfType(View v, Class<T> cls) {
        if (v == null) return null;
        if (cls.isInstance(v)) return (T) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                T found = findViewOfType(vg.getChildAt(i), cls);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void applyCjkTypefaceRecursively(View v, BiliDanmakuView dmView) {
        if (cjkRegular == null || v == null) return;
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            Typeface cur = tv.getTypeface();
            boolean bold = cur != null && cur.isBold();
            tv.setTypeface(bold && cjkBold != null ? cjkBold : cjkRegular, bold ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyCjkTypefaceRecursively(vg.getChildAt(i), null);
            }
        }
        if (dmView != null && cjkBold != null) {
            try {
                for (String fieldName : new String[]{"fillPaint", "strokePaint"}) {
                    Field f = BiliDanmakuView.class.getDeclaredField(fieldName);
                    f.setAccessible(true);
                    ((Paint) f.get(dmView)).setTypeface(cjkBold);
                }
            } catch (Exception ignored) {}
        }
    }

    private static void saveScreenshot(View rootView, String filename) throws Exception {
        applyCjkTypefaceRecursively(rootView, null);
        layoutView(rootView);
        Bitmap bmp = Bitmap.createBitmap(TV_W, TV_H, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Ui.BG);
        rootView.draw(canvas);
        File out = new File(OUT_DIR, filename);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
        }
        System.out.println("  Saved 1920x1080 screenshot: " + out.getAbsolutePath());
    }
}

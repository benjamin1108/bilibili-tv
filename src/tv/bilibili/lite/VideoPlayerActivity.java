package tv.bilibili.lite;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;

import tv.bilibili.lite.model.PlayStream;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.BiliApi;
import tv.bilibili.lite.net.DanmakuRepository;
import tv.bilibili.lite.ui.BiliDanmakuView;
import tv.bilibili.lite.ui.CommentDrawerView;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.SeekLine;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.ui.widget.ShareDialog;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Diag;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.PlayRoute;
import tv.bilibili.lite.util.PlaybackMemory;
import tv.bilibili.lite.util.RecommendMixer;
import tv.bilibili.lite.util.Store;
import tv.bilibili.lite.util.Theme;
import tv.bilibili.lite.util.VideoCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 极简分层影院级 DASH 播放器 + 60fps 双源弹幕引擎：
 * - 沉浸全屏手势：上下键 ↑/↓ 秒切上一条/下一条视频（无限续接分P/合集/相关推荐/推荐流，并后台预热下一条 CID）；
 *   左右键 ←/→ 累加防抖快进退（仅浮现轻量进度胶囊，不遮挡画面）；长按右键 → 2.0x 临时倍速；
 *   短按 OK 暂停并唤起 7 键一屏主控舱（再按 OK 立即续播并收起），长按 OK / 菜单键不暂停唤起主控舱；
 * - 零横向滚动主控舱：7 个高优控制胶囊一屏完整排布，选集/播放队列独立为右侧抽屉，低频项归纳进「更多」面板；
 * - 全链路毫秒级播放记忆：内存 2 秒高频快照 + STATE_READY 二次精准 Seek 校验，彻底解决 DASH 分离流续播归零。
 */
public final class VideoPlayerActivity extends Activity {
    private static final float[] SPEED_VALUES = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1.0x 正常", "1.25x", "1.5x", "2.0x"};
    private static final long OSD_TIMEOUT_MS = 5500L;

    public static final class FeedContext {
        public static final int MODE_SINGLE_OR_LIST = 0;
        public static final int MODE_RECOMMEND = 1;
        public static final int MODE_REGION = 2;
        public static final int MODE_POPULAR = 3;
        public static final int MODE_WEEKLY = 4;
        public static final int MODE_DYNAMIC = 5;
        public static final int MODE_SEARCH = 6;

        public final int mode;
        public final int rid;
        public int nextPage;
        public String nextOffset;
        public final String keyword;

        public FeedContext(int mode, int rid, int nextPage, String nextOffset, String keyword) {
            this.mode = mode;
            this.rid = rid;
            this.nextPage = Math.max(1, nextPage);
            this.nextOffset = nextOffset == null ? "" : nextOffset;
            this.keyword = keyword == null ? "" : keyword;
        }

        public boolean isContinuousFeed() {
            return mode != MODE_SINGLE_OR_LIST;
        }

        public static FeedContext singleOrList() { return new FeedContext(MODE_SINGLE_OR_LIST, 0, 1, "", ""); }
        public static FeedContext recommend() { return new FeedContext(MODE_RECOMMEND, 0, 1, "", ""); }
        public static FeedContext region(int rid, int nextPage) { return new FeedContext(MODE_REGION, rid, nextPage, "", ""); }
        public static FeedContext popular(int nextPage) { return new FeedContext(MODE_POPULAR, 0, nextPage, "", ""); }
        public static FeedContext weekly(int nextPage) { return new FeedContext(MODE_WEEKLY, 0, nextPage, "", ""); }
        public static FeedContext dynamic(String nextOffset) { return new FeedContext(MODE_DYNAMIC, 0, 1, nextOffset, ""); }
        public static FeedContext search(String keyword, int nextPage) { return new FeedContext(MODE_SEARCH, 0, nextPage, "", keyword); }
    }

    private static List<VideoItem> handoffPlaylist;
    private static int handoffIndex;
    private static FeedContext handoffFeedContext;

    private FrameLayout root;
    private FrameLayout surfaceContainer;
    private SurfaceView surfaceView;
    private ImageView coverMask;
    private BiliDanmakuView danmakuView;
    private ProgressBar bufferingSpinner;
    private TextView speedBoostBadge;

    // 轻量起播/切台顶部信息横幅（不抢焦点、不弹底栏）
    private LinearLayout briefTopBanner;
    private TextView briefTitleText;
    private TextView briefSubText;
    private TextView briefBadgeText;

    // 轻量左右快进退迷你进度浮层（不抢焦点）
    private LinearLayout miniScrubBox;
    private SeekLine miniSeekLine;
    private TextView miniScrubLabel;

    // 一屏 7 键影院主控舱（零横向滚动）
    private FrameLayout osdLayer;
    private TextView topTitleText;
    private TextView topMetaText;
    private TextView topStreamBadge;
    private TextView topDanmakuBadge;

    private SeekLine seekLine;
    private TextView timeLabel;

    private TextView playPauseBtn;
    private TextView dmToggleBtn;
    private TextView queueBtn;
    private TextView qualityBtn;
    private TextView engageBtn;
    private TextView commentBtn;
    private TextView moreBtn;

    // 右侧选集 / 播放队列抽屉 & 评论抽屉
    private FrameLayout queueDrawer;
    private TextView queueDrawerTitle;
    private LinearLayout queueDrawerTabs;
    private LinearLayout queueDrawerList;
    private int queueDrawerMode = 0; // 0=当前播放队列/合集, 1=分P, 2=相关推荐

    private CommentDrawerView commentDrawer;

    private ExoPlayer player;
    private final List<VideoItem> playlist = new ArrayList<>();
    private int playlistIndex = 0;
    private VideoItem currentVideo;
    private long activeCid;
    private int activePartIndex = 0;
    private PlayStream playStream;
    private List<PlayStream.ResolvedPair> candidates = new ArrayList<>();
    private int candidateIdx = 0;
    private DanmakuRepository.Timeline activeTimeline;
    private final List<VideoItem> relatedList = new ArrayList<>();
    private FeedContext feedContext = FeedContext.singleOrList();
    private boolean fetchingMoreFeed;
    private boolean interestRecordedForCurrent;
    private int singleModeRelatedAppended;

    private final AtomicLong transferredBytes = new AtomicLong();
    private long lastWatchdogBytes;
    private int stallTicks;
    private int watchdogTicks;
    private int targetQn;
    private float normalSpeed = 1.0f;

    private boolean holdingFastForward;
    private boolean okKeyDown;
    private boolean okLongHandled;
    private boolean rightKeyDown;
    private boolean backDown;
    private boolean osdVisible;
    private boolean pausedByUser;
    private VideoItem mediaBoundVideo;
    private int mediaBoundGeneration = -1;
    private boolean mediaReadyForSave;
    private int playGeneration;
    private long lastDiskSaveSec = -1L;
    private long lastSwitchVideoMs;

    // DASH 起播二次精准续播校验
    private long pendingResumeSeekMs = 0L;
    private int pendingResumeAttempts = 0;
    private boolean resumeToastShown = false;

    // 累加防抖快进退状态
    private long pendingScrubTargetMs = -1L;
    private long pendingScrubOriginMs = -1L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideOsdTask = this::hideOsd;
    private final Runnable hideBriefBannerTask = () -> Ui.fadeOut(briefTopBanner, 180);
    private final Runnable hideMiniScrubTask = () -> Ui.fadeOut(miniScrubBox, 160);
    private final Runnable holdRightBoostTask = this::activateTempSpeedBoost;
    private final Runnable holdOkMenuTask = () -> {
        if (okKeyDown && !okLongHandled && !osdVisible) {
            okLongHandled = true;
            showOsd(true);
        }
    };
    private final Runnable commitScrubTask = this::commitAccumulatedScrub;

    private final Runnable playerAndDanmakuWatchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            try {
                tickWatchdog();
            } catch (Throwable ignored) {}
            handler.postDelayed(this, 500L);
        }
    };

    public static void openSingle(Context c, VideoItem item) {
        if (item == null) return;
        openFeed(c, Collections.singletonList(item), 0, FeedContext.singleOrList());
    }

    public static void openPlaylist(Context c, List<VideoItem> list, int startIndex) {
        openFeed(c, list, startIndex, FeedContext.singleOrList());
    }

    public static void openFeed(Context c, List<VideoItem> list, int startIndex, FeedContext ctx) {
        if (list == null || list.isEmpty()) return;
        handoffPlaylist = new ArrayList<>(list);
        handoffIndex = Math.max(0, Math.min(list.size() - 1, startIndex));
        handoffFeedContext = ctx != null ? ctx : FeedContext.singleOrList();
        c.startActivity(new Intent(c, VideoPlayerActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Theme.applyWindow(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));

        if (handoffPlaylist != null && !handoffPlaylist.isEmpty()) {
            playlist.addAll(handoffPlaylist);
            playlistIndex = handoffIndex;
            feedContext = handoffFeedContext != null ? handoffFeedContext : FeedContext.singleOrList();
            handoffPlaylist = null;
            handoffFeedContext = null;
        }
        if (playlist.isEmpty()) {
            finish();
            return;
        }

        Store s = App.get().store();
        targetQn = s.preferredQualityQn();
        int spIdx = Math.max(0, Math.min(SPEED_VALUES.length - 1, s.speedIndex()));
        normalSpeed = SPEED_VALUES[spIdx];

        buildUi();
        initExoPlayer();
        startVideoAt(playlistIndex);
        handler.postDelayed(playerAndDanmakuWatchdog, 500L);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceContainer = new FrameLayout(this);
        surfaceView = new SurfaceView(this);
        surfaceContainer.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(surfaceContainer, new FrameLayout.LayoutParams(-1, -1));

        coverMask = new ImageView(this);
        coverMask.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverMask.setAlpha(0.32f);
        root.addView(coverMask, new FrameLayout.LayoutParams(-1, -1));

        danmakuView = new BiliDanmakuView(this);
        danmakuView.setClock(new BiliDanmakuView.Clock() {
            @Override public long positionMs() { return player != null ? Math.max(0L, player.getCurrentPosition()) : 0L; }
            @Override public boolean isPlaying() { return player != null && player.isPlaying(); }
            @Override public float playbackSpeed() { return holdingFastForward ? 2.0f : normalSpeed; }
        });
        root.addView(danmakuView, new FrameLayout.LayoutParams(-1, -1));

        bufferingSpinner = new ProgressBar(this);
        bufferingSpinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.BILI_PINK));
        root.addView(bufferingSpinner, new FrameLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 40), Gravity.CENTER));

        speedBoostBadge = Ui.bold(this, "▶▶ 2.0x 倍速快进中", 13.5f, 0xFF18060D);
        speedBoostBadge.setBackground(Ui.pill(this, Ui.BILI_PINK));
        Ui.padding(speedBoostBadge, 18, 7, 18, 7);
        speedBoostBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams sblp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        sblp.topMargin = Ui.dp(this, 24);
        root.addView(speedBoostBadge, sblp);

        buildBriefTopBanner();
        buildMiniScrubHud();
        buildOsdLayer();
        buildQueueDrawer();

        commentDrawer = new CommentDrawerView(this);
        commentDrawer.setOnClose(() -> {
            if (osdVisible && commentBtn != null) Ui.forceFocus(commentBtn);
        });
        root.addView(commentDrawer, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
    }

    private void buildBriefTopBanner() {
        briefTopBanner = Ui.column(this);
        briefTopBanner.setBackground(Ui.scrimTop());
        Ui.padding(briefTopBanner, 38, 20, 38, 26);
        briefTopBanner.setVisibility(View.GONE);

        LinearLayout row = Ui.row(this);
        briefTitleText = Ui.ellipsis(this, "", 18.5f, Ui.VIDEO_TEXT, 1);
        briefTitleText.getPaint().setFakeBoldText(true);
        row.addView(briefTitleText, Ui.lp(0, -2, 1f));

        briefBadgeText = Ui.text(this, "", 11.5f, 0xFF18060D, true);
        briefBadgeText.setBackground(Ui.pill(this, Ui.BILI_PINK));
        Ui.padding(briefBadgeText, 10, 3, 10, 3);
        row.addView(briefBadgeText, Ui.margin(-2, -2, Ui.dp(this, 12), 0, 0, 0));
        briefTopBanner.addView(row);

        briefSubText = Ui.ellipsis(this, "", 12f, 0xCCD5DCE6, 1);
        briefTopBanner.addView(briefSubText, Ui.margin(-1, -2, 0, Ui.dp(this, 5), 0, 0));

        root.addView(briefTopBanner, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
    }

    private void buildMiniScrubHud() {
        miniScrubBox = Ui.row(this);
        miniScrubBox.setBackground(Ui.roundStroke(this, 0xE6121621, 16, 0x38FFFFFF, 1f));
        Ui.padding(miniScrubBox, 22, 12, 22, 12);
        miniScrubBox.setVisibility(View.GONE);

        miniSeekLine = new SeekLine(this);
        miniSeekLine.setFocusable(false);
        miniSeekLine.setClickable(false);
        miniScrubBox.addView(miniSeekLine, Ui.lp(0, Ui.dp(this, 18), 1f));

        miniScrubLabel = Ui.bold(this, "00:00 / 00:00", 13.5f, Ui.VIDEO_TEXT);
        miniScrubBox.addView(miniScrubLabel, Ui.margin(-2, -2, Ui.dp(this, 14), 0, 0, 0));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(this, 560), -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Ui.dp(this, 32);
        root.addView(miniScrubBox, lp);
    }

    private void buildOsdLayer() {
        osdLayer = new FrameLayout(this);
        osdLayer.setVisibility(View.GONE);

        // 顶部信息栏
        LinearLayout topBox = Ui.column(this);
        topBox.setBackground(Ui.scrimTop());
        Ui.padding(topBox, 38, 22, 38, 28);

        LinearLayout titleRow = Ui.row(this);
        topTitleText = Ui.ellipsis(this, "", 19f, Ui.VIDEO_TEXT, 1);
        topTitleText.getPaint().setFakeBoldText(true);
        titleRow.addView(topTitleText, Ui.lp(0, -2, 1f));

        topStreamBadge = Ui.text(this, "1080P", 12f, 0xFF18060D, true);
        topStreamBadge.setBackground(Ui.pill(this, Ui.BILI_PINK));
        Ui.padding(topStreamBadge, 10, 3, 10, 3);
        titleRow.addView(topStreamBadge, Ui.margin(-2, -2, Ui.dp(this, 12), 0, 0, 0));

        topDanmakuBadge = Ui.text(this, "弹幕同步中…", 12f, 0xFFF4F6FA, true);
        topDanmakuBadge.setBackground(Ui.roundStroke(this, 0x88141822, 100, 0x44FFFFFF, 1f));
        Ui.padding(topDanmakuBadge, 11, 3, 11, 3);
        titleRow.addView(topDanmakuBadge, Ui.margin(-2, -2, Ui.dp(this, 8), 0, 0, 0));
        topBox.addView(titleRow);

        topMetaText = Ui.ellipsis(this, "", 12.5f, 0xCCD5DCE6, 1);
        topBox.addView(topMetaText, Ui.margin(-1, -2, 0, Ui.dp(this, 6), 0, 0));
        osdLayer.addView(topBox, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // 底部极简影院主控舱（单行 7 键，彻底告别横向滚动与多层抽屉堆叠）
        LinearLayout bottomBox = Ui.column(this);
        bottomBox.setBackground(Ui.scrimBottom());
        Ui.padding(bottomBox, 38, 28, 38, 24);

        LinearLayout seekRow = Ui.row(this);
        seekLine = new SeekLine(this);
        seekLine.setOnSeek(deltaSec -> {
            stepSeekImmediate(deltaSec * 1000L);
            bumpOsdTimer();
        });
        seekLine.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    hideOsd();
                    if (pausedByUser && player != null) {
                        pausedByUser = false;
                        player.setPlayWhenReady(true);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    Ui.forceFocus(playPauseBtn);
                    return true;
                }
            }
            return false;
        });
        seekRow.addView(seekLine, Ui.lp(0, Ui.dp(this, 24), 1f));
        timeLabel = Ui.bold(this, "00:00 / 00:00", 13.5f, Ui.VIDEO_TEXT);
        seekRow.addView(timeLabel, Ui.margin(-2, -2, Ui.dp(this, 14), 0, 0, 0));
        bottomBox.addView(seekRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 12)));

        LinearLayout actions = Ui.row(this);

        playPauseBtn = Ui.overlayAction(this, "暂停", IconView.PAUSE, false);
        playPauseBtn.setOnClickListener(v -> {
            boolean wasPlaying = player != null && player.isPlaying();
            if (wasPlaying) {
                pausedByUser = true;
                player.setPlayWhenReady(false);
                bumpOsdTimer();
            } else {
                pausedByUser = false;
                if (player != null) player.setPlayWhenReady(true);
                hideOsd();
            }
        });
        bindDockKeyNav(playPauseBtn);
        actions.addView(playPauseBtn, Ui.lp(-2, Ui.dp(this, 40)));

        dmToggleBtn = Ui.overlayAction(this, "弹幕: 开", IconView.DANMAKU_ON, App.get().store().danmakuOn());
        dmToggleBtn.setOnClickListener(v -> { toggleDanmakuQuick(); bumpOsdTimer(); });
        bindDockKeyNav(dmToggleBtn);
        actions.addView(dmToggleBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        queueBtn = Ui.overlayAction(this, "选集/队列", IconView.EPISODES, false);
        queueBtn.setOnClickListener(v -> {
            hideOsd();
            openQueueDrawer();
        });
        bindDockKeyNav(queueBtn);
        actions.addView(queueBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        qualityBtn = Ui.overlayAction(this, "清晰度", IconView.QUALITY, false);
        qualityBtn.setOnClickListener(v -> openQualityDialog());
        bindDockKeyNav(qualityBtn);
        actions.addView(qualityBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        engageBtn = Ui.overlayAction(this, "点赞·三连", IconView.THUMB_UP, false);
        engageBtn.setOnClickListener(v -> openEngagementDialog());
        bindDockKeyNav(engageBtn);
        actions.addView(engageBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        commentBtn = Ui.overlayAction(this, "评论", IconView.COMMENT, false);
        commentBtn.setOnClickListener(v -> {
            if (currentVideo != null && currentVideo.aid > 0) {
                hideOsd();
                commentDrawer.open(currentVideo.aid, currentVideo.replyCount);
            }
        });
        bindDockKeyNav(commentBtn);
        actions.addView(commentBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        moreBtn = Ui.overlayAction(this, "更多", IconView.SETTING, false);
        moreBtn.setOnClickListener(v -> openMoreSettingsSheet());
        bindDockKeyNav(moreBtn);
        actions.addView(moreBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        bottomBox.addView(actions);
        osdLayer.addView(bottomBox, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        root.addView(osdLayer, new FrameLayout.LayoutParams(-1, -1));
    }

    private void bindDockKeyNav(View btn) {
        btn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    Ui.forceFocus(seekLine);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    hideOsd();
                    if (pausedByUser && player != null) {
                        pausedByUser = false;
                        player.setPlayWhenReady(true);
                    }
                    return true;
                }
            }
            return false;
        });
    }

    private void buildQueueDrawer() {
        queueDrawer = new FrameLayout(this);
        queueDrawer.setBackgroundColor(0x8A000000);
        queueDrawer.setVisibility(View.GONE);
        queueDrawer.setClickable(true);

        LinearLayout panel = Ui.column(this);
        panel.setBackground(Ui.roundStroke(this, 0xF7141822, 0, Ui.SEPARATOR, 1f));
        Ui.padding(panel, 22, 20, 22, 20);
        queueDrawer.addView(panel, new FrameLayout.LayoutParams(Ui.dp(this, 396), -1, Gravity.RIGHT));

        LinearLayout head = Ui.row(this);
        queueDrawerTitle = Ui.bold(this, "播放队列", 18f, Ui.TEXT);
        head.addView(queueDrawerTitle, Ui.lp(0, -2, 1f));
        TextView closeBtn = Ui.action(this, "收起", -1, false);
        closeBtn.setMinHeight(Ui.dp(this, 34));
        Ui.padding(closeBtn, 12, 0, 12, 0);
        closeBtn.setOnClickListener(v -> closeQueueDrawer());
        head.addView(closeBtn, Ui.lp(-2, Ui.dp(this, 34)));
        panel.addView(head, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 10)));

        queueDrawerTabs = Ui.row(this);
        panel.addView(queueDrawerTabs, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 10)));

        FocusScrollView sc = new FocusScrollView(this);
        queueDrawerList = Ui.column(this);
        sc.addView(queueDrawerList, new FrameLayout.LayoutParams(-1, -2));
        panel.addView(sc, Ui.lp(-1, 0, 1f));

        root.addView(queueDrawer, new FrameLayout.LayoutParams(-1, -1));
    }

    private boolean isQueueDrawerOpen() {
        return queueDrawer != null && queueDrawer.getVisibility() == View.VISIBLE;
    }

    private void openQueueDrawer() {
        if (currentVideo == null) return;
        if (currentVideo.pages.size() > 1) queueDrawerMode = 1;
        else if (playlist.size() > 1 || !currentVideo.ugcEpisodes.isEmpty()) queueDrawerMode = 0;
        else queueDrawerMode = 2;

        rebuildQueueDrawerContent(true);
        queueDrawer.setVisibility(View.VISIBLE);
        View panel = queueDrawer.getChildAt(0);
        panel.setTranslationX(Ui.dp(this, 56));
        panel.setAlpha(0f);
        panel.animate().translationX(0f).alpha(1f).setDuration(150).setInterpolator(Ui.ease()).start();
    }

    private void closeQueueDrawer() {
        if (!isQueueDrawerOpen()) return;
        queueDrawer.setVisibility(View.GONE);
    }

    private void rebuildQueueDrawerContent(boolean focusActive) {
        if (currentVideo == null) return;
        queueDrawerTabs.removeAllViews();
        queueDrawerList.removeAllViews();

        boolean hasParts = currentVideo.pages.size() > 1;
        List<VideoItem> primaryQueue = !currentVideo.ugcEpisodes.isEmpty() ? currentVideo.ugcEpisodes : playlist;
        boolean hasPrimaryQueue = primaryQueue.size() > 1;
        boolean hasRelated = !relatedList.isEmpty();

        List<Integer> modes = new ArrayList<>();
        List<String> modeNames = new ArrayList<>();
        if (hasParts) {
            modes.add(1);
            modeNames.add("分P (" + currentVideo.pages.size() + ")");
        }
        if (hasPrimaryQueue) {
            modes.add(0);
            modeNames.add(!currentVideo.ugcEpisodes.isEmpty() ? "合集" : ("连播队列 (" + playlist.size() + ")"));
        }
        if (hasRelated) {
            modes.add(2);
            modeNames.add("相关推荐");
        }
        if (modes.isEmpty()) {
            modes.add(0);
            modeNames.add("当前播放");
        }
        if (!modes.contains(queueDrawerMode)) queueDrawerMode = modes.get(0);

        queueDrawerTitle.setText(modeNames.get(modes.indexOf(queueDrawerMode)));
        queueDrawerTabs.setVisibility(modes.size() > 1 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < modes.size(); i++) {
            final int m = modes.get(i);
            TextView tab = Ui.action(this, modeNames.get(i), -1, m == queueDrawerMode);
            tab.setMinHeight(Ui.dp(this, 34));
            tab.setTextSize(12.5f);
            Ui.padding(tab, 13, 0, 13, 0);
            tab.setOnClickListener(v -> {
                queueDrawerMode = m;
                rebuildQueueDrawerContent(true);
            });
            queueDrawerTabs.addView(tab, Ui.margin(-2, Ui.dp(this, 34), i == 0 ? 0 : Ui.dp(this, 8), 0, 0, 0));
        }

        View activeFocusTarget = null;
        if (queueDrawerMode == 1 && hasParts) {
            for (int i = 0; i < currentVideo.pages.size(); i++) {
                final int idx = i;
                VideoItem.PagePart pt = currentVideo.pages.get(i);
                boolean cur = (i == activePartIndex);
                View row = makeDrawerItem(
                        "P" + pt.page + " · " + pt.partTitle,
                        VideoItem.formatSeconds(pt.durationSec),
                        cur,
                        () -> { closeQueueDrawer(); switchPartCid(idx); });
                queueDrawerList.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 7)));
                if (cur || activeFocusTarget == null) activeFocusTarget = row;
            }
        } else {
            final List<VideoItem> list = (queueDrawerMode == 2) ? relatedList : primaryQueue;
            int lim = Math.min(40, list.size());
            for (int i = 0; i < lim; i++) {
                final int idx = i;
                final VideoItem item = list.get(i);
                boolean cur = item.canonicalId().equals(currentVideo.canonicalId()) && !item.canonicalId().isEmpty();
                String meta = (item.authorName.isEmpty() ? "" : item.authorName)
                        + (item.durationSec > 0 ? (" · " + item.durationText()) : "");
                View row = makeDrawerItem(
                        (i + 1) + ". " + item.title,
                        meta,
                        cur,
                        () -> {
                            closeQueueDrawer();
                            if (list != playlist) {
                                playlist.clear();
                                playlist.addAll(list);
                            }
                            startVideoAt(idx);
                        });
                queueDrawerList.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 7)));
                if (cur || activeFocusTarget == null) activeFocusTarget = row;
            }
        }

        if (focusActive && activeFocusTarget != null) {
            final View fTarget = activeFocusTarget;
            fTarget.post(() -> Ui.forceFocus(fTarget));
        }
    }

    private View makeDrawerItem(String title, String sub, boolean active, Runnable onClick) {
        LinearLayout box = Ui.column(this);
        box.setFocusable(true);
        box.setClickable(true);
        Ui.disableDefaultHighlight(box);
        Ui.padding(box, 14, 10, 14, 10);

        final TextView t = Ui.ellipsis(this, title, 13.5f, active ? Ui.ACCENT_TEXT : Ui.TEXT, 2);
        t.getPaint().setFakeBoldText(active);
        box.addView(t);

        final TextView s = (sub != null && !sub.isEmpty())
                ? Ui.ellipsis(this, sub, 11.5f, Ui.TEXT_3, 1) : null;
        if (s != null) {
            box.addView(s, Ui.margin(-1, -2, 0, Ui.dp(this, 3), 0, 0));
        }

        Runnable paint = () -> {
            boolean f = box.hasFocus();
            box.setBackground(f ? Ui.round(this, Ui.FOCUS_FILL, 11)
                    : (active ? Ui.roundStroke(this, Ui.TINT_PRIMARY, 11, 0x77FF6699, 1f)
                    : Ui.round(this, Ui.SURFACE_2, 11)));
            t.setTextColor(f ? Ui.ON_FOCUS : (active ? Ui.ACCENT_TEXT : Ui.TEXT));
            if (s != null) s.setTextColor(f ? Ui.ON_FOCUS : Ui.TEXT_3);
        };
        paint.run();
        box.setOnFocusChangeListener((v, has) -> paint.run());
        box.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return box;
    }

    private void initExoPlayer() {
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true);
        // 快速首帧缓冲策略：起播仅需 650ms 缓冲，上下键切视频速度提升一倍以上
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(12000, 32000, 650, 1600)
                .setTargetBufferBytes(48 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build();
        player = new ExoPlayer.Builder(this, rf)
                .setLoadControl(lc)
                .build();
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();
        player.setAudioAttributes(attrs, true);
        player.setVideoSurfaceView(surfaceView);
        player.setPlaybackParameters(new PlaybackParameters(normalSpeed));

        player.addListener(new Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                coverMask.setVisibility(View.GONE);
                bufferingSpinner.setVisibility(View.GONE);
                mediaReadyForSave = true;
                enforcePendingResumeSeek();
                if (candidateIdx < candidates.size()) {
                    PlayRoute.reward(candidates.get(candidateIdx).videoUrl);
                }
                danmakuView.watchdogHeartbeat();
                prefetchNextVideoInQueue();
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) {
                    bufferingSpinner.setVisibility(View.VISIBLE);
                } else if (state == Player.STATE_READY) {
                    bufferingSpinner.setVisibility(View.GONE);
                    mediaReadyForSave = true;
                    enforcePendingResumeSeek();
                    danmakuView.watchdogHeartbeat();
                } else if (state == Player.STATE_ENDED) {
                    saveWatchProgress(true);
                    if (App.get().store().autoNext()) {
                        switchAdjacentVideo(1, false);
                    } else {
                        showOsd(true);
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                playPauseBtn.setText(isPlaying ? "暂停" : "继续");
                Ui.icon(playPauseBtn, isPlaying ? IconView.PAUSE : IconView.PLAY,
                        playPauseBtn.getCurrentTextColor(), 16);
                if (!isPlaying) {
                    saveWatchProgress(true);
                }
                danmakuView.watchdogHeartbeat();
            }

            @Override
            public void onVideoSizeChanged(VideoSize videoSize) {
                fitVideoAspect(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio);
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Diag.w("player", "ExoPlayer error: " + error.getErrorCodeName() + " idx=" + candidateIdx);
                if (candidateIdx < candidates.size()) {
                    PlayRoute.penalize(candidates.get(candidateIdx).videoUrl);
                }
                tryNextCandidate("播放线路波动，已自动切换备用源…");
            }
        });
    }

    /**
     * 关键修复：DASH 分离流 (MergingMediaSource + ProgressiveMediaSource) 在解析 fMP4 sidx 索引前
     * isSeekable=false 或 duration 未就绪，可能导致初始 startPosMs 被重置为 0。
     * 持续在 STATE_READY / 首帧 / 心跳中校验，直到真实播放游标抵达目标续播位才解除保护锁！
     */
    private void enforcePendingResumeSeek() {
        if (player == null || pendingResumeSeekMs < 1000L) return;
        long target = pendingResumeSeekMs;
        long dur = player.getDuration();
        if (dur > 10_000L && target >= dur - 2500L) {
            pendingResumeSeekMs = 0L;
            pendingResumeAttempts = 0;
            return;
        }
        long cur = Math.max(0L, player.getCurrentPosition());
        if (Math.abs(cur - target) <= 2500L) {
            pendingResumeSeekMs = 0L;
            pendingResumeAttempts = 0;
            if (!resumeToastShown) {
                resumeToastShown = true;
                Ui.notice(root, "已自动续播至 " + VideoItem.formatSeconds(target / 1000L));
            }
            return;
        }
        pendingResumeAttempts++;
        if (dur > 0 || player.isCurrentMediaItemSeekable() || pendingResumeAttempts >= 3) {
            player.seekTo(target);
            danmakuView.onPlayerSeek(target);
            if (!resumeToastShown) {
                resumeToastShown = true;
                Ui.notice(root, "已自动续播至 " + VideoItem.formatSeconds(target / 1000L));
            }
        }
        if (pendingResumeAttempts >= 10) {
            pendingResumeSeekMs = 0L;
            pendingResumeAttempts = 0;
        }
    }

    private void fitVideoAspect(int vw, int vh, float par) {
        if (vw <= 0 || vh <= 0 || surfaceContainer.getWidth() <= 0 || surfaceContainer.getHeight() <= 0) return;
        int sw = surfaceContainer.getWidth();
        int sh = surfaceContainer.getHeight();
        float videoAspect = (vw * (par > 0 ? par : 1f)) / vh;
        float screenAspect = (float) sw / sh;
        int outW, outH;
        if (videoAspect > screenAspect) {
            outW = sw;
            outH = Math.round(sw / videoAspect);
        } else {
            outH = sh;
            outW = Math.round(sh * videoAspect);
        }
        surfaceView.setLayoutParams(new FrameLayout.LayoutParams(outW, outH, Gravity.CENTER));
    }

    private void startVideoAt(int index) {
        if (index < 0 || index >= playlist.size()) return;
        if (pendingScrubTargetMs >= 0L) commitAccumulatedScrub();
        saveWatchProgress(true);
        mediaReadyForSave = false;
        mediaBoundVideo = null;
        mediaBoundGeneration = -1;

        final int gen = ++playGeneration;
        hideOsd();
        player.stop();
        player.clearMediaItems();

        playlistIndex = index;
        currentVideo = playlist.get(index);
        pausedByUser = false;
        pendingScrubTargetMs = -1L;
        pendingResumeSeekMs = 0L;
        pendingResumeAttempts = 0;
        resumeToastShown = false;
        interestRecordedForCurrent = false;
        lastDiskSaveSec = -1L;
        relatedList.clear();

        // 距离队列末尾不足 5 条时，后台提前静默续接当前频道/破圈混合推荐流，保证按 ↓ 永远秒切不断流！
        if (playlist.size() - playlistIndex <= 5) {
            prefetchFeedStreamTailAsync();
        }

        // 恢复该视频上次观看的分P与 CID 记忆
        PlaybackMemory.Record remembered = PlaybackMemory.findVideo(currentVideo);
        activePartIndex = remembered != null ? Math.max(0, remembered.partIndex) : 0;
        activeCid = (remembered != null && remembered.cid > 0) ? remembered.cid : currentVideo.cid;

        if (!currentVideo.bvid.isEmpty()) {
            App.get().store().markFeedSeen(currentVideo.bvid);
        }

        danmakuView.clearScreenItems();
        coverMask.setVisibility(View.VISIBLE);
        if (!currentVideo.fixCover().isEmpty()) {
            Images.load(currentVideo.fixCover(), coverMask, 960, 0);
        }
        bufferingSpinner.setVisibility(View.VISIBLE);
        updateMetaUi();
        showBriefTopBanner();

        if (currentVideo.isPgc && activeCid > 0) {
            loadStreamAndDanmaku(gen, currentVideo, activeCid);
            return;
        }

        // 若已知有效 CID（如后台预热或记忆命中），立即并行拉流起播，无需串行苦等 videoDetail！
        final long fastStartCid = activeCid;
        if (fastStartCid > 0) {
            loadStreamAndDanmaku(gen, currentVideo, fastStartCid);
        }

        Async.run(() -> App.get().api().videoDetail(currentVideo.bvid, currentVideo.aid), (detail, err) -> {
            if (isFinishing() || gen != playGeneration) return;
            if (detail != null) {
                long keepProgress = currentVideo.progressSec;
                String keepBadge = currentVideo.badge;
                boolean keepPgc = currentVideo.isPgc;
                long keepEp = currentVideo.epId;
                long keepSeason = currentVideo.seasonId;

                currentVideo = detail;
                if (keepProgress > 0 && currentVideo.progressSec <= 0) currentVideo.progressSec = keepProgress;
                if ((currentVideo.badge == null || currentVideo.badge.isEmpty()) && keepBadge != null) {
                    currentVideo.badge = keepBadge;
                }
                if (keepPgc) currentVideo.isPgc = true;
                if (keepEp > 0 && currentVideo.epId <= 0) currentVideo.epId = keepEp;
                if (keepSeason > 0 && currentVideo.seasonId <= 0) currentVideo.seasonId = keepSeason;
                playlist.set(playlistIndex, currentVideo);
                // 关键修复：fastStartCid 并行起播时 mediaBoundVideo 指向列表旧对象，详情返回替换 currentVideo 时必须同步重绑引用！
                if (mediaBoundGeneration == gen) {
                    mediaBoundVideo = currentVideo;
                }

                PlaybackMemory.Record rec = PlaybackMemory.findVideo(currentVideo);
                if (rec != null && rec.cid > 0 && currentVideo.pages.size() > 1) {
                    for (int i = 0; i < currentVideo.pages.size(); i++) {
                        if (currentVideo.pages.get(i).cid == rec.cid) {
                            activePartIndex = i;
                            activeCid = rec.cid;
                            break;
                        }
                    }
                }
                if (activeCid <= 0) activeCid = currentVideo.cid;
                for (int i = 0; i < currentVideo.pages.size(); i++) {
                    if (currentVideo.pages.get(i).cid == activeCid) {
                        activePartIndex = i;
                        break;
                    }
                }
            }
            if (activeCid <= 0) {
                Ui.notice(root, err != null ? ("视频加载失败：" + err.getMessage()) : "未获取到有效视频 CID");
                bufferingSpinner.setVisibility(View.GONE);
                return;
            }
            updateMetaUi();
            if (fastStartCid <= 0 || fastStartCid != activeCid) {
                loadStreamAndDanmaku(gen, currentVideo, activeCid);
            }
            loadRelatedAsync(gen, currentVideo);
        });
    }

    /** 后台静默预解析队列下一条视频的 CID，使遥控器按 ↓ 切视频达到秒开体验。 */
    private void prefetchNextVideoInQueue() {
        final int nextIdx = playlistIndex + 1;
        if (nextIdx < 0 || nextIdx >= playlist.size()) return;
        final VideoItem next = playlist.get(nextIdx);
        if (next == null || next.cid > 0 || next.isPgc) return;
        Async.runBg(() -> App.get().api().videoDetail(next.bvid, next.aid), (detail, err) -> {
            if (detail != null && detail.cid > 0 && nextIdx < playlist.size() && playlist.get(nextIdx) == next) {
                next.cid = detail.cid;
                if (next.aid <= 0) next.aid = detail.aid;
                if (next.pages.isEmpty() && !detail.pages.isEmpty()) next.pages.addAll(detail.pages);
            }
        });
    }

    private void switchPartCid(int partIndex) {
        if (currentVideo == null || partIndex < 0 || partIndex >= currentVideo.pages.size()) return;
        if (pendingScrubTargetMs >= 0L) commitAccumulatedScrub();
        saveWatchProgress(true);
        mediaReadyForSave = false;
        mediaBoundVideo = null;
        mediaBoundGeneration = -1;
        final int gen = ++playGeneration;
        player.stop();
        player.clearMediaItems();
        activePartIndex = partIndex;
        activeCid = currentVideo.pages.get(partIndex).cid;
        pausedByUser = false;
        pendingResumeSeekMs = 0L;
        pendingResumeAttempts = 0;
        resumeToastShown = false;
        lastDiskSaveSec = -1L;
        danmakuView.clearScreenItems();
        bufferingSpinner.setVisibility(View.VISIBLE);
        updateMetaUi();
        showBriefTopBanner();
        loadStreamAndDanmaku(gen, currentVideo, activeCid);
    }

    /**
     * 遥控器上下键无缝切视频：
     * dir = +1 (↓ 下一个视频/分P/合集/相关推荐/推荐续流)
     * dir = -1 (↑ 上一个视频/分P)
     */
    private void switchAdjacentVideo(int dir, boolean manual) {
        long now = SystemClock.uptimeMillis();
        if (manual && now - lastSwitchVideoMs < 220L) return;
        lastSwitchVideoMs = now;

        if (dir > 0) {
            if (currentVideo != null && currentVideo.pages.size() > 1
                    && activePartIndex + 1 < currentVideo.pages.size()) {
                switchPartCid(activePartIndex + 1);
                return;
            }
            if (playlistIndex + 1 < playlist.size()) {
                startVideoAt(playlistIndex + 1);
                return;
            }
            // 已到当前列表末尾：仅在单视频/合集模式下续接合集或最多 2 条相关；信息流模式直接续拉鲜活推荐/热门流，绝不陷入同类死循环！
            if (!feedContext.isContinuousFeed() && appendContinuationToPlaylist()) {
                startVideoAt(playlistIndex + 1);
                return;
            }
            fetchMoreFeedAndAdvance(manual);
        } else {
            if (currentVideo != null && currentVideo.pages.size() > 1 && activePartIndex > 0) {
                switchPartCid(activePartIndex - 1);
                return;
            }
            if (playlistIndex > 0) {
                startVideoAt(playlistIndex - 1);
                return;
            }
            if (manual) {
                Ui.notice(root, "已是队列第 1 个视频");
            }
        }
    }

    private boolean appendContinuationToPlaylist() {
        Set<String> existing = new HashSet<>();
        for (VideoItem v : playlist) {
            if (v != null) v.registerKeys(existing);
        }
        int before = playlist.size();
        if (currentVideo != null && !currentVideo.ugcEpisodes.isEmpty()) {
            int curEp = -1;
            for (int i = 0; i < currentVideo.ugcEpisodes.size(); i++) {
                if (currentVideo.ugcEpisodes.get(i).canonicalId().equals(currentVideo.canonicalId())) {
                    curEp = i;
                    break;
                }
            }
            int start = curEp >= 0 ? curEp + 1 : 0;
            for (int i = start; i < currentVideo.ugcEpisodes.size(); i++) {
                VideoItem ep = currentVideo.ugcEpisodes.get(i);
                if (ep != null && !ep.canonicalId().isEmpty() && !ep.matchesAnyKey(existing)) {
                    ep.registerKeys(existing);
                    playlist.add(ep);
                }
            }
        }
        // 单视频进入时最多仅衔接 2 条相关推荐，随后立即转入破圈混合推荐引擎，避免无限循环同一细分主题
        if (playlist.size() == before && !relatedList.isEmpty() && singleModeRelatedAppended < 2) {
            for (VideoItem rel : relatedList) {
                if (rel != null && !rel.canonicalId().isEmpty() && !rel.matchesAnyKey(existing)) {
                    rel.registerKeys(existing);
                    playlist.add(rel);
                    singleModeRelatedAppended++;
                    if (playlist.size() - before >= 2 || singleModeRelatedAppended >= 2) break;
                }
            }
        }
        return playlist.size() > before;
    }

    private void prefetchFeedStreamTailAsync() {
        if (fetchingMoreFeed || !feedContext.isContinuousFeed()) return;
        fetchingMoreFeed = true;
        Async.run(this::pullNextBatchFromContextBlocking, (more, err) -> {
            fetchingMoreFeed = false;
            if (isFinishing() || more == null || more.isEmpty()) return;
            int added = appendUniqueToPlaylist(more);
            if (added > 0) {
                updateQueueBtnLabel();
                prefetchNextVideoInQueue();
            }
        });
    }

    private void fetchMoreFeedAndAdvance(final boolean manual) {
        if (fetchingMoreFeed) {
            if (manual) Ui.notice(root, "正在为您加载下一批新鲜视频…");
            return;
        }
        fetchingMoreFeed = true;
        if (manual) Ui.notice(root, "正在为您续接下一批多元推荐流…");
        Async.run(this::pullNextBatchFromContextBlocking, (more, err) -> {
            fetchingMoreFeed = false;
            if (isFinishing()) return;
            int added = (more != null && !more.isEmpty()) ? appendUniqueToPlaylist(more) : 0;
            if (added > 0 && playlistIndex + 1 < playlist.size()) {
                updateQueueBtnLabel();
                startVideoAt(playlistIndex + 1);
            } else if (manual) {
                Ui.notice(root, "暂无更多可连播视频");
            }
        });
    }

    private List<VideoItem> pullNextBatchFromContextBlocking() throws Exception {
        BiliApi api = App.get().api();
        switch (feedContext.mode) {
            case FeedContext.MODE_RECOMMEND:
                return RecommendMixer.shared().fetchNextBatch();
            case FeedContext.MODE_POPULAR: {
                List<VideoItem> pop = api.popularFeed(feedContext.nextPage++);
                if (pop != null && !pop.isEmpty()) return pop;
                return RecommendMixer.shared().fetchNextBatch();
            }
            case FeedContext.MODE_WEEKLY: {
                List<VideoItem> wk = api.weeklyMustWatch(feedContext.nextPage++);
                if (wk != null && !wk.isEmpty()) return wk;
                return RecommendMixer.shared().fetchNextBatch();
            }
            case FeedContext.MODE_REGION: {
                List<VideoItem> reg = api.regionFeed(feedContext.rid, feedContext.nextPage++);
                if (reg != null && !reg.isEmpty()) return reg;
                return RecommendMixer.shared().fetchNextBatch();
            }
            case FeedContext.MODE_DYNAMIC: {
                if (feedContext.nextOffset != null && !feedContext.nextOffset.isEmpty()) {
                    BiliApi.DynamicFeedPage dp = api.dynamicVideoFeedPage(feedContext.nextOffset);
                    feedContext.nextOffset = dp.hasMore ? dp.nextOffset : "";
                    if (!dp.items.isEmpty()) return dp.items;
                }
                return RecommendMixer.shared().fetchNextBatch();
            }
            case FeedContext.MODE_SEARCH: {
                if (feedContext.keyword != null && !feedContext.keyword.isEmpty()) {
                    List<VideoItem> srch = api.searchVideos(feedContext.keyword, feedContext.nextPage++);
                    if (srch != null && !srch.isEmpty()) return srch;
                }
                return RecommendMixer.shared().fetchNextBatch();
            }
            default:
                return RecommendMixer.shared().fetchNextBatch();
        }
    }

    private int appendUniqueToPlaylist(List<VideoItem> incoming) {
        if (incoming == null || incoming.isEmpty()) return 0;
        Set<String> existing = new HashSet<>();
        for (VideoItem v : playlist) {
            if (v != null) v.registerKeys(existing);
        }
        int added = 0;
        for (VideoItem v : incoming) {
            if (v != null && !v.canonicalId().isEmpty() && !v.matchesAnyKey(existing)) {
                v.registerKeys(existing);
                playlist.add(v);
                added++;
            }
        }
        return added;
    }

    private void loadStreamAndDanmaku(final int gen, final VideoItem video, final long cid) {
        final long startPosMs = Math.max(0L, PlaybackMemory.getResumeMs(video, cid));
        pendingResumeSeekMs = startPosMs;
        pendingResumeAttempts = 0;

        topDanmakuBadge.setText("弹幕加载中…");
        activeTimeline = App.get().api().danmaku().bootstrap(
                video.aid, cid, startPosMs, video.durationSec * 1000L,
                (tl, count, summary) -> {
                    if (isFinishing() || gen != playGeneration) return;
                    topDanmakuBadge.setText(App.get().store().danmakuOn() ? summary : "弹幕已关");
                    danmakuView.onTimelineDataGrew();
                });
        danmakuView.bindTimeline(activeTimeline, startPosMs);

        Async.run(() -> App.get().api().resolvePlayStream(video, cid, targetQn), (ps, err) -> {
            if (isFinishing() || gen != playGeneration) return;
            if (ps == null) {
                bufferingSpinner.setVisibility(View.GONE);
                Ui.notice(root, err != null ? err.getMessage() : "获取播放源失败");
                return;
            }
            playStream = ps;
            candidates = ps.buildCandidates(targetQn, App.get().store().preferHevc());
            candidateIdx = 0;
            if (candidates.isEmpty()) {
                bufferingSpinner.setVisibility(View.GONE);
                Ui.notice(root, "该视频暂无可用播放流（可能需大会员权限）");
                return;
            }
            playCurrentCandidate(startPosMs);
        });
    }

    private void playCurrentCandidate(long startPosMs) {
        if (candidateIdx < 0 || candidateIdx >= candidates.size() || player == null) return;
        PlayStream.ResolvedPair pair = candidates.get(candidateIdx);
        transferredBytes.set(0L);
        lastWatchdogBytes = 0L;
        stallTicks = 0;
        pendingResumeSeekMs = Math.max(0L, startPosMs);

        String codecTag = pair.codecId == PlayStream.CODEC_HEVC ? "HEVC" : "AVC";
        String badge = pair.qualityLabel + " · " + codecTag;
        topStreamBadge.setText(badge);
        briefBadgeText.setText(badge);
        qualityBtn.setText(pair.qualityLabel);

        DataSource.Factory dsFactory = VideoCache.cachedFactory(this, "https://www.bilibili.com/", transferredBytes);
        ProgressiveMediaSource.Factory prog = new ProgressiveMediaSource.Factory(dsFactory)
                .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(2));

        MediaSource source;
        if (pair.dash && !pair.audioUrl.isEmpty()) {
            MediaItem vItem = new MediaItem.Builder()
                    .setUri(pair.videoUrl)
                    .setCustomCacheKey("bili_v_" + activeCid + "_" + pair.qualityQn + "_" + pair.codecId)
                    .build();
            MediaItem aItem = new MediaItem.Builder()
                    .setUri(pair.audioUrl)
                    .setCustomCacheKey("bili_a_" + activeCid)
                    .build();
            source = new MergingMediaSource(true, true,
                    prog.createMediaSource(vItem),
                    prog.createMediaSource(aItem));
        } else {
            MediaItem item = new MediaItem.Builder()
                    .setUri(pair.videoUrl)
                    .setCustomCacheKey("bili_p_" + activeCid + "_" + pair.qualityQn)
                    .build();
            source = prog.createMediaSource(item);
        }

        player.setMediaSource(source, Math.max(0L, startPosMs));
        mediaBoundVideo = currentVideo;
        mediaBoundGeneration = playGeneration;
        player.setPlaybackParameters(new PlaybackParameters(normalSpeed));
        player.prepare();
        player.setPlayWhenReady(!pausedByUser);
    }

    private void tryNextCandidate(String toastMsg) {
        long curPos = player != null ? Math.max(pendingResumeSeekMs, player.getCurrentPosition()) : pendingResumeSeekMs;
        if (candidateIdx + 1 < candidates.size()) {
            candidateIdx++;
            if (toastMsg != null) Ui.notice(root, toastMsg);
            playCurrentCandidate(curPos);
        } else {
            bufferingSpinner.setVisibility(View.GONE);
            Ui.notice(root, "所有备用播放线路均不可用，请尝试切换清晰度或检查网络");
        }
    }

    private void loadRelatedAsync(final int gen, final VideoItem video) {
        if (video.isPgc) return;
        Async.runBg(() -> App.get().api().relatedVideos(video.bvid, video.aid), (rel, err) -> {
            if (isFinishing() || gen != playGeneration || rel == null) return;
            relatedList.clear();
            relatedList.addAll(rel);
            if (!feedContext.isContinuousFeed() && playlist.size() <= 1 && !relatedList.isEmpty()) {
                appendContinuationToPlaylist();
                prefetchNextVideoInQueue();
            }
            updateQueueBtnLabel();
        });
    }

    private void updateMetaUi() {
        if (currentVideo == null) return;
        String partSuffix = "";
        if (currentVideo.pages.size() > 1 && activePartIndex < currentVideo.pages.size()) {
            VideoItem.PagePart pt = currentVideo.pages.get(activePartIndex);
            boolean sameAsMain = pt.partTitle == null || pt.partTitle.isEmpty() || pt.partTitle.equals(currentVideo.title);
            partSuffix = sameAsMain ? ("  [P" + pt.page + "]") : ("  [P" + pt.page + " " + pt.partTitle + "]");
        }
        String fullTitle = currentVideo.title + partSuffix;
        topTitleText.setText(fullTitle);
        briefTitleText.setText(fullTitle);

        String sourceTag = (currentVideo.badge != null && (currentVideo.badge.startsWith("破圈")
                || "全站热门".equals(currentVideo.badge) || "每周必看".equals(currentVideo.badge)
                || "口碑必刷".equals(currentVideo.badge)))
                ? ("【" + currentVideo.badge + "】 ") : "";
        String queuePos = playlist.size() > 1
                ? ("[" + (playlistIndex + 1) + "/" + playlist.size() + (feedContext.isContinuousFeed() ? "+" : "") + "]  ")
                : "";
        String meta = sourceTag + queuePos
                + (currentVideo.authorName.isEmpty() ? "" : ("UP " + currentVideo.authorName))
                + (currentVideo.viewCount > 0 ? (" · " + VideoItem.formatCount(currentVideo.viewCount) + "播放") : "")
                + "   |   ↑↓ 切视频 · ←→ 快进退 · OK 暂停/菜单";
        topMetaText.setText(meta);
        briefSubText.setText(meta);

        boolean engaged = currentVideo.liked || currentVideo.coinedCount > 0 || currentVideo.favored;
        String engageLabel = (currentVideo.liked && currentVideo.coinedCount > 0 && currentVideo.favored)
                ? "已三连"
                : (currentVideo.liked ? ("已赞 " + (currentVideo.likeCount > 0 ? VideoItem.formatCount(currentVideo.likeCount) : "")).trim()
                : ("点赞 " + (currentVideo.likeCount > 0 ? VideoItem.formatCount(currentVideo.likeCount) : "三连")).trim());
        engageBtn.setText(engageLabel);
        Ui.setOverlayActive(engageBtn, engaged);

        boolean dmOn = App.get().store().danmakuOn();
        dmToggleBtn.setText(dmOn ? "弹幕: 开" : "弹幕: 关");
        Ui.icon(dmToggleBtn, dmOn ? IconView.DANMAKU_ON : IconView.DANMAKU_OFF,
                dmToggleBtn.getCurrentTextColor(), 16);
        Ui.setOverlayActive(dmToggleBtn, dmOn);

        updateQueueBtnLabel();

        commentBtn.setText(currentVideo.replyCount > 0
                ? ("评论 " + VideoItem.formatCount(currentVideo.replyCount)) : "评论");
    }

    private void updateQueueBtnLabel() {
        if (currentVideo == null || queueBtn == null) return;
        if (currentVideo.pages.size() > 1) {
            queueBtn.setText("分P " + (activePartIndex + 1) + "/" + currentVideo.pages.size());
        } else if (!currentVideo.ugcEpisodes.isEmpty()) {
            queueBtn.setText("合集 (" + currentVideo.ugcEpisodes.size() + ")");
        } else if (playlist.size() > 1) {
            queueBtn.setText("队列 " + (playlistIndex + 1) + "/" + playlist.size());
        } else {
            queueBtn.setText("选集/推荐");
        }
    }

    private void tickWatchdog() {
        if (player == null || currentVideo == null) return;
        watchdogTicks++;
        long pos = Math.max(0L, player.getCurrentPosition());
        long buf = Math.max(pos, player.getBufferedPosition());
        long dur = Math.max(0L, player.getDuration());

        long displayPos = pendingScrubTargetMs >= 0L ? pendingScrubTargetMs : pos;
        seekLine.update(displayPos, buf, dur);
        timeLabel.setText(VideoItem.formatSeconds(displayPos / 1000L) + " / "
                + VideoItem.formatSeconds(dur > 0 ? dur / 1000L : currentVideo.durationSec));

        if (activeTimeline != null && activeCid > 0) {
            App.get().api().danmaku().ensureWindowLoaded(activeTimeline, pos,
                    dur > 0 ? dur : currentVideo.durationSec * 1000L,
                    (tl, count, summary) -> {
                        if (!isFinishing()) {
                            topDanmakuBadge.setText(App.get().store().danmakuOn() ? summary : "弹幕已关");
                            danmakuView.onTimelineDataGrew();
                        }
                    });
        }
        danmakuView.watchdogHeartbeat();

        if (player.getPlaybackState() == Player.STATE_BUFFERING && player.getPlayWhenReady()) {
            long curBytes = transferredBytes.get();
            if (curBytes - lastWatchdogBytes < 16384L) {
                stallTicks++;
                if (stallTicks >= 18) {
                    stallTicks = 0;
                    tryNextCandidate("当前节点响应较慢，已自动切换备用线路");
                }
            } else {
                stallTicks = 0;
                lastWatchdogBytes = curBytes;
            }
        } else {
            stallTicks = 0;
            lastWatchdogBytes = transferredBytes.get();
        }

        // 用户真实停留观看满 10 秒才计入个人兴趣分区画像，秒划跳过的视频不污染兴趣模型
        if (!interestRecordedForCurrent && pos >= 10_000L && player.getPlaybackState() == Player.STATE_READY) {
            interestRecordedForCurrent = true;
            RecommendMixer.recordUserWatched(currentVideo);
        }

        if (pendingResumeSeekMs >= 1000L && player.getPlaybackState() == Player.STATE_READY) {
            enforcePendingResumeSeek();
        }

        // 每 2 秒高频写入内存级 PlaybackMemory（0 开销，确保单次冷启动内随时秒退都有精确记忆）
        if (watchdogTicks % 4 == 0 && player.getPlaybackState() == Player.STATE_READY) {
            saveMemorySnapshotOnly();
        }

        // 每 10 秒落盘本地历史并同步 B 站云端历史
        long sec = pos / 1000L;
        if (sec >= 1 && Math.abs(sec - lastDiskSaveSec) >= 10) {
            lastDiskSaveSec = sec;
            saveWatchProgress(true);
        }
    }

    private boolean isCurrentMediaBound() {
        if (player == null || currentVideo == null || mediaBoundVideo == null) return false;
        if (mediaBoundGeneration != playGeneration) return false;
        if (mediaBoundVideo == currentVideo) return true;
        String a = mediaBoundVideo.canonicalId();
        String b = currentVideo.canonicalId();
        if (!a.isEmpty() && a.equals(b)) return true;
        return mediaBoundVideo.aid > 0 && mediaBoundVideo.aid == currentVideo.aid;
    }

    private void saveMemorySnapshotOnly() {
        if (!mediaReadyForSave || !isCurrentMediaBound()) return;
        if (player.getPlaybackState() == Player.STATE_IDLE) return;
        long pos = pendingScrubTargetMs >= 1000L
                ? pendingScrubTargetMs
                : Math.max(0L, player.getCurrentPosition());
        // 保护锁：若尚处于起播 DASH 续播 Seek 途中，绝不用 00:00~00:04 的初始缓冲位覆盖既有续播记忆！
        if (pendingResumeSeekMs >= 1000L && pendingScrubTargetMs < 0L
                && pos < 5000L && Math.abs(pos - pendingResumeSeekMs) > 3000L) {
            return;
        }
        long dur = Math.max(0L, player.getDuration());
        if (pos < 1000L) return;
        String partTitle = (currentVideo.pages.size() > 1 && activePartIndex < currentVideo.pages.size())
                ? currentVideo.pages.get(activePartIndex).partTitle : "";
        currentVideo.progressSec = pos / 1000L;
        currentVideo.lastPartIndex = activePartIndex;
        currentVideo.partCount = currentVideo.pages.size();
        if (activeCid > 0) currentVideo.cid = activeCid;
        PlaybackMemory.save(currentVideo, activeCid, activePartIndex, partTitle, pos, dur);
    }

    private void saveWatchProgress(boolean persistDisk) {
        if (!mediaReadyForSave || !isCurrentMediaBound()) return;
        long pos = pendingScrubTargetMs >= 1000L
                ? pendingScrubTargetMs
                : Math.max(0L, player.getCurrentPosition());
        saveWatchProgressAt(pos, persistDisk, false);
    }

    private void saveWatchProgressAt(long pos, boolean persistDisk, boolean forceDuringSeek) {
        if (player == null || currentVideo == null) return;
        if (!forceDuringSeek && (!mediaReadyForSave || !isCurrentMediaBound())) return;
        if (pendingResumeSeekMs >= 1000L && !forceDuringSeek
                && pos < 5000L && Math.abs(pos - pendingResumeSeekMs) > 3000L) {
            return;
        }
        long dur = Math.max(0L, player.getDuration());
        if (dur <= 0 && currentVideo.durationSec > 0) dur = currentVideo.durationSec * 1000L;
        if (pos < 1000L) return;

        String partTitle = (currentVideo.pages.size() > 1 && activePartIndex < currentVideo.pages.size())
                ? currentVideo.pages.get(activePartIndex).partTitle : "";
        currentVideo.progressSec = pos / 1000L;
        currentVideo.lastPartIndex = activePartIndex;
        currentVideo.partCount = currentVideo.pages.size();
        if (activeCid > 0) currentVideo.cid = activeCid;

        PlaybackMemory.save(currentVideo, activeCid, activePartIndex, partTitle, pos, dur);
        if (!persistDisk) return;

        App.get().store().recordHistory(currentVideo, pos);
        final long aid = currentVideo.aid;
        final long cid = activeCid;
        final long sec = pos / 1000L;
        if (aid > 0 && cid > 0 && App.get().api().loggedIn()) {
            Async.runBg(() -> {
                App.get().api().reportProgress(aid, cid, sec);
                return Boolean.TRUE;
            }, null);
        }
    }

    // ------------------------------------------------------------------ 播放控制与分层弹窗
    private void stepSeekImmediate(long deltaMs) {
        if (player == null) return;
        long dur = player.getDuration();
        long cur = player.getCurrentPosition();
        long target = Math.max(0L, cur + deltaMs);
        if (dur > 0) target = Math.min(dur - 500L, target);
        pendingResumeSeekMs = 0L;
        pendingResumeAttempts = 0;
        player.seekTo(target);
        danmakuView.onPlayerSeek(target);
        seekLine.update(target, player.getBufferedPosition(), dur);
        saveWatchProgressAt(target, false, true);
    }

    /** 沉浸态累加防抖快进退：连续点按左右键时 0ms 推进浮层游标，松手 170ms 后一次性精准 Seek，彻底消除连按卡顿。 */
    private void queueAccumulatedScrub(long deltaMs) {
        if (player == null) return;
        long dur = player.getDuration() > 0 ? player.getDuration()
                : (currentVideo != null ? currentVideo.durationSec * 1000L : 0L);
        long cur = player.getCurrentPosition();
        if (pendingScrubTargetMs < 0L) {
            pendingScrubOriginMs = cur;
            pendingScrubTargetMs = cur;
        }
        long next = Math.max(0L, pendingScrubTargetMs + deltaMs);
        if (dur > 1000L) next = Math.min(dur - 500L, next);
        pendingScrubTargetMs = next;

        long diffSec = (pendingScrubTargetMs - pendingScrubOriginMs) / 1000L;
        String diffTag = (diffSec >= 0 ? "  (+" : "  (") + diffSec + "s)";
        miniSeekLine.update(pendingScrubTargetMs, player.getBufferedPosition(), dur);
        miniScrubLabel.setText(VideoItem.formatSeconds(pendingScrubTargetMs / 1000L)
                + (dur > 0 ? (" / " + VideoItem.formatSeconds(dur / 1000L)) : "") + diffTag);

        handler.removeCallbacks(hideMiniScrubTask);
        if (miniScrubBox.getVisibility() != View.VISIBLE) {
            Ui.fadeIn(miniScrubBox, 100);
        }
        handler.postDelayed(hideMiniScrubTask, 1800L);

        handler.removeCallbacks(commitScrubTask);
        handler.postDelayed(commitScrubTask, 170L);
    }

    private void commitAccumulatedScrub() {
        if (player == null || pendingScrubTargetMs < 0L) return;
        long target = pendingScrubTargetMs;
        pendingScrubTargetMs = -1L;
        pendingScrubOriginMs = -1L;
        pendingResumeSeekMs = 0L;
        pendingResumeAttempts = 0;
        player.seekTo(target);
        danmakuView.onPlayerSeek(target);
        saveWatchProgressAt(target, true, true);
    }

    private void activateTempSpeedBoost() {
        if (!rightKeyDown || osdVisible || player == null || !player.isPlaying()) return;
        holdingFastForward = true;
        player.setPlaybackParameters(new PlaybackParameters(2.0f));
        Ui.fadeIn(speedBoostBadge, 110);
    }

    private void releaseTempSpeedBoost() {
        handler.removeCallbacks(holdRightBoostTask);
        if (holdingFastForward) {
            holdingFastForward = false;
            if (player != null) player.setPlaybackParameters(new PlaybackParameters(normalSpeed));
            Ui.fadeOut(speedBoostBadge, 130);
        }
    }

    private void toggleDanmakuQuick() {
        Store s = App.get().store();
        boolean next = !s.danmakuOn();
        s.setDanmakuOn(next);
        danmakuView.applySettings();
        updateMetaUi();
        topDanmakuBadge.setText(next && activeTimeline != null ? activeTimeline.statusSummary() : "弹幕已关");
        Ui.notice(root, next ? "弹幕已开启" : "弹幕已关闭");
    }

    private void openEngagementDialog() {
        if (currentVideo == null) return;
        String likeLabel = currentVideo.liked ? "取消点赞" : ("👍 点赞支持"
                + (currentVideo.likeCount > 0 ? (" (" + VideoItem.formatCount(currentVideo.likeCount) + ")") : ""));
        String[] opts = {
                "★ 一键三连\t赞 + 2硬币 + 收藏",
                likeLabel + "\t" + (currentVideo.liked ? "已赞" : "点亮"),
                "投币支持 UP 主\t" + (currentVideo.coinedCount > 0 ? ("已投 " + currentVideo.coinedCount + " 币") : "1币 / 2币"),
                "加入收藏夹\t" + (currentVideo.favored ? "已收藏" : "选择收藏夹")
        };
        TvDialog.options(this, "互动支持", null, opts, -1, 0, engageBtn, pick -> {
            if (pick == 0) doTripleCombo();
            else if (pick == 1) doLike();
            else if (pick == 2) openCoinDialog();
            else if (pick == 3) openFavDialog();
        });
    }

    private void openMoreSettingsSheet() {
        if (currentVideo == null) return;
        Store s = App.get().store();
        String lineInfo = candidates.isEmpty() ? "自动" : ("线路 " + (candidateIdx + 1) + "/" + candidates.size());
        String upName = currentVideo.authorName.isEmpty() ? "查看主页" : currentVideo.authorName;
        String[] opts = {
                "播放倍速\t" + normalSpeed + "x",
                "弹幕显示与屏蔽设置\t" + BiliDanmakuView.AREA_LABELS[s.danmakuArea()] + " · " + BiliDanmakuView.SIZE_LABELS[s.danmakuSize()],
                "推荐流破圈探索比例\t" + s.exploreShortLabel(),
                "进入 UP 主空间\t" + upName,
                "切换备用 CDN 线路\t" + lineInfo,
                "播完自动连播下一条\t" + (s.autoNext() ? "开启" : "关闭"),
                "手机扫码分享该视频\t生成二维码"
        };
        TvDialog.options(this, "更多播放选项", null, opts, -1, 0, moreBtn, pick -> {
            switch (pick) {
                case 0:
                    openSpeedDialog();
                    break;
                case 1:
                    openDanmakuSettingsDialog();
                    break;
                case 2:
                    TvDialog.choose(this, "推荐流破圈探索比例",
                            "在个人兴趣推荐流中无重复穿插全站热门与平时少看分区的优质内容",
                            Store.EXPLORE_OPTION_LINES, s.exploreRatioIndex(), moreBtn, idx -> {
                                s.setExploreRatioIndex(idx);
                                RecommendMixer.shared().onRatioChanged();
                                Ui.notice(root, "推荐策略已更新为：" + s.exploreShortLabel() + "（下一批续流即刻生效）");
                            });
                    break;
                case 3:
                    if (currentVideo.authorMid > 0) {
                        UpSpaceActivity.open(this, currentVideo.authorMid, currentVideo.authorName, currentVideo.authorAvatar);
                    } else {
                        Ui.notice(root, "当前内容无独立 UP 主空间");
                    }
                    break;
                case 4:
                    openCandidateLineDialog();
                    break;
                case 5:
                    s.setAutoNext(!s.autoNext());
                    Ui.notice(root, "自动连播已" + (s.autoNext() ? "开启" : "关闭"));
                    break;
                case 6:
                    String url = currentVideo.isPgc && currentVideo.epId > 0
                            ? ("https://www.bilibili.com/bangumi/play/ep" + currentVideo.epId)
                            : ("https://www.bilibili.com/video/" + (currentVideo.bvid.isEmpty() ? ("av" + currentVideo.aid) : currentVideo.bvid));
                    ShareDialog.show(this, currentVideo.title, url, url);
                    break;
            }
        });
    }

    private void openCandidateLineDialog() {
        if (candidates == null || candidates.isEmpty()) return;
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            PlayStream.ResolvedPair p = candidates.get(i);
            String codec = p.codecId == PlayStream.CODEC_HEVC ? "HEVC" : "AVC";
            labels[i] = "线路 " + (i + 1) + " · " + p.qualityLabel + " (" + codec + ")";
        }
        TvDialog.choose(this, "切换播放线路", null, labels, candidateIdx, moreBtn, pick -> {
            long pos = player != null ? Math.max(0L, player.getCurrentPosition()) : 0L;
            candidateIdx = pick;
            playCurrentCandidate(pos);
        });
    }

    private void doLike() {
        if (!ensureLogged()) return;
        final boolean want = !currentVideo.liked;
        Async.run(() -> App.get().api().likeVideo(currentVideo.aid, want), (ok, err) -> {
            if (isFinishing()) return;
            if (Boolean.TRUE.equals(ok)) {
                currentVideo.liked = want;
                currentVideo.likeCount += want ? 1 : -1;
                updateMetaUi();
                Ui.notice(root, want ? "已点赞支持 UP 主！" : "已取消点赞");
            } else {
                Ui.notice(root, err != null ? err.getMessage() : "点赞失败");
            }
        });
    }

    private void doTripleCombo() {
        if (!ensureLogged()) return;
        Async.run(() -> App.get().api().tripleCombo(currentVideo.aid), (ok, err) -> {
            if (isFinishing()) return;
            if (Boolean.TRUE.equals(ok)) {
                currentVideo.liked = true;
                currentVideo.favored = true;
                currentVideo.coinedCount = Math.max(currentVideo.coinedCount, 2);
                updateMetaUi();
                Ui.notice(root, "★ 一键三连成功！");
            } else {
                Ui.notice(root, err != null ? err.getMessage() : "三连失败");
            }
        });
    }

    private void openCoinDialog() {
        if (!ensureLogged()) return;
        String[] opts = {"投 1 枚硬币（并点赞）", "投 2 枚硬币（并点赞）"};
        TvDialog.choose(this, "投币支持 UP 主", null, opts, 0, engageBtn, pick -> {
            final int coins = pick + 1;
            Async.run(() -> App.get().api().coinVideo(currentVideo.aid, coins, true), (ok, err) -> {
                if (isFinishing()) return;
                if (Boolean.TRUE.equals(ok)) {
                    currentVideo.coinedCount += coins;
                    currentVideo.liked = true;
                    updateMetaUi();
                    Ui.notice(root, "已投出 " + coins + " 枚硬币！");
                } else {
                    Ui.notice(root, err != null ? err.getMessage() : "投币失败");
                }
            });
        });
    }

    private void openFavDialog() {
        if (!ensureLogged()) return;
        Async.run(() -> App.get().api().favFolders(), (folders, err) -> {
            if (isFinishing()) return;
            if (folders == null || folders.isEmpty()) {
                Ui.notice(root, "未获取到收藏夹");
                return;
            }
            String[] labels = new String[folders.size()];
            for (int i = 0; i < folders.size(); i++) {
                UserProfile.FavFolder f = folders.get(i);
                labels[i] = f.title + " (" + f.mediaCount + ")";
            }
            TvDialog.choose(this, "收藏到收藏夹", null, labels, 0, engageBtn, pick -> {
                final UserProfile.FavFolder target = folders.get(pick);
                Async.run(() -> App.get().api().favVideo(currentVideo.aid, target.id, true), (ok, e2) -> {
                    if (!isFinishing() && Boolean.TRUE.equals(ok)) {
                        currentVideo.favored = true;
                        updateMetaUi();
                        Ui.notice(root, "已收藏至「" + target.title + "」");
                    }
                });
            });
        });
    }

    private void openQualityDialog() {
        if (playStream == null) return;
        boolean logged = App.get().api().loggedIn();
        UserProfile self = App.get().api().cachedSelfProfile();
        boolean vip = self != null && self.isVip();
        final List<Integer> qns = playStream.selectableQualities(logged, vip);
        if (qns.isEmpty()) return;
        String[] labels = new String[qns.size()];
        int curIdx = 0;
        int activeQn = (candidateIdx < candidates.size()) ? candidates.get(candidateIdx).qualityQn : targetQn;
        for (int i = 0; i < qns.size(); i++) {
            int q = qns.get(i);
            labels[i] = playStream.describeQn(q);
            if (q == activeQn) curIdx = i;
        }
        String hint = logged ? (vip ? "大会员超清画质已解锁" : "普通登录最高 1080P，大会员解锁 1080P60 / 4K")
                : "游客模式 · 扫码登录可解锁 1080P / 4K 超清画质";
        TvDialog.choose(this, "切换清晰度", hint, labels, curIdx, qualityBtn, pick -> {
            targetQn = qns.get(pick);
            App.get().store().setPreferredQualityQn(targetQn);
            saveWatchProgress(true);
            loadStreamAndDanmaku(++playGeneration, currentVideo, activeCid);
        });
    }

    private void openSpeedDialog() {
        int cur = 2;
        for (int i = 0; i < SPEED_VALUES.length; i++) {
            if (Math.abs(SPEED_VALUES[i] - normalSpeed) < 0.05f) cur = i;
        }
        TvDialog.choose(this, "播放倍速", "提示：全屏播放中长按右键 → 可临时 2.0x 倍速快进",
                SPEED_LABELS, cur, moreBtn, pick -> {
                    normalSpeed = SPEED_VALUES[pick];
                    App.get().store().setSpeedIndex(pick);
                    if (player != null && !holdingFastForward) {
                        player.setPlaybackParameters(new PlaybackParameters(normalSpeed));
                    }
                    Ui.notice(root, "倍速已设为 " + SPEED_LABELS[pick]);
                });
    }

    private void openDanmakuSettingsDialog() {
        Store s = App.get().store();
        String summary = activeTimeline != null ? activeTimeline.statusSummary() : "双源守护中";
        String[] opts = {
                "弹幕总开关\t" + (s.danmakuOn() ? "开启" : "关闭"),
                "显示区域\t" + BiliDanmakuView.AREA_LABELS[s.danmakuArea()],
                "弹幕字号\t" + BiliDanmakuView.SIZE_LABELS[s.danmakuSize()],
                "不透明度\t" + BiliDanmakuView.ALPHA_LABELS[s.danmakuAlpha()],
                "滚动速度\t" + BiliDanmakuView.SPEED_LABELS[s.danmakuSpeed()],
                "智能防刷屏屏蔽\t" + BiliDanmakuView.SHIELD_LABELS[s.danmakuShieldLevel()],
                "顶部固定弹幕\t" + (s.danmakuAllowTop() ? "显示" : "隐藏"),
                "底部固定弹幕\t" + (s.danmakuAllowBottom() ? "显示" : "隐藏"),
                "彩色弹幕\t" + (s.danmakuAllowColor() ? "保留原色" : "统一纯白"),
                "重新同步弹幕库\t立即补齐"
        };
        TvDialog.options(this, "弹幕偏好 (" + summary + ")", null, opts, -1, 0, moreBtn, pick -> {
            switch (pick) {
                case 0: s.setDanmakuOn(!s.danmakuOn()); applyDanmakuChange(); break;
                case 1:
                    TvDialog.choose(this, "显示区域", null, BiliDanmakuView.AREA_LABELS, s.danmakuArea(), moreBtn,
                            p -> { s.setDanmakuArea(p); applyDanmakuChange(); });
                    break;
                case 2:
                    TvDialog.choose(this, "弹幕字号", null, BiliDanmakuView.SIZE_LABELS, s.danmakuSize(), moreBtn,
                            p -> { s.setDanmakuSize(p); applyDanmakuChange(); });
                    break;
                case 3:
                    TvDialog.choose(this, "不透明度", null, BiliDanmakuView.ALPHA_LABELS, s.danmakuAlpha(), moreBtn,
                            p -> { s.setDanmakuAlpha(p); applyDanmakuChange(); });
                    break;
                case 4:
                    TvDialog.choose(this, "滚动速度", null, BiliDanmakuView.SPEED_LABELS, s.danmakuSpeed(), moreBtn,
                            p -> { s.setDanmakuSpeed(p); applyDanmakuChange(); });
                    break;
                case 5:
                    TvDialog.choose(this, "智能屏蔽等级", null, BiliDanmakuView.SHIELD_LABELS, s.danmakuShieldLevel(), moreBtn,
                            p -> { s.setDanmakuShieldLevel(p); applyDanmakuChange(); });
                    break;
                case 6: s.setDanmakuAllowTop(!s.danmakuAllowTop()); applyDanmakuChange(); break;
                case 7: s.setDanmakuAllowBottom(!s.danmakuAllowBottom()); applyDanmakuChange(); break;
                case 8: s.setDanmakuAllowColor(!s.danmakuAllowColor()); applyDanmakuChange(); break;
                case 9:
                    if (currentVideo != null && activeCid > 0) {
                        long pos = player != null ? player.getCurrentPosition() : 0L;
                        App.get().api().danmaku().bootstrap(currentVideo.aid, activeCid, pos,
                                currentVideo.durationSec * 1000L, (tl, cnt, sum) -> {
                                    topDanmakuBadge.setText(sum);
                                    danmakuView.onTimelineDataGrew();
                                    Ui.notice(root, sum);
                                });
                    }
                    break;
            }
        });
    }

    private void applyDanmakuChange() {
        danmakuView.applySettings();
        updateMetaUi();
        if (activeTimeline != null) {
            topDanmakuBadge.setText(App.get().store().danmakuOn() ? activeTimeline.statusSummary() : "弹幕已关");
        }
    }

    private boolean ensureLogged() {
        if (App.get().api().loggedIn()) return true;
        TvDialog.confirm(this, "需要登录 B 站账号",
                "使用手机哔哩哔哩扫码登录后，即可点赞、投币、收藏并解锁 1080P60 / 4K 超清画质。",
                "去扫码登录",
                () -> startActivity(new Intent(this, LoginActivity.class)));
        return false;
    }

    // ------------------------------------------------------------------ 分层 HUD 与遥控器按键总控
    private void showBriefTopBanner() {
        if (osdVisible) return;
        handler.removeCallbacks(hideBriefBannerTask);
        Ui.fadeIn(briefTopBanner, 130);
        handler.postDelayed(hideBriefBannerTask, 2600L);
    }

    private void showOsd(boolean focusControls) {
        handler.removeCallbacks(hideBriefBannerTask);
        briefTopBanner.setVisibility(View.GONE);
        miniScrubBox.setVisibility(View.GONE);
        osdVisible = true;
        danmakuView.setTopInsetPx(Ui.dp(this, 62));
        Ui.fadeIn(osdLayer, 140);
        if (focusControls) {
            playPauseBtn.post(() -> Ui.forceFocus(playPauseBtn));
        }
        bumpOsdTimer();
    }

    private void hideOsd() {
        handler.removeCallbacks(hideOsdTask);
        if (!osdVisible) return;
        osdVisible = false;
        danmakuView.setTopInsetPx(0);
        Ui.fadeOut(osdLayer, 140);
    }

    private void bumpOsdTimer() {
        handler.removeCallbacks(hideOsdTask);
        if (!pausedByUser) {
            handler.postDelayed(hideOsdTask, OSD_TIMEOUT_MS);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (commentDrawer != null && commentDrawer.isOpen()) {
            return super.dispatchKeyEvent(event);
        }
        int key = event.getKeyCode();
        int action = event.getAction();

        if (isQueueDrawerOpen()) {
            if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BUTTON_B) {
                if (action == KeyEvent.ACTION_UP) closeQueueDrawer();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        // 返回键：先关闭主控舱（若处于暂停则同时恢复播放或收起遮罩），再退出播放器并保存记忆
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) backDown = true;
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                boolean fire = backDown && !event.isCanceled();
                backDown = false;
                if (fire) {
                    if (osdVisible) {
                        hideOsd();
                        if (pausedByUser && player != null) {
                            pausedByUser = false;
                            player.setPlayWhenReady(true);
                        }
                    } else {
                        if (pendingScrubTargetMs >= 0L) commitAccumulatedScrub();
                        saveWatchProgress(true);
                        finish();
                    }
                }
                return true;
            }
            return true;
        }

        // 菜单键 / 设置键：不暂停直接开合主控舱
        if (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_SETTINGS || key == KeyEvent.KEYCODE_INFO) {
            if (action == KeyEvent.ACTION_UP) {
                if (osdVisible) hideOsd();
                else showOsd(true);
            }
            return true;
        }

        // 专用媒体快捷键
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && player != null) {
                boolean wantPlay = !player.isPlaying();
                pausedByUser = !wantPlay;
                player.setPlayWhenReady(wantPlay);
                if (!wantPlay) showOsd(true); else hideOsd();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_NEXT || key == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) switchAdjacentVideo(1, true);
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS || key == KeyEvent.KEYCODE_CHANNEL_UP) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) switchAdjacentVideo(-1, true);
            return true;
        }

        // 主控舱已展开：交由 7 键焦点导航
        if (osdVisible) {
            if (action == KeyEvent.ACTION_DOWN) bumpOsdTimer();
            return super.dispatchKeyEvent(event);
        }

        // ---------------- 沉浸式全屏播放手势 ----------------
        // 1. 上下键秒切上/下一条视频
        if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                switchAdjacentVideo(1, true);
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                switchAdjacentVideo(-1, true);
            }
            return true;
        }

        // 2. 右键：短按累加快进 +10s，长按临时 2.0x 倍速快进
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    rightKeyDown = true;
                    handler.postDelayed(holdRightBoostTask, 340L);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                boolean wasBoost = holdingFastForward;
                rightKeyDown = false;
                releaseTempSpeedBoost();
                if (!wasBoost) queueAccumulatedScrub(10_000L);
                return true;
            }
            return true;
        }

        // 3. 左键：累加防抖快退 -10s（长按加速 -25s）
        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (action == KeyEvent.ACTION_DOWN) {
                queueAccumulatedScrub(event.getRepeatCount() > 2 ? -25_000L : -10_000L);
                return true;
            }
            return true;
        }

        // 4. 确认键 OK：短按「暂停 + 弹出主控舱（焦点在继续键，再按 OK 即刻续播收起）」；长按「不暂停唤起主控舱」
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    okKeyDown = true;
                    okLongHandled = false;
                    handler.removeCallbacks(holdOkMenuTask);
                    handler.postDelayed(holdOkMenuTask, 380L);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(holdOkMenuTask);
                boolean tap = okKeyDown && !okLongHandled && !event.isCanceled();
                okKeyDown = false;
                okLongHandled = false;
                if (tap && player != null) {
                    if (player.isPlaying()) {
                        pausedByUser = true;
                        player.setPlayWhenReady(false);
                        showOsd(true);
                    } else {
                        pausedByUser = false;
                        player.setPlayWhenReady(true);
                        hideOsd();
                    }
                }
                return true;
            }
            return true;
        }

        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseTempSpeedBoost();
        if (pendingScrubTargetMs >= 0L) commitAccumulatedScrub();
        saveWatchProgress(true);
        if (player != null) player.setPlayWhenReady(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && !pausedByUser) {
            player.setPlayWhenReady(true);
        }
        danmakuView.applySettings();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        saveWatchProgress(true);
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

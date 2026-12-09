package tv.bilibili.lite;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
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
import tv.bilibili.lite.net.DanmakuRepository;
import tv.bilibili.lite.ui.BiliDanmakuView;
import tv.bilibili.lite.ui.CommentDrawerView;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.SeekLine;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.ShareDialog;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Diag;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.PlayRoute;
import tv.bilibili.lite.util.PlaybackMemory;
import tv.bilibili.lite.util.Store;
import tv.bilibili.lite.util.Theme;
import tv.bilibili.lite.util.VideoCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 16:9 影院级原生 DASH 播放器 + 双源防丢 60fps 弹幕引擎：
 * - Media3 ExoPlayer 音视频分离流无损合并（MergingMediaSource + SimpleCache 固定键值缓存 + 多 CDN/编码自动容灾）；
 * - 双源弹幕（Protobuf 分片预取 + XML 无头 deflate 全量兜底）+ 500ms 弹幕健康巡检守护协程，彻底根除丢弹幕；
 * - 深度遥控器适配：左右快进退、长按右键 2.0x 临时倍速、上键一键开关弹幕、长按确认键一键三连、菜单键快捷弹幕与画质面板、选集/合集/相关推荐无缝连播。
 */
public final class VideoPlayerActivity extends Activity {
    private static final float[] SPEED_VALUES = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1.0x 正常", "1.25x", "1.5x", "2.0x"};
    private static final long OSD_TIMEOUT_MS = 5200L;

    private static List<VideoItem> handoffPlaylist;
    private static int handoffIndex;

    private FrameLayout root;
    private FrameLayout surfaceContainer;
    private SurfaceView surfaceView;
    private ImageView coverMask;
    private BiliDanmakuView danmakuView;
    private ProgressBar bufferingSpinner;
    private View pauseBadge;
    private TextView speedBoostBadge;

    // 顶部与底部影院 OSD 浮层
    private FrameLayout osdLayer;
    private TextView topTitleText;
    private TextView topMetaText;
    private TextView topStreamBadge;
    private TextView topDanmakuBadge;

    private SeekLine seekLine;
    private TextView timeLabel;

    private TextView playPauseBtn;
    private TextView likeBtn;
    private TextView coinBtn;
    private TextView favBtn;
    private TextView dmToggleBtn;
    private TextView dmSettingBtn;
    private TextView qualityBtn;
    private TextView speedBtn;
    private TextView episodeBtn;
    private TextView commentBtn;
    private TextView upSpaceBtn;
    private TextView nextBtn;
    private TextView shareBtn;

    private LinearLayout shelfSection;
    private TextView shelfTitle;
    private LinearLayout shelfRow;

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

    private final AtomicLong transferredBytes = new AtomicLong();
    private long lastWatchdogBytes;
    private int stallTicks;
    private int targetQn;
    private float normalSpeed = 1.0f;
    private boolean holdingFastForward;
    private boolean okKeyDown;
    private boolean okLongHandled;
    private boolean rightKeyDown;
    private boolean backDown;
    private boolean osdVisible;
    private int playGeneration;
    private long lastHistoryReportSec = -1L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideOsdTask = this::hideOsd;
    private final Runnable holdRightBoostTask = this::activateTempSpeedBoost;

    /** 500ms 核心巡检守护：同步进度条、预取后续弹幕分片、唤醒弹幕 VSYNC 渲染循环、检测死链自动换源。 */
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
        openPlaylist(c, Collections.singletonList(item), 0);
    }

    public static void openPlaylist(Context c, List<VideoItem> list, int startIndex) {
        if (list == null || list.isEmpty()) return;
        handoffPlaylist = new ArrayList<>(list);
        handoffIndex = Math.max(0, Math.min(list.size() - 1, startIndex));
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
            handoffPlaylist = null;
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
        coverMask.setAlpha(0.35f);
        root.addView(coverMask, new FrameLayout.LayoutParams(-1, -1));

        // 60fps 硬件加速弹幕层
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
                Ui.dp(this, 42), Ui.dp(this, 42), Gravity.CENTER));

        pauseBadge = Ui.pauseIndicator(this);
        root.addView(pauseBadge, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // 长按右键 2.0x 倍速快进胶囊提示
        speedBoostBadge = Ui.bold(this, "▶▶ 2.0x 倍速快进中", 14f, 0xFF18060D);
        speedBoostBadge.setBackground(Ui.pill(this, Ui.BILI_PINK));
        Ui.padding(speedBoostBadge, 18, 8, 18, 8);
        speedBoostBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams sblp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        sblp.topMargin = Ui.dp(this, 26);
        root.addView(speedBoostBadge, sblp);

        buildOsdLayer();

        commentDrawer = new CommentDrawerView(this);
        commentDrawer.setOnClose(() -> {
            if (osdVisible && commentBtn != null) commentBtn.requestFocus();
        });
        root.addView(commentDrawer, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
    }

    private void buildOsdLayer() {
        osdLayer = new FrameLayout(this);
        osdLayer.setVisibility(View.GONE);

        // 顶部信息遮罩
        LinearLayout topBox = Ui.column(this);
        topBox.setBackground(Ui.scrimTop());
        Ui.padding(topBox, 38, 22, 38, 28);

        LinearLayout titleRow = Ui.row(this);
        topTitleText = Ui.ellipsis(this, "", 19.5f, Ui.VIDEO_TEXT, 1);
        topTitleText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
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

        topMetaText = Ui.text(this, "", 12.5f, 0xCCD5DCE6, false);
        topBox.addView(topMetaText, Ui.margin(-1, -2, 0, Ui.dp(this, 6), 0, 0));
        osdLayer.addView(topBox, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // 底部控制面板
        LinearLayout bottomBox = Ui.column(this);
        bottomBox.setBackground(Ui.scrimBottom());
        Ui.padding(bottomBox, 34, 26, 34, 22);

        // 进度条行
        LinearLayout seekRow = Ui.row(this);
        seekLine = new SeekLine(this);
        seekLine.setOnSeek(deltaSec -> {
            stepSeek(deltaSec * 1000L);
            bumpOsdTimer();
        });
        seekRow.addView(seekLine, Ui.lp(0, Ui.dp(this, 26), 1f));
        timeLabel = Ui.bold(this, "00:00 / 00:00", 13.5f, Ui.VIDEO_TEXT);
        seekRow.addView(timeLabel, Ui.margin(-2, -2, Ui.dp(this, 14), 0, 0, 0));
        bottomBox.addView(seekRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 10)));

        // 功能胶囊按钮横栏
        HorizontalScrollView actionScroll = new HorizontalScrollView(this);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.setClipToPadding(false);
        LinearLayout actions = Ui.row(this);

        playPauseBtn = Ui.overlayAction(this, "暂停", IconView.PAUSE, false);
        playPauseBtn.setOnClickListener(v -> { togglePlayPause(); bumpOsdTimer(); });
        actions.addView(playPauseBtn, Ui.lp(-2, Ui.dp(this, 40)));

        likeBtn = Ui.overlayAction(this, "点赞", IconView.THUMB_UP, false);
        likeBtn.setOnClickListener(v -> doLike());
        actions.addView(likeBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        coinBtn = Ui.overlayAction(this, "投币/三连", IconView.COIN, false);
        coinBtn.setOnClickListener(v -> openCoinOrTripleDialog());
        actions.addView(coinBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        favBtn = Ui.overlayAction(this, "收藏", IconView.STAR, false);
        favBtn.setOnClickListener(v -> openFavDialog());
        actions.addView(favBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        dmToggleBtn = Ui.overlayAction(this, "弹幕: 开", IconView.DANMAKU_ON, App.get().store().danmakuOn());
        dmToggleBtn.setOnClickListener(v -> { toggleDanmakuQuick(); bumpOsdTimer(); });
        actions.addView(dmToggleBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        dmSettingBtn = Ui.overlayAction(this, "弹幕设置", IconView.SETTING, false);
        dmSettingBtn.setOnClickListener(v -> openDanmakuSettingsDialog());
        actions.addView(dmSettingBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        qualityBtn = Ui.overlayAction(this, "清晰度", IconView.QUALITY, false);
        qualityBtn.setOnClickListener(v -> openQualityDialog());
        actions.addView(qualityBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        speedBtn = Ui.overlayAction(this, "倍速", IconView.SPEED, false);
        speedBtn.setOnClickListener(v -> openSpeedDialog());
        actions.addView(speedBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        episodeBtn = Ui.overlayAction(this, "选集", IconView.EPISODES, false);
        episodeBtn.setVisibility(View.GONE);
        episodeBtn.setOnClickListener(v -> openEpisodesDialog());
        actions.addView(episodeBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        commentBtn = Ui.overlayAction(this, "评论", IconView.COMMENT, false);
        commentBtn.setOnClickListener(v -> {
            if (currentVideo != null && currentVideo.aid > 0) {
                hideOsd();
                commentDrawer.open(currentVideo.aid, currentVideo.replyCount);
            }
        });
        actions.addView(commentBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        upSpaceBtn = Ui.overlayAction(this, "UP主", IconView.USER, false);
        upSpaceBtn.setOnClickListener(v -> {
            if (currentVideo != null && currentVideo.authorMid > 0) {
                UpSpaceActivity.open(this, currentVideo.authorMid, currentVideo.authorName, currentVideo.authorAvatar);
            }
        });
        actions.addView(upSpaceBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        nextBtn = Ui.overlayAction(this, "下一集", IconView.FAST_FORWARD, false);
        nextBtn.setOnClickListener(v -> playNextInQueue(true));
        actions.addView(nextBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        shareBtn = Ui.overlayAction(this, "分享", IconView.SHARE, false);
        shareBtn.setOnClickListener(v -> {
            if (currentVideo == null) return;
            String url = currentVideo.isPgc && currentVideo.epId > 0
                    ? ("https://www.bilibili.com/bangumi/play/ep" + currentVideo.epId)
                    : ("https://www.bilibili.com/video/" + (currentVideo.bvid.isEmpty() ? ("av" + currentVideo.aid) : currentVideo.bvid));
            ShareDialog.show(this, currentVideo.title, url, url);
        });
        actions.addView(shareBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 8), 0, 0, 0));

        actionScroll.addView(actions);
        bottomBox.addView(actionScroll);

        // 底部快捷选集 / 相关推荐抽屉轨
        shelfSection = Ui.column(this);
        shelfSection.setVisibility(View.GONE);
        shelfTitle = Ui.bold(this, "相关推荐", 13f, 0xCCFFFFFF);
        shelfSection.addView(shelfTitle, Ui.margin(-2, -2, 0, Ui.dp(this, 12), 0, Ui.dp(this, 6)));
        HorizontalScrollView shelfScroll = new HorizontalScrollView(this);
        shelfScroll.setHorizontalScrollBarEnabled(false);
        shelfRow = Ui.row(this);
        shelfScroll.addView(shelfRow);
        shelfSection.addView(shelfScroll);
        bottomBox.addView(shelfSection);

        osdLayer.addView(bottomBox, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        root.addView(osdLayer, new FrameLayout.LayoutParams(-1, -1));
    }

    private void initExoPlayer() {
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true);
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 35000, 1500, 3500)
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
                if (candidateIdx < candidates.size()) {
                    PlayRoute.reward(candidates.get(candidateIdx).videoUrl);
                }
                danmakuView.watchdogHeartbeat();
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) {
                    bufferingSpinner.setVisibility(View.VISIBLE);
                } else if (state == Player.STATE_READY) {
                    bufferingSpinner.setVisibility(View.GONE);
                    danmakuView.watchdogHeartbeat();
                } else if (state == Player.STATE_ENDED) {
                    saveWatchProgress();
                    if (App.get().store().autoNext()) {
                        playNextInQueue(false);
                    } else {
                        showOsd(true);
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                playPauseBtn.setText(isPlaying ? "暂停" : "播放");
                Ui.icon(playPauseBtn, isPlaying ? IconView.PAUSE : IconView.PLAY,
                        playPauseBtn.getCurrentTextColor(), 16);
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
                tryNextCandidate("播放线路异常，正在自动切换备用源…");
            }
        });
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
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(outW, outH, Gravity.CENTER);
        surfaceView.setLayoutParams(lp);
    }

    private void startVideoAt(int index) {
        if (index < 0 || index >= playlist.size()) return;
        saveWatchProgress();
        playlistIndex = index;
        currentVideo = playlist.get(index);
        activePartIndex = 0;
        activeCid = currentVideo.cid;
        relatedList.clear();
        if (!currentVideo.bvid.isEmpty()) {
            App.get().store().markFeedSeen(currentVideo.bvid);
        }

        final int gen = ++playGeneration;
        player.stop();
        player.clearMediaItems();
        danmakuView.clearScreenItems();
        coverMask.setVisibility(View.VISIBLE);
        if (!currentVideo.fixCover().isEmpty()) {
            Images.load(currentVideo.fixCover(), coverMask, 960, 0);
        }
        bufferingSpinner.setVisibility(View.VISIBLE);
        pauseBadge.setVisibility(View.GONE);
        updateMetaUi();
        showInfoBannerBriefly();

        if (currentVideo.isPgc && activeCid > 0) {
            loadStreamAndDanmaku(gen, currentVideo, activeCid);
            return;
        }

        Async.run(() -> App.get().api().videoDetail(currentVideo.bvid, currentVideo.aid), (detail, err) -> {
            if (isFinishing() || gen != playGeneration) return;
            if (detail != null) {
                long keepProgress = currentVideo.progressSec;
                currentVideo = detail;
                if (keepProgress > 0 && currentVideo.progressSec <= 0) currentVideo.progressSec = keepProgress;
                playlist.set(playlistIndex, currentVideo);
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
            loadStreamAndDanmaku(gen, currentVideo, activeCid);
            loadRelatedAsync(gen, currentVideo);
        });
    }

    private void switchPartCid(int partIndex) {
        if (currentVideo == null || partIndex < 0 || partIndex >= currentVideo.pages.size()) return;
        saveWatchProgress();
        activePartIndex = partIndex;
        activeCid = currentVideo.pages.get(partIndex).cid;
        final int gen = ++playGeneration;
        player.stop();
        danmakuView.clearScreenItems();
        bufferingSpinner.setVisibility(View.VISIBLE);
        updateMetaUi();
        loadStreamAndDanmaku(gen, currentVideo, activeCid);
    }

    private void loadStreamAndDanmaku(final int gen, final VideoItem video, final long cid) {
        long resumeMs = PlaybackMemory.get(video.canonicalId(), cid);
        if (resumeMs <= 0 && video.progressSec > 3 && (video.durationSec <= 0 || video.progressSec < video.durationSec - 5)) {
            resumeMs = video.progressSec * 1000L;
        }
        final long startPosMs = Math.max(0L, resumeMs);

        // 1. 立即并行启动双源弹幕加载（不等待视频首帧，起播即有弹幕！）
        topDanmakuBadge.setText("弹幕双源加载中…");
        activeTimeline = App.get().api().danmaku().bootstrap(
                video.aid, cid, startPosMs, video.durationSec * 1000L,
                (tl, count, summary) -> {
                    if (isFinishing() || gen != playGeneration) return;
                    topDanmakuBadge.setText(App.get().store().danmakuOn() ? summary : "弹幕已关闭");
                    danmakuView.onTimelineDataGrew();
                });
        danmakuView.bindTimeline(activeTimeline, startPosMs);

        // 2. 拉取 DASH / MP4 播放地址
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

        String codecTag = pair.codecId == PlayStream.CODEC_HEVC ? "HEVC" : "AVC";
        topStreamBadge.setText(pair.qualityLabel + " · " + codecTag);
        qualityBtn.setText(pair.qualityLabel);
        speedBtn.setText(normalSpeed + "x");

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
        player.setPlaybackParameters(new PlaybackParameters(normalSpeed));
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void tryNextCandidate(String toastMsg) {
        long curPos = player != null ? Math.max(0L, player.getCurrentPosition()) : 0L;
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
            rebuildBottomShelf();
        });
    }

    private void updateMetaUi() {
        if (currentVideo == null) return;
        String partSuffix = "";
        if (currentVideo.pages.size() > 1 && activePartIndex < currentVideo.pages.size()) {
            VideoItem.PagePart pt = currentVideo.pages.get(activePartIndex);
            partSuffix = "  [P" + pt.page + " " + pt.partTitle + "]";
        }
        topTitleText.setText(currentVideo.title + partSuffix);
        String meta = (currentVideo.authorName.isEmpty() ? "" : ("UP主：" + currentVideo.authorName))
                + (currentVideo.viewCount > 0 ? ("  ·  " + VideoItem.formatCount(currentVideo.viewCount) + "播放") : "")
                + (currentVideo.danmakuCount > 0 ? ("  ·  " + VideoItem.formatCount(currentVideo.danmakuCount) + "弹幕") : "")
                + (currentVideo.bvid.isEmpty() ? "" : ("  ·  " + currentVideo.bvid));
        topMetaText.setText(meta);

        likeBtn.setText(currentVideo.liked ? ("已赞 " + VideoItem.formatCount(currentVideo.likeCount))
                : ("点赞 " + (currentVideo.likeCount > 0 ? VideoItem.formatCount(currentVideo.likeCount) : "")).trim());
        Ui.setOverlayActive(likeBtn, currentVideo.liked);

        coinBtn.setText(currentVideo.coinedCount > 0 ? ("已投币(" + currentVideo.coinedCount + ")") : "投币/三连");
        Ui.setOverlayActive(coinBtn, currentVideo.coinedCount > 0);

        favBtn.setText(currentVideo.favored ? "已收藏" : "收藏");
        Ui.setOverlayActive(favBtn, currentVideo.favored);

        boolean dmOn = App.get().store().danmakuOn();
        dmToggleBtn.setText(dmOn ? "弹幕: 开" : "弹幕: 关");
        Ui.icon(dmToggleBtn, dmOn ? IconView.DANMAKU_ON : IconView.DANMAKU_OFF,
                dmToggleBtn.getCurrentTextColor(), 16);
        Ui.setOverlayActive(dmToggleBtn, dmOn);

        boolean hasEps = currentVideo.pages.size() > 1 || !currentVideo.ugcEpisodes.isEmpty();
        episodeBtn.setVisibility(hasEps ? View.VISIBLE : View.GONE);
        if (currentVideo.pages.size() > 1) {
            episodeBtn.setText("分P (" + (activePartIndex + 1) + "/" + currentVideo.pages.size() + ")");
        } else if (!currentVideo.ugcEpisodes.isEmpty()) {
            episodeBtn.setText("合集 (" + currentVideo.ugcEpisodes.size() + ")");
        }

        commentBtn.setText(currentVideo.replyCount > 0
                ? ("评论 " + VideoItem.formatCount(currentVideo.replyCount)) : "评论");
        upSpaceBtn.setVisibility(currentVideo.authorMid > 0 ? View.VISIBLE : View.GONE);
        rebuildBottomShelf();
    }

    private void rebuildBottomShelf() {
        if (currentVideo == null) return;
        shelfRow.removeAllViews();
        if (currentVideo.pages.size() > 1) {
            shelfTitle.setText("分P选集 (" + currentVideo.pages.size() + ")");
            for (int i = 0; i < currentVideo.pages.size(); i++) {
                final int idx = i;
                VideoItem.PagePart pt = currentVideo.pages.get(i);
                TextView chip = Ui.overlayAction(this, "P" + pt.page + " " + pt.partTitle, -1, i == activePartIndex);
                chip.setOnClickListener(v -> { hideOsd(); switchPartCid(idx); });
                shelfRow.addView(chip, Ui.margin(-2, Ui.dp(this, 36), i == 0 ? 0 : Ui.dp(this, 8), 0, 0, 0));
            }
            shelfSection.setVisibility(View.VISIBLE);
            return;
        }
        List<VideoItem> list = !currentVideo.ugcEpisodes.isEmpty() ? currentVideo.ugcEpisodes : relatedList;
        if (list.isEmpty()) {
            shelfSection.setVisibility(View.GONE);
            return;
        }
        shelfTitle.setText(!currentVideo.ugcEpisodes.isEmpty()
                ? ("合集：" + currentVideo.seasonTitle) : "相关推荐（确认键直接连播）");
        int lim = Math.min(16, list.size());
        for (int i = 0; i < lim; i++) {
            final VideoItem item = list.get(i);
            boolean cur = !item.bvid.isEmpty() && item.bvid.equals(currentVideo.bvid);
            TextView chip = Ui.overlayAction(this, item.title, -1, cur);
            chip.setMaxWidth(Ui.dp(this, 240));
            chip.setOnClickListener(v -> {
                hideOsd();
                playlist.clear();
                playlist.addAll(list);
                startVideoAt(list.indexOf(item));
            });
            shelfRow.addView(chip, Ui.margin(-2, Ui.dp(this, 36), i == 0 ? 0 : Ui.dp(this, 8), 0, 0, 0));
        }
        shelfSection.setVisibility(View.VISIBLE);
    }

    private void tickWatchdog() {
        if (player == null || currentVideo == null) return;
        long pos = Math.max(0L, player.getCurrentPosition());
        long buf = Math.max(pos, player.getBufferedPosition());
        long dur = Math.max(0L, player.getDuration());

        seekLine.update(pos, buf, dur);
        timeLabel.setText(VideoItem.formatSeconds(pos / 1000L) + " / "
                + VideoItem.formatSeconds(dur > 0 ? dur / 1000L : currentVideo.durationSec));

        // 1. 弹幕双源守护：动态预取后续 6 分钟分片并强制保活弹幕 VSYNC 循环
        if (activeTimeline != null && activeCid > 0) {
            App.get().api().danmaku().ensureWindowLoaded(activeTimeline, pos,
                    dur > 0 ? dur : currentVideo.durationSec * 1000L,
                    (tl, count, summary) -> {
                        if (!isFinishing()) {
                            topDanmakuBadge.setText(App.get().store().danmakuOn() ? summary : "弹幕已关闭");
                            danmakuView.onTimelineDataGrew();
                        }
                    });
        }
        danmakuView.watchdogHeartbeat();

        // 2. 缓冲卡死检测（连续 9 秒处于 BUFFERING 且 0 字节增长则自动换备用 CDN 线路）
        if (player.getPlaybackState() == Player.STATE_BUFFERING && player.getPlayWhenReady()) {
            long curBytes = transferredBytes.get();
            if (curBytes - lastWatchdogBytes < 16384L) {
                stallTicks++;
                if (stallTicks >= 18) { // 9s
                    stallTicks = 0;
                    tryNextCandidate("当前 CDN 节点响应缓慢，已自动切换备用线路");
                }
            } else {
                stallTicks = 0;
                lastWatchdogBytes = curBytes;
            }
        } else {
            stallTicks = 0;
            lastWatchdogBytes = transferredBytes.get();
        }

        // 3. 每 15 秒自动保存本地续播点并回传 B 站云端观看历史
        long sec = pos / 1000L;
        if (sec > 3 && Math.abs(sec - lastHistoryReportSec) >= 15) {
            lastHistoryReportSec = sec;
            saveWatchProgress();
        }
    }

    private void saveWatchProgress() {
        if (player == null || currentVideo == null) return;
        long pos = Math.max(0L, player.getCurrentPosition());
        long dur = Math.max(0L, player.getDuration());
        if (pos < 2000L) return;
        PlaybackMemory.save(currentVideo.canonicalId(), activeCid, pos, dur);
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

    private void playNextInQueue(boolean manual) {
        if (currentVideo != null && currentVideo.pages.size() > 1
                && activePartIndex + 1 < currentVideo.pages.size()) {
            Ui.notice(root, "正在连播下一分P…");
            switchPartCid(activePartIndex + 1);
            return;
        }
        if (playlistIndex + 1 < playlist.size()) {
            Ui.notice(root, "正在播放下一集…");
            startVideoAt(playlistIndex + 1);
            return;
        }
        if (!relatedList.isEmpty()) {
            VideoItem nextRel = relatedList.get(0);
            playlist.add(nextRel);
            Ui.notice(root, "正在连播相关推荐：" + nextRel.title);
            startVideoAt(playlist.size() - 1);
            return;
        }
        if (manual) Ui.notice(root, "已经是最后一集了");
    }

    // ------------------------------------------------------------------ 互动与设置弹窗
    private void togglePlayPause() {
        if (player == null) return;
        boolean wantPlay = !player.isPlaying();
        player.setPlayWhenReady(wantPlay);
        pauseBadge.setVisibility(wantPlay ? View.GONE : View.VISIBLE);
    }

    private void stepSeek(long deltaMs) {
        if (player == null) return;
        long dur = player.getDuration();
        long cur = player.getCurrentPosition();
        long target = Math.max(0L, cur + deltaMs);
        if (dur > 0) target = Math.min(dur - 500L, target);
        player.seekTo(target);
        danmakuView.onPlayerSeek(target);
        seekLine.update(target, player.getBufferedPosition(), dur);
        Ui.notice(root, (deltaMs >= 0 ? "快进 ▸ " : "快退 ◂ ")
                + VideoItem.formatSeconds(target / 1000L)
                + (dur > 0 ? (" / " + VideoItem.formatSeconds(dur / 1000L)) : ""));
    }

    private void activateTempSpeedBoost() {
        if (!rightKeyDown || osdVisible || player == null || !player.isPlaying()) return;
        holdingFastForward = true;
        player.setPlaybackParameters(new PlaybackParameters(2.0f));
        Ui.fadeIn(speedBoostBadge, 120);
    }

    private void releaseTempSpeedBoost() {
        handler.removeCallbacks(holdRightBoostTask);
        if (holdingFastForward) {
            holdingFastForward = false;
            if (player != null) player.setPlaybackParameters(new PlaybackParameters(normalSpeed));
            Ui.fadeOut(speedBoostBadge, 140);
        }
    }

    private void toggleDanmakuQuick() {
        Store s = App.get().store();
        boolean next = !s.danmakuOn();
        s.setDanmakuOn(next);
        danmakuView.applySettings();
        updateMetaUi();
        topDanmakuBadge.setText(next && activeTimeline != null ? activeTimeline.statusSummary() : "弹幕已关闭");
        Ui.notice(root, next ? "弹幕已开启" : "弹幕已关闭");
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
                Ui.notice(root, "★ 一键三连成功！感谢对 UP 主的支持！");
            } else {
                Ui.notice(root, err != null ? err.getMessage() : "三连失败");
            }
        });
    }

    private void openCoinOrTripleDialog() {
        if (!ensureLogged()) return;
        String[] opts = {"★ 一键三连（点赞 + 投2币 + 收藏）", "投 1 枚硬币（并点赞）", "投 2 枚硬币（并点赞）"};
        TvDialog.choose(this, "支持 UP 主", null, opts, 0, coinBtn, pick -> {
            if (pick == 0) {
                doTripleCombo();
            } else {
                final int coins = pick;
                Async.run(() -> App.get().api().coinVideo(currentVideo.aid, coins, true), (ok, err) -> {
                    if (isFinishing()) return;
                    if (Boolean.TRUE.equals(ok)) {
                        currentVideo.coinedCount += coins;
                        currentVideo.liked = true;
                        updateMetaUi();
                        Ui.notice(root, "成功投出 " + coins + " 枚硬币！");
                    } else {
                        Ui.notice(root, err != null ? err.getMessage() : "投币失败");
                    }
                });
            }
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
            TvDialog.choose(this, "收藏到收藏夹", null, labels, 0, favBtn, pick -> {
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
        String hint = logged ? (vip ? "大会员超清画质已解锁" : "普通登录态最高 1080P，大会员解锁 1080P60 / 4K")
                : "当前为游客模式，扫码登录可解锁更高码率与 4K 超清画质";
        TvDialog.choose(this, "切换清晰度", hint, labels, curIdx, qualityBtn, pick -> {
            targetQn = qns.get(pick);
            App.get().store().setPreferredQualityQn(targetQn);
            saveWatchProgress();
            loadStreamAndDanmaku(++playGeneration, currentVideo, activeCid);
        });
    }

    private void openSpeedDialog() {
        int cur = 2;
        for (int i = 0; i < SPEED_VALUES.length; i++) {
            if (Math.abs(SPEED_VALUES[i] - normalSpeed) < 0.05f) cur = i;
        }
        TvDialog.choose(this, "播放倍速", "提示：播放中长按遥控器右键 → 可随时临时 2.0x 倍速快进",
                SPEED_LABELS, cur, speedBtn, pick -> {
                    normalSpeed = SPEED_VALUES[pick];
                    App.get().store().setSpeedIndex(pick);
                    if (player != null && !holdingFastForward) {
                        player.setPlaybackParameters(new PlaybackParameters(normalSpeed));
                    }
                    speedBtn.setText(normalSpeed + "x");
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
                "强制重新同步弹幕库\t立即补齐"
        };
        TvDialog.options(this, "弹幕设置 (" + summary + ")",
                "播放时按遥控器「上键 ↑」可一键快速开关弹幕", opts, -1, 0, dmSettingBtn, pick -> {
                    switch (pick) {
                        case 0:
                            s.setDanmakuOn(!s.danmakuOn());
                            applyDanmakuChange();
                            break;
                        case 1:
                            TvDialog.choose(this, "显示区域", null, BiliDanmakuView.AREA_LABELS, s.danmakuArea(), dmSettingBtn, p -> {
                                s.setDanmakuArea(p); applyDanmakuChange();
                            });
                            break;
                        case 2:
                            TvDialog.choose(this, "弹幕字号", null, BiliDanmakuView.SIZE_LABELS, s.danmakuSize(), dmSettingBtn, p -> {
                                s.setDanmakuSize(p); applyDanmakuChange();
                            });
                            break;
                        case 3:
                            TvDialog.choose(this, "不透明度", null, BiliDanmakuView.ALPHA_LABELS, s.danmakuAlpha(), dmSettingBtn, p -> {
                                s.setDanmakuAlpha(p); applyDanmakuChange();
                            });
                            break;
                        case 4:
                            TvDialog.choose(this, "滚动速度", null, BiliDanmakuView.SPEED_LABELS, s.danmakuSpeed(), dmSettingBtn, p -> {
                                s.setDanmakuSpeed(p); applyDanmakuChange();
                            });
                            break;
                        case 5:
                            TvDialog.choose(this, "智能屏蔽等级", null, BiliDanmakuView.SHIELD_LABELS, s.danmakuShieldLevel(), dmSettingBtn, p -> {
                                s.setDanmakuShieldLevel(p); applyDanmakuChange();
                            });
                            break;
                        case 6:
                            s.setDanmakuAllowTop(!s.danmakuAllowTop());
                            applyDanmakuChange();
                            break;
                        case 7:
                            s.setDanmakuAllowBottom(!s.danmakuAllowBottom());
                            applyDanmakuChange();
                            break;
                        case 8:
                            s.setDanmakuAllowColor(!s.danmakuAllowColor());
                            applyDanmakuChange();
                            break;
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
            topDanmakuBadge.setText(App.get().store().danmakuOn() ? activeTimeline.statusSummary() : "弹幕已关闭");
        }
    }

    private void openEpisodesDialog() {
        if (currentVideo == null) return;
        if (currentVideo.pages.size() > 1) {
            String[] labels = new String[currentVideo.pages.size()];
            for (int i = 0; i < currentVideo.pages.size(); i++) {
                VideoItem.PagePart pt = currentVideo.pages.get(i);
                labels[i] = "P" + pt.page + " · " + pt.partTitle + " (" + VideoItem.formatSeconds(pt.durationSec) + ")";
            }
            TvDialog.choose(this, "切换分P", null, labels, activePartIndex, episodeBtn, this::switchPartCid);
        } else if (!currentVideo.ugcEpisodes.isEmpty()) {
            final List<VideoItem> eps = currentVideo.ugcEpisodes;
            String[] labels = new String[eps.size()];
            int cur = 0;
            for (int i = 0; i < eps.size(); i++) {
                labels[i] = (i + 1) + ". " + eps.get(i).title;
                if (!eps.get(i).bvid.isEmpty() && eps.get(i).bvid.equals(currentVideo.bvid)) cur = i;
            }
            TvDialog.choose(this, currentVideo.seasonTitle, null, labels, cur, episodeBtn, pick -> {
                playlist.clear();
                playlist.addAll(eps);
                startVideoAt(pick);
            });
        }
    }

    private boolean ensureLogged() {
        if (App.get().api().loggedIn()) return true;
        Ui.notice(root, "请先用手机哔哩哔哩扫码登录");
        startActivity(new Intent(this, LoginActivity.class));
        return false;
    }

    // ------------------------------------------------------------------ OSD 显示与遥控器事件
    private void showInfoBannerBriefly() {
        showOsd(false);
    }

    private void showOsd(boolean focusControls) {
        osdVisible = true;
        danmakuView.setTopInsetPx(Ui.dp(this, 62));
        Ui.fadeIn(osdLayer, 150);
        if (focusControls) {
            playPauseBtn.post(playPauseBtn::requestFocus);
        }
        bumpOsdTimer();
    }

    private void hideOsd() {
        handler.removeCallbacks(hideOsdTask);
        if (!osdVisible) return;
        osdVisible = false;
        danmakuView.setTopInsetPx(0);
        Ui.fadeOut(osdLayer, 160);
    }

    private void bumpOsdTimer() {
        handler.removeCallbacks(hideOsdTask);
        handler.postDelayed(hideOsdTask, OSD_TIMEOUT_MS);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (commentDrawer != null && commentDrawer.isOpen()) {
            return super.dispatchKeyEvent(event);
        }
        int key = event.getKeyCode();
        int action = event.getAction();

        // 返回键：先收起 OSD 控制层，再退出播放器
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) backDown = true;
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                boolean fire = backDown && !event.isCanceled();
                backDown = false;
                if (fire) {
                    if (osdVisible) hideOsd();
                    else finish();
                }
                return true;
            }
            return true;
        }

        // 菜单键 / 设置键：直接唤起弹幕与清晰度快捷设置
        if (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_SETTINGS) {
            if (action == KeyEvent.ACTION_UP) openDanmakuSettingsDialog();
            return true;
        }

        // 媒体专用播放暂停键
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) togglePlayPause();
            return true;
        }

        // OSD 已展开时交给控制按钮焦点系统处理，并自动续期隐藏计时器
        if (osdVisible) {
            if (action == KeyEvent.ACTION_DOWN) bumpOsdTimer();
            return super.dispatchKeyEvent(event);
        }

        // ---------------- 以下为沉浸式全屏无遮罩状态下的遥控器手势 ----------------
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    rightKeyDown = true;
                    handler.postDelayed(holdRightBoostTask, 380L);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                boolean wasBoost = holdingFastForward;
                rightKeyDown = false;
                releaseTempSpeedBoost();
                if (!wasBoost) stepSeek(10_000L);
                return true;
            }
            return true;
        }

        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (action == KeyEvent.ACTION_DOWN) {
                stepSeek(event.getRepeatCount() > 2 ? -25_000L : -10_000L);
                return true;
            }
            return true;
        }

        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    okKeyDown = true;
                    okLongHandled = false;
                } else if (okKeyDown && !okLongHandled && event.getRepeatCount() >= 3) {
                    okLongHandled = true;
                    if (App.get().api().loggedIn()) doTripleCombo();
                    else openDanmakuSettingsDialog();
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                boolean tap = okKeyDown && !okLongHandled && !event.isCanceled();
                okKeyDown = false;
                okLongHandled = false;
                if (tap) togglePlayPause();
                return true;
            }
            return true;
        }

        if (action == KeyEvent.ACTION_DOWN && key == KeyEvent.KEYCODE_DPAD_UP) {
            toggleDanmakuQuick();
            return true;
        }

        if (action == KeyEvent.ACTION_DOWN && key == KeyEvent.KEYCODE_DPAD_DOWN) {
            showOsd(true);
            return true;
        }

        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseTempSpeedBoost();
        saveWatchProgress();
        if (player != null) player.setPlayWhenReady(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && pauseBadge.getVisibility() != View.VISIBLE) {
            player.setPlayWhenReady(true);
        }
        danmakuView.applySettings();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        saveWatchProgress();
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

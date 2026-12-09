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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import tv.bilibili.lite.model.DanmakuElem;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.BiliLiveDanmakuClient;
import tv.bilibili.lite.ui.BiliDanmakuView;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.ShareDialog;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Diag;
import tv.bilibili.lite.util.Store;
import tv.bilibili.lite.util.Theme;
import tv.bilibili.lite.util.VideoCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * B 站大屏全屏直播播放器：
 * - 支持 HLS (fMP4 / TS) 与 HTTP-FLV 多协议多 CDN 自动容灾切换；
 * - 接入 BiliLiveDanmakuClient (WSS Zlib 实时长连接 + HTTP 历史弹幕兜底)；
 * - 支持电视遥控器 ↑ / ↓ 上下键像换电视频道一样秒切直播间。
 */
public final class LivePlayerActivity extends Activity {
    private static List<LiveRoom> handoffRooms;
    private static int handoffIndex;

    private FrameLayout root;
    private FrameLayout surfaceContainer;
    private SurfaceView surfaceView;
    private BiliDanmakuView danmakuView;
    private ProgressBar spinner;

    private FrameLayout osdLayer;
    private TextView roomTitleText;
    private TextView streamerMetaText;
    private TextView lineBadge;

    private TextView dmToggleBtn;
    private TextView lineSwitchBtn;
    private TextView qualityBtn;
    private TextView upSpaceBtn;
    private TextView shareBtn;

    private ExoPlayer player;
    private BiliLiveDanmakuClient liveDmClient;
    private final List<LiveRoom> rooms = new ArrayList<>();
    private int roomIdx = 0;
    private LiveRoom currentRoom;
    private int lineIdx = 0;
    private int targetQn = 10000;
    private int roomGen;
    private boolean osdVisible;
    private boolean backDown;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideOsdTask = this::hideOsd;
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            danmakuView.watchdogHeartbeat();
            handler.postDelayed(this, 600L);
        }
    };

    public static void openSingle(Context c, LiveRoom room) {
        if (room == null) return;
        openList(c, Collections.singletonList(room), 0);
    }

    public static void openList(Context c, List<LiveRoom> list, int index) {
        if (list == null || list.isEmpty()) return;
        handoffRooms = new ArrayList<>(list);
        handoffIndex = Math.max(0, Math.min(list.size() - 1, index));
        c.startActivity(new Intent(c, LivePlayerActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Theme.applyWindow(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));

        if (handoffRooms != null && !handoffRooms.isEmpty()) {
            rooms.addAll(handoffRooms);
            roomIdx = handoffIndex;
            handoffRooms = null;
        }
        if (rooms.isEmpty()) {
            finish();
            return;
        }

        buildUi();
        initPlayer();
        openRoomAt(roomIdx);
        handler.postDelayed(watchdog, 600L);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceContainer = new FrameLayout(this);
        surfaceView = new SurfaceView(this);
        surfaceContainer.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(surfaceContainer, new FrameLayout.LayoutParams(-1, -1));

        danmakuView = new BiliDanmakuView(this);
        danmakuView.setLiveMode(true);
        root.addView(danmakuView, new FrameLayout.LayoutParams(-1, -1));

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.BILI_PINK));
        root.addView(spinner, new FrameLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42), Gravity.CENTER));

        osdLayer = new FrameLayout(this);
        osdLayer.setVisibility(View.GONE);

        LinearLayout topBox = Ui.column(this);
        topBox.setBackground(Ui.scrimTop());
        Ui.padding(topBox, 38, 22, 38, 26);

        LinearLayout titleRow = Ui.row(this);
        roomTitleText = Ui.bold(this, "", 19.5f, Ui.VIDEO_TEXT);
        titleRow.addView(roomTitleText, Ui.lp(0, -2, 1f));
        lineBadge = Ui.text(this, "原画", 12f, 0xFF18060D, true);
        lineBadge.setBackground(Ui.pill(this, Ui.BILI_PINK));
        Ui.padding(lineBadge, 10, 3, 10, 3);
        titleRow.addView(lineBadge);
        topBox.addView(titleRow);

        streamerMetaText = Ui.text(this, "", 12.5f, 0xCCD5DCE6, false);
        topBox.addView(streamerMetaText, Ui.margin(-1, -2, 0, Ui.dp(this, 6), 0, 0));
        osdLayer.addView(topBox, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout bottomBox = Ui.row(this);
        bottomBox.setBackground(Ui.scrimBottom());
        Ui.padding(bottomBox, 38, 28, 38, 24);

        dmToggleBtn = Ui.overlayAction(this, "弹幕: 开", IconView.DANMAKU_ON, App.get().store().danmakuOn());
        dmToggleBtn.setOnClickListener(v -> {
            Store s = App.get().store();
            boolean next = !s.danmakuOn();
            s.setDanmakuOn(next);
            danmakuView.applySettings();
            dmToggleBtn.setText(next ? "弹幕: 开" : "弹幕: 关");
            Ui.setOverlayActive(dmToggleBtn, next);
            bumpOsd();
        });
        bottomBox.addView(dmToggleBtn, Ui.lp(-2, Ui.dp(this, 40)));

        qualityBtn = Ui.overlayAction(this, "清晰度", IconView.QUALITY, false);
        qualityBtn.setOnClickListener(v -> openQualityPicker());
        bottomBox.addView(qualityBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        lineSwitchBtn = Ui.overlayAction(this, "切换线路 (HLS/FLV)", IconView.REFRESH, false);
        lineSwitchBtn.setOnClickListener(v -> openLinePicker());
        bottomBox.addView(lineSwitchBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        upSpaceBtn = Ui.overlayAction(this, "主播空间", IconView.USER, false);
        upSpaceBtn.setOnClickListener(v -> {
            if (currentRoom != null && currentRoom.uid > 0) {
                UpSpaceActivity.open(this, currentRoom.uid, currentRoom.uname, currentRoom.face);
            }
        });
        bottomBox.addView(upSpaceBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        shareBtn = Ui.overlayAction(this, "扫码分享", IconView.SHARE, false);
        shareBtn.setOnClickListener(v -> {
            if (currentRoom == null) return;
            String url = "https://live.bilibili.com/" + currentRoom.roomId;
            ShareDialog.show(this, currentRoom.uname + " 的直播间：" + currentRoom.title, url, url);
        });
        bottomBox.addView(shareBtn, Ui.margin(-2, Ui.dp(this, 40), Ui.dp(this, 10), 0, 0, 0));

        osdLayer.addView(bottomBox, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        root.addView(osdLayer, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void initPlayer() {
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this).setEnableDecoderFallback(true);
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(6000, 18000, 1000, 2200)
                .build();
        player = new ExoPlayer.Builder(this, rf).setLoadControl(lc).build();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        player.setVideoSurfaceView(surfaceView);
        player.addListener(new Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                spinner.setVisibility(View.GONE);
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                spinner.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onVideoSizeChanged(VideoSize vs) {
                if (vs.width <= 0 || vs.height <= 0 || surfaceContainer.getWidth() <= 0) return;
                int sw = surfaceContainer.getWidth(), sh = surfaceContainer.getHeight();
                float va = (vs.width * (vs.pixelWidthHeightRatio > 0 ? vs.pixelWidthHeightRatio : 1f)) / vs.height;
                float sa = (float) sw / sh;
                int w = va > sa ? sw : Math.round(sh * va);
                int h = va > sa ? Math.round(sw / va) : sh;
                surfaceView.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Diag.w("live", "Live line error idx=" + lineIdx + " " + error.getErrorCodeName());
                if (currentRoom != null && lineIdx + 1 < currentRoom.lines.size()) {
                    lineIdx++;
                    Ui.notice(root, "直播线路波动，自动切换至 " + currentRoom.lines.get(lineIdx).label());
                    playCurrentLine();
                } else {
                    spinner.setVisibility(View.GONE);
                    Ui.notice(root, "当前直播流不可用，请按 ↓ 切换下一频道或手动换线");
                }
            }
        });
    }

    private void openRoomAt(int idx) {
        if (idx < 0 || idx >= rooms.size()) return;
        roomIdx = idx;
        currentRoom = rooms.get(idx);
        final int gen = ++roomGen;

        stopLiveDanmaku();
        danmakuView.clearScreenItems();
        player.stop();
        spinner.setVisibility(View.VISIBLE);

        roomTitleText.setText(currentRoom.title);
        updateStreamerMeta(currentRoom.online);
        showOsd(false);

        Async.run(() -> App.get().api().resolveLivePlayInfo(currentRoom, targetQn), (resolved, err) -> {
            if (isFinishing() || gen != roomGen) return;
            if (resolved == null || resolved.liveStatus != 1 || resolved.lines.isEmpty()) {
                spinner.setVisibility(View.GONE);
                Ui.notice(root, resolved != null && resolved.liveStatus != 1 ? "主播当前未开播" : "直播源获取失败");
                return;
            }
            lineIdx = 0;
            playCurrentLine();
            startLiveDanmaku(resolved.roomId);
        });
    }

    private void updateStreamerMeta(long pop) {
        if (currentRoom == null) return;
        String hint = rooms.size() > 1 ? "  ·  按遥控器 ↑ / ↓ 可直接换台" : "";
        streamerMetaText.setText("主播：" + currentRoom.uname
                + "  ·  分区：" + currentRoom.areaBadge()
                + "  ·  房间号 " + currentRoom.roomId
                + (pop > 0 ? ("  ·  人气 " + VideoItem.formatCount(pop)) : "")
                + hint);
    }

    private void playCurrentLine() {
        if (currentRoom == null || lineIdx < 0 || lineIdx >= currentRoom.lines.size()) return;
        LiveRoom.StreamLine line = currentRoom.lines.get(lineIdx);
        lineBadge.setText(line.label());
        qualityBtn.setText(line.qualityDesc);

        DataSource.Factory ds = VideoCache.httpFactory("https://live.bilibili.com/" + currentRoom.roomId, null);
        MediaItem item = MediaItem.fromUri(line.url);
        MediaSource src = line.isHls()
                ? new HlsMediaSource.Factory(ds).createMediaSource(item)
                : new ProgressiveMediaSource.Factory(ds).createMediaSource(item);
        player.setMediaSource(src);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void startLiveDanmaku(long realRoomId) {
        stopLiveDanmaku();
        liveDmClient = new BiliLiveDanmakuClient(
                realRoomId,
                App.get().api().selfUid(),
                App.get().api().cookies(),
                App.get().api().wbi(),
                new BiliLiveDanmakuClient.Listener() {
                    @Override
                    public void onDanmaku(DanmakuElem elem, String senderName) {
                        Async.ui(() -> {
                            if (!isFinishing()) danmakuView.enqueueLive(elem);
                        });
                    }

                    @Override
                    public void onPopularity(long popularity) {
                        Async.ui(() -> {
                            if (!isFinishing()) updateStreamerMeta(popularity);
                        });
                    }
                });
        liveDmClient.start();
    }

    private void stopLiveDanmaku() {
        if (liveDmClient != null) {
            liveDmClient.stop();
            liveDmClient = null;
        }
    }

    private void openQualityPicker() {
        if (currentRoom == null || currentRoom.acceptQns.isEmpty()) return;
        final List<Integer> qns = currentRoom.acceptQns;
        String[] labels = new String[qns.size()];
        int sel = 0;
        for (int i = 0; i < qns.size(); i++) {
            labels[i] = LiveRoom.qnName(qns.get(i));
            if (qns.get(i) == targetQn) sel = i;
        }
        TvDialog.choose(this, "直播清晰度", null, labels, sel, qualityBtn, pick -> {
            targetQn = qns.get(pick);
            openRoomAt(roomIdx);
        });
    }

    private void openLinePicker() {
        if (currentRoom == null || currentRoom.lines.isEmpty()) return;
        String[] labels = new String[currentRoom.lines.size()];
        for (int i = 0; i < currentRoom.lines.size(); i++) {
            labels[i] = "线路 " + (i + 1) + " · " + currentRoom.lines.get(i).label();
        }
        TvDialog.choose(this, "切换直播协议与 CDN 线路", "HLS 兼容性最佳，FLV 延迟更低",
                labels, lineIdx, lineSwitchBtn, pick -> {
                    lineIdx = pick;
                    playCurrentLine();
                });
    }

    private void showOsd(boolean focusButtons) {
        osdVisible = true;
        danmakuView.setTopInsetPx(Ui.dp(this, 60));
        Ui.fadeIn(osdLayer, 150);
        if (focusButtons) dmToggleBtn.post(dmToggleBtn::requestFocus);
        bumpOsd();
    }

    private void hideOsd() {
        handler.removeCallbacks(hideOsdTask);
        if (!osdVisible) return;
        osdVisible = false;
        danmakuView.setTopInsetPx(0);
        Ui.fadeOut(osdLayer, 160);
    }

    private void bumpOsd() {
        handler.removeCallbacks(hideOsdTask);
        handler.postDelayed(hideOsdTask, 4800L);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        int action = event.getAction();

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

        if (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_SETTINGS) {
            if (action == KeyEvent.ACTION_UP) showOsd(true);
            return true;
        }

        if (osdVisible) {
            if (action == KeyEvent.ACTION_DOWN) bumpOsd();
            return super.dispatchKeyEvent(event);
        }

        if (action == KeyEvent.ACTION_DOWN) {
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                showOsd(true);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP && rooms.size() > 1) {
                int prev = (roomIdx - 1 + rooms.size()) % rooms.size();
                Ui.notice(root, "上一频道：" + rooms.get(prev).uname);
                openRoomAt(prev);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && rooms.size() > 1) {
                int next = (roomIdx + 1) % rooms.size();
                Ui.notice(root, "下一频道：" + rooms.get(next).uname);
                openRoomAt(next);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null) player.setPlayWhenReady(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null) player.setPlayWhenReady(true);
        danmakuView.applySettings();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        stopLiveDanmaku();
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

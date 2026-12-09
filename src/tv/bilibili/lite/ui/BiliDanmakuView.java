package tv.bilibili.lite.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

import tv.bilibili.lite.App;
import tv.bilibili.lite.model.DanmakuElem;
import tv.bilibili.lite.net.DanmakuRepository;
import tv.bilibili.lite.util.Store;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * 60fps 硬件加速 VSYNC 时钟驱动弹幕渲染引擎（专为电视大屏与 B 站高密度弹幕设计）：
 * - 修复传统定时器丢帧与 add() 重置帧时间导致既有弹幕卡死的缺陷；
 * - 直接绑定播放器毫秒时钟（Clock），每帧精确推进时间轴游标，Seek 快进/回退自动二分重定位；
 * - 内置 64 容量高能突发缓冲队列（TTL 950ms），避免名场面合唱弹幕在轨道瞬满时被永久丢弃；
 * - 完整支持滚动弹幕（运动学追尾防重叠）、顶部固定弹幕（mode=5）、底部固定弹幕（mode=4）与 24 位真彩自适应反差描边。
 */
public final class BiliDanmakuView extends View {
    public interface Clock {
        long positionMs();
        boolean isPlaying();
        float playbackSpeed();
    }

    public static final float[] AREA_RATIOS = {0.25f, 0.50f, 0.75f, 0.92f};
    public static final String[] AREA_LABELS = {"1/4 屏", "半屏", "3/4 屏", "满屏"};

    public static final int[] FONT_SIZES_DP = {16, 20, 24, 29};
    public static final String[] SIZE_LABELS = {"小", "标准", "大", "超大"};

    public static final int[] ALPHAS = {35, 60, 85, 100};
    public static final String[] ALPHA_LABELS = {"35%", "60%", "85%", "100%"};

    public static final float[] SPEEDS = {0.72f, 1.0f, 1.35f};
    public static final String[] SPEED_LABELS = {"慢", "标准", "快"};

    public static final String[] SHIELD_LABELS = {"全开 (不过滤)", "标准智能屏蔽", "精选防刷屏"};

    private static final long PINNED_DURATION_MS = 4000L;
    private static final long OVERFLOW_TTL_MS = 950L;
    private static final int MAX_OVERFLOW_QUEUE = 64;

    private static final class ActiveItem {
        String text;
        int mode; // 1=scroll, 4=bottom, 5=top
        float x;
        float width;
        float speedPxPerMs;
        int lane;
        long remainMs;
        int fillColor;
        int strokeColor;
        boolean mine;
    }

    private static final class QueuedElem {
        DanmakuElem elem;
        long queuedAtMs;
    }

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mineBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final List<ActiveItem> activeScroll = new ArrayList<>(128);
    private final List<ActiveItem> activePinned = new ArrayList<>(24);
    private final ArrayDeque<ActiveItem> itemPool = new ArrayDeque<>(160);
    private final ArrayDeque<QueuedElem> overflowQueue = new ArrayDeque<>(MAX_OVERFLOW_QUEUE);
    private final Set<Long> emittedIds = new HashSet<>(512);
    private final ArrayDeque<String> recentLongTexts = new ArrayDeque<>(20);

    private ActiveItem[] scrollLaneTails = new ActiveItem[24];
    private ActiveItem[] topSlots = new ActiveItem[10];
    private ActiveItem[] bottomSlots = new ActiveItem[10];

    private Clock clock;
    private DanmakuRepository.Timeline timeline;
    private int timelineVersionSeen = -1;
    private int cursorIndex = 0;
    private long lastMediaPosMs = -1L;
    private long lastFrameNs = 0L;

    private float lineHeightPx;
    private int topInsetPx;
    private boolean liveMode;

    // Cached preferences
    private boolean prefEnabled = true;
    private float prefAreaRatio = 0.5f;
    private float prefSpeedMul = 1.0f;
    private int prefShieldMinWeight = 0;
    private boolean prefAllowTop = true;
    private boolean prefAllowBottom = true;
    private boolean prefAllowColor = true;

    public BiliDanmakuView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);

        fillPaint.setFakeBoldText(true);
        strokePaint.setFakeBoldText(true);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        mineBoxPaint.setStyle(Paint.Style.STROKE);
        mineBoxPaint.setStrokeWidth(Ui.dp(context, 1.5f));
        mineBoxPaint.setColor(Ui.BILI_PINK);

        applySettings();
    }

    public void setClock(Clock clock) {
        this.clock = clock;
        kickLoop();
    }

    public void setLiveMode(boolean liveMode) {
        this.liveMode = liveMode;
        kickLoop();
    }

    public void setTopInsetPx(int insetPx) {
        this.topInsetPx = Math.max(0, insetPx);
    }

    public void bindTimeline(DanmakuRepository.Timeline tl, long currentPosMs) {
        this.timeline = tl;
        this.timelineVersionSeen = tl == null ? -1 : tl.version();
        repositionCursor(currentPosMs, true);
        kickLoop();
    }

    public void onTimelineDataGrew() {
        if (timeline == null) return;
        long pos = clock != null ? clock.positionMs() : Math.max(0L, lastMediaPosMs);
        timelineVersionSeen = timeline.version();
        List<DanmakuElem> list = timeline.snapshot();
        // Reposition cursor without clearing already flying danmaku on screen; emittedIds prevents duplicate emission!
        cursorIndex = DanmakuRepository.Timeline.lowerBound(list, Math.max(0L, pos - 250L));
        kickLoop();
    }

    public void onPlayerSeek(long targetPosMs) {
        repositionCursor(targetPosMs, true);
        kickLoop();
    }

    private void repositionCursor(long posMs, boolean clearScreen) {
        if (clearScreen) {
            clearScreenItems();
            emittedIds.clear();
            recentLongTexts.clear();
        }
        overflowQueue.clear();
        lastMediaPosMs = posMs;
        if (timeline != null) {
            List<DanmakuElem> list = timeline.snapshot();
            // Include a small 600ms lookback on initial start so t=0 opening danmaku appear immediately
            long seekFrom = posMs <= 1200L ? 0L : Math.max(0L, posMs - 200L);
            cursorIndex = DanmakuRepository.Timeline.lowerBound(list, seekFrom);
            timelineVersionSeen = timeline.version();
        } else {
            cursorIndex = 0;
        }
    }

    public void applySettings() {
        Store s = App.get() != null ? App.get().store() : null;
        if (s != null) {
            prefEnabled = s.danmakuOn();
            prefAreaRatio = AREA_RATIOS[clamp(s.danmakuArea(), AREA_RATIOS.length)];
            int fontDp = FONT_SIZES_DP[clamp(s.danmakuSize(), FONT_SIZES_DP.length)];
            int alpha = ALPHAS[clamp(s.danmakuAlpha(), ALPHAS.length)];
            prefSpeedMul = SPEEDS[clamp(s.danmakuSpeed(), SPEEDS.length)];
            int shield = s.danmakuShieldLevel();
            prefShieldMinWeight = shield == 2 ? 6 : (shield == 1 ? 3 : 0);
            prefAllowTop = s.danmakuAllowTop();
            prefAllowBottom = s.danmakuAllowBottom();
            prefAllowColor = s.danmakuAllowColor();

            float textPx = Ui.dp(getContext(), fontDp);
            fillPaint.setTextSize(textPx);
            strokePaint.setTextSize(textPx);
            strokePaint.setStrokeWidth(Math.max(2.4f, textPx / 8.2f));
            lineHeightPx = textPx * 1.44f;
            setAlpha(alpha / 100f);
        } else {
            float textPx = Ui.dp(getContext(), 20);
            fillPaint.setTextSize(textPx);
            strokePaint.setTextSize(textPx);
            strokePaint.setStrokeWidth(2.6f);
            lineHeightPx = textPx * 1.44f;
        }
        setVisibility(prefEnabled ? VISIBLE : GONE);
        if (!prefEnabled) {
            clearScreenItems();
            overflowQueue.clear();
        } else {
            kickLoop();
        }
    }

    /** 500ms 守护心跳调用：确保任何窗口尺寸变化或焦点遮罩切换后弹幕渲染循环永不意外停摆。 */
    public void watchdogHeartbeat() {
        if (!prefEnabled || getVisibility() != VISIBLE) return;
        if (timeline != null && timeline.version() != timelineVersionSeen) {
            onTimelineDataGrew();
        }
        boolean playing = liveMode || (clock != null && clock.isPlaying());
        if (playing || !activeScroll.isEmpty() || !activePinned.isEmpty()) {
            postInvalidateOnAnimation();
        }
    }

    public void enqueueLive(DanmakuElem elem) {
        if (!prefEnabled || elem == null || elem.content == null || elem.content.isEmpty()) return;
        if (getWidth() <= 0 || getHeight() <= 0) {
            enqueueOverflow(elem);
            kickLoop();
            return;
        }
        if (!trySpawn(elem)) {
            enqueueOverflow(elem);
        }
        // IMPORTANT: Do NOT reset lastFrameNs = 0 here (doing so would freeze flying danmaku)!
        postInvalidateOnAnimation();
    }

    public int activeCount() {
        return activeScroll.size() + activePinned.size();
    }

    public void clearScreenItems() {
        for (ActiveItem it : activeScroll) recycle(it);
        for (ActiveItem it : activePinned) recycle(it);
        activeScroll.clear();
        activePinned.clear();
        clearLaneRefs();
        lastFrameNs = 0L;
        invalidate();
    }

    private void clearLaneRefs() {
        for (int i = 0; i < scrollLaneTails.length; i++) scrollLaneTails[i] = null;
        for (int i = 0; i < topSlots.length; i++) topSlots[i] = null;
        for (int i = 0; i < bottomSlots.length; i++) bottomSlots[i] = null;
    }

    private void kickLoop() {
        if (prefEnabled && getVisibility() == VISIBLE) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && prefEnabled) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!prefEnabled || getVisibility() != VISIBLE) {
            lastFrameNs = 0L;
            return;
        }
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) {
            postInvalidateOnAnimation();
            return;
        }

        final boolean playing = liveMode || (clock != null && clock.isPlaying());
        final float playSpeed = (!liveMode && clock != null) ? Math.max(0.5f, Math.min(2.5f, clock.playbackSpeed())) : 1f;
        long nowNs = SystemClock.elapsedRealtimeNanos();
        float dtMs = 0f;
        if (lastFrameNs != 0L && playing) {
            dtMs = Math.min(50f, Math.max(0f, (nowNs - lastFrameNs) / 1_000_000f));
        }
        lastFrameNs = nowNs;

        // 1. Advance active scrolling & pinned danmaku BEFORE spawning new ones so cleared tails open up
        if (dtMs > 0f) {
            float scaledDt = dtMs * (0.75f + 0.25f * playSpeed);
            for (Iterator<ActiveItem> it = activeScroll.iterator(); it.hasNext(); ) {
                ActiveItem item = it.next();
                item.x -= item.speedPxPerMs * scaledDt;
                if (item.x + item.width < -Ui.dp(getContext(), 12)) {
                    if (item.lane >= 0 && item.lane < scrollLaneTails.length && scrollLaneTails[item.lane] == item) {
                        scrollLaneTails[item.lane] = null;
                    }
                    it.remove();
                    recycle(item);
                }
            }
            long stepMs = Math.round(scaledDt);
            for (Iterator<ActiveItem> it = activePinned.iterator(); it.hasNext(); ) {
                ActiveItem item = it.next();
                item.remainMs -= stepMs;
                if (item.remainMs <= 0) {
                    if (item.mode == 5 && item.lane >= 0 && item.lane < topSlots.length && topSlots[item.lane] == item) {
                        topSlots[item.lane] = null;
                    } else if (item.mode == 4 && item.lane >= 0 && item.lane < bottomSlots.length && bottomSlots[item.lane] == item) {
                        bottomSlots[item.lane] = null;
                    }
                    it.remove();
                    recycle(item);
                }
            }
        }

        // 2. Drain pending burst overflow queue first if lanes opened
        drainOverflowQueue();

        // 3. Pump timeline danmaku synced to ExoPlayer positionMs
        if (!liveMode && clock != null && timeline != null) {
            if (timeline.version() != timelineVersionSeen) {
                onTimelineDataGrew();
            }
            long posMs = clock.positionMs();
            if (lastMediaPosMs >= 0L && Math.abs(posMs - lastMediaPosMs) > 2400L) {
                // Automatic seek detection (backward or forward jump)
                repositionCursor(posMs, true);
            } else {
                lastMediaPosMs = posMs;
            }
            if (playing) {
                List<DanmakuElem> list = timeline.snapshot();
                int n = list.size();
                long windowEnd = posMs + 40L;
                int spawnedThisFrame = 0;
                while (cursorIndex < n) {
                    DanmakuElem e = list.get(cursorIndex);
                    if (e.progressMs > windowEnd) break;
                    cursorIndex++;
                    // Skip stale items far behind playhead (e.g. > 2.2s behind)
                    if (e.progressMs < posMs - 2200L) continue;
                    if (!passesFilter(e)) continue;
                    long emitKey = e.id != 0L
                            ? e.id
                            : (((long) e.progressMs << 24) ^ (e.content.hashCode() & 0xFFFFFFL));
                    if (!emittedIds.add(emitKey)) continue;
                    if (!e.mine && e.content.length() >= 8 && recentLongTexts.contains(e.content)) {
                        continue;
                    }
                    if (e.content.length() >= 8) {
                        if (recentLongTexts.size() >= 18) recentLongTexts.pollFirst();
                        recentLongTexts.addLast(e.content);
                    }
                    if (spawnedThisFrame < 8 && trySpawn(e)) {
                        spawnedThisFrame++;
                    } else {
                        enqueueOverflow(e);
                    }
                }
            }
        }

        // 4. Render all active items with crisp stroke + fill
        float lh = lineHeightPx > 0 ? lineHeightPx : Ui.dp(getContext(), 28);
        float topBase = topInsetPx + Ui.dp(getContext(), 8);
        Paint.FontMetrics fm = fillPaint.getFontMetrics();
        float baselineOffset = (lh - (fm.descent - fm.ascent)) / 2f - fm.ascent;

        for (int i = 0, sz = activeScroll.size(); i < sz; i++) {
            ActiveItem item = activeScroll.get(i);
            float y = topBase + item.lane * lh + baselineOffset;
            drawStyledText(canvas, item, item.x, y, lh);
        }

        float bottomBase = h - Ui.dp(getContext(), 18);
        for (int i = 0, sz = activePinned.size(); i < sz; i++) {
            ActiveItem item = activePinned.get(i);
            float cx = (w - item.width) / 2f;
            float y;
            if (item.mode == 5) {
                y = topBase + item.lane * lh + baselineOffset;
            } else {
                y = bottomBase - (item.lane + 1) * lh + baselineOffset;
            }
            drawStyledText(canvas, item, cx, y, lh);
        }

        // Keep VSYNC loop alive whenever playing or items remain visible
        if (playing || !activeScroll.isEmpty() || !activePinned.isEmpty()) {
            postInvalidateOnAnimation();
        } else {
            lastFrameNs = 0L;
        }
    }

    private void drawStyledText(Canvas canvas, ActiveItem item, float x, float baselineY, float lh) {
        strokePaint.setColor(item.strokeColor);
        canvas.drawText(item.text, x, baselineY, strokePaint);
        fillPaint.setColor(item.fillColor);
        canvas.drawText(item.text, x, baselineY, fillPaint);
        if (item.mine) {
            float pad = Ui.dp(getContext(), 4);
            canvas.drawRoundRect(x - pad, baselineY - lh * 0.78f,
                    x + item.width + pad, baselineY + lh * 0.22f,
                    pad, pad, mineBoxPaint);
        }
    }

    private boolean passesFilter(DanmakuElem e) {
        if (e == null || e.content == null || e.content.isEmpty()) return false;
        if (e.mine) return true;
        if (prefShieldMinWeight > 0 && e.weight > 0 && e.weight < prefShieldMinWeight) return false;
        if (e.isTop() && !prefAllowTop) return false;
        if (e.isBottom() && !prefAllowBottom) return false;
        return true;
    }

    private void enqueueOverflow(DanmakuElem e) {
        if (overflowQueue.size() >= MAX_OVERFLOW_QUEUE) {
            overflowQueue.pollFirst();
        }
        QueuedElem q = new QueuedElem();
        q.elem = e;
        q.queuedAtMs = SystemClock.uptimeMillis();
        overflowQueue.addLast(q);
    }

    private void drainOverflowQueue() {
        if (overflowQueue.isEmpty()) return;
        long now = SystemClock.uptimeMillis();
        int attempts = Math.min(6, overflowQueue.size());
        for (int i = 0; i < attempts && !overflowQueue.isEmpty(); i++) {
            QueuedElem head = overflowQueue.peekFirst();
            if (head == null) break;
            if (now - head.queuedAtMs > OVERFLOW_TTL_MS) {
                overflowQueue.pollFirst();
                continue;
            }
            if (trySpawn(head.elem)) {
                overflowQueue.pollFirst();
            } else {
                break;
            }
        }
    }

    private boolean hasScrollConflictWithTop(int lane, int screenW, float topTextW) {
        float cx = (screenW - topTextW) / 2f;
        float safeLeft = cx - Ui.dp(getContext(), 24);
        for (int i = 0, sz = activeScroll.size(); i < sz; i++) {
            ActiveItem it = activeScroll.get(i);
            // Any scrolling item on this lane whose right edge hasn't already cleared safeLeft will cross the centered top text
            if (it.lane == lane && (it.x + it.width) > safeLeft) {
                return true;
            }
        }
        return false;
    }

    private boolean trySpawn(DanmakuElem e) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return false;
        float lh = lineHeightPx > 0 ? lineHeightPx : Ui.dp(getContext(), 28);
        int usableH = Math.max((int) lh, h - topInsetPx - Ui.dp(getContext(), 16));
        int maxLanes = Math.max(2, Math.min(22, (int) (usableH * prefAreaRatio / lh)));
        float textWidth = fillPaint.measureText(e.content);

        if (e.isTop() || e.isBottom()) {
            int maxPinned = e.isTop()
                    ? Math.max(1, Math.min(Math.max(1, maxLanes - 1), 6))
                    : Math.max(1, Math.min(6, (int) (usableH * Math.min(0.42f, prefAreaRatio) / lh)));
            ActiveItem[] slots = e.isTop() ? ensureCap(topSlots, maxPinned) : ensureCap(bottomSlots, maxPinned);
            if (e.isTop()) topSlots = slots; else bottomSlots = slots;
            int chosen = -1;
            for (int lane = 0; lane < maxPinned; lane++) {
                if (slots[lane] == null || slots[lane].remainMs <= 0) {
                    if (!e.isTop() || !hasScrollConflictWithTop(lane, w, textWidth)) {
                        chosen = lane;
                        break;
                    }
                }
            }
            if (chosen < 0) return false; // Hold in overflowQueue until a conflict-free lane opens!
            ActiveItem item = obtainItem(e, textWidth);
            item.mode = e.isTop() ? 5 : 4;
            item.lane = chosen;
            item.remainMs = PINNED_DURATION_MS;
            slots[chosen] = item;
            activePinned.add(item);
            return true;
        }

        // Scrolling danmaku (mode 1..3) with kinematic anti-overlap check & top-pinned lane reservation
        scrollLaneTails = ensureCap(scrollLaneTails, maxLanes);
        float baseDurationMs = 8200f / prefSpeedMul;
        float newSpeed = (w + textWidth) / baseDurationMs;
        float gapPx = Ui.dp(getContext(), 28);

        int chosenLane = -1;
        for (int lane = 0; lane < maxLanes; lane++) {
            if (lane < topSlots.length && topSlots[lane] != null && topSlots[lane].remainMs > 0) {
                continue; // Reserve lane while top-pinned danmaku is displayed so texts don't collide
            }
            ActiveItem tail = scrollLaneTails[lane];
            if (tail == null || tail.x + tail.width < -10f) {
                chosenLane = lane;
                break;
            }
            float tailRight = tail.x + tail.width + gapPx;
            if (tailRight > w) continue; // Condition A: previous tail hasn't cleared right edge
            // Condition B: ensure new faster danmaku won't catch up to tail before tail exits left edge
            if (newSpeed > tail.speedPxPerMs && tail.speedPxPerMs > 0.001f) {
                float tailTimeToExit = tailRight / tail.speedPxPerMs;
                float newPosWhenTailExits = w - newSpeed * tailTimeToExit;
                if (newPosWhenTailExits < 0f) continue;
            }
            chosenLane = lane;
            break;
        }
        if (chosenLane < 0) return false;

        ActiveItem item = obtainItem(e, textWidth);
        item.mode = 1;
        item.lane = chosenLane;
        item.x = w;
        item.speedPxPerMs = newSpeed;
        scrollLaneTails[chosenLane] = item;
        activeScroll.add(item);
        return true;
    }

    private ActiveItem obtainItem(DanmakuElem e, float width) {
        ActiveItem it = itemPool.pollFirst();
        if (it == null) it = new ActiveItem();
        it.text = e.content;
        it.width = width;
        it.mine = e.mine;
        int argb = prefAllowColor ? e.argbColor() : 0xFFFFFFFF;
        it.fillColor = argb;
        int r = Color.red(argb), g = Color.green(argb), b = Color.blue(argb);
        int lum = (r * 299 + g * 587 + b * 114) / 1000;
        it.strokeColor = lum < 55 ? 0xCCFFFFFF : 0xD9000000;
        return it;
    }

    private void recycle(ActiveItem it) {
        if (it != null && itemPool.size() < 200) {
            it.text = null;
            itemPool.addLast(it);
        }
    }

    private static ActiveItem[] ensureCap(ActiveItem[] arr, int minLen) {
        if (arr.length >= minLen) return arr;
        ActiveItem[] next = new ActiveItem[minLen + 4];
        System.arraycopy(arr, 0, next, 0, arr.length);
        return next;
    }

    private static int clamp(int v, int len) {
        return Math.max(0, Math.min(len - 1, v));
    }
}

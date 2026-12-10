package tv.bilibili.lite.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.PlaybackMemory;

import java.util.ArrayList;
import java.util.List;

/**
 * 60fps 固定视口双行虚拟化卡片舞台（零 ScrollView、零 DOM 膨胀）：
 * - 全屏永远只挂载 2 行（16:9 宽屏 4×2=8 张 / 3:4 竖版海报 6×2=12 张）池化 MediaCard；
 * - 遥控器上下键在首尾行触发行窗口瞬时滑动与后台预取，彻底消除百张卡片同时测量与长页面滚动卡顿；
 * - 右侧内置 3dp 极简视口位置轨，并自动同步 PlaybackMemory 底部粉色观看进度条。
 */
public final class CardGrid extends FrameLayout {
    public static final int MODE_LANDSCAPE_16_9 = 0;
    public static final int MODE_POSTER_3_4 = 1;
    private static final int VISIBLE_ROWS = 2;

    public static final class Card {
        public String id = "";
        public String cover = "";
        public String title = "";
        public String topBadge = "";
        public String bottomBadge = "";
        public String subtitle = "";
        public float progress = 0f;
        public Object payload;

        public static Card fromVideo(VideoItem v) {
            Card c = new Card();
            c.id = v.canonicalId();
            c.cover = v.fixCover();
            c.title = v.title;
            c.topBadge = v.topLeftBadge();
            c.bottomBadge = PlaybackMemory.badgeText(v);
            c.subtitle = conciseVideoSubtitle(v);
            c.progress = PlaybackMemory.progressRatio(v);
            c.payload = v;
            return c;
        }

        private static String conciseVideoSubtitle(VideoItem v) {
            StringBuilder sb = new StringBuilder();
            if (v.authorName != null && !v.authorName.isEmpty()) {
                sb.append(v.authorName);
            }
            if (v.viewCount > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(VideoItem.formatCount(v.viewCount)).append("观看");
            }
            return sb.toString();
        }

        public static Card fromPgc(PgcSeason s) {
            Card c = new Card();
            c.id = "ss" + s.seasonId;
            c.cover = s.fixCover();
            c.title = s.title;
            c.topBadge = s.badge;
            PlaybackMemory.Record rec = PlaybackMemory.findSeason(s.seasonId);
            if (rec != null && rec.positionMs >= 1000L) {
                c.bottomBadge = "续看 " + VideoItem.formatSeconds(rec.positionMs / 1000L);
                c.progress = rec.durationMs > 0
                        ? Math.max(0.06f, Math.min(0.98f, (float) rec.positionMs / rec.durationMs)) : 0.25f;
            } else {
                c.bottomBadge = (s.score != null && !s.score.isEmpty()) ? (s.score + "分") : "";
            }
            c.subtitle = s.indexShow;
            c.payload = s;
            return c;
        }

        public static Card fromLive(LiveRoom r) {
            Card c = new Card();
            c.id = "live" + r.roomId;
            c.cover = r.fixCover();
            c.title = r.title;
            c.topBadge = r.areaBadge();
            c.bottomBadge = r.onlineBadge();
            c.subtitle = r.uname;
            c.payload = r;
            return c;
        }
    }

    private final class ScrollRail extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();

        ScrollRail(Context c) {
            super(c);
            track.setColor(0x1EFFFFFF);
            thumb.setColor(0xAAFF6699);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int totalRows = totalRows();
            if (totalRows <= VISIBLE_ROWS) return;
            int w = getWidth(), h = getHeight();
            int padY = Ui.dp(getContext(), 8);
            float trackH = Math.max(20f, h - padY * 2f);
            float r = w / 2f;
            rf.set(0, padY, w, padY + trackH);
            canvas.drawRoundRect(rf, r, r, track);

            float thumbH = Math.max(Ui.dp(getContext(), 24), trackH * VISIBLE_ROWS / (float) totalRows);
            float maxTop = trackH - thumbH;
            float ratio = (float) topRow / Math.max(1, totalRows - VISIBLE_ROWS);
            float ty = padY + maxTop * Math.max(0f, Math.min(1f, ratio));
            rf.set(0, ty, w, ty + thumbH);
            canvas.drawRoundRect(rf, r, r, thumb);
        }
    }

    public interface OnPick { void onPick(Card card, int index); }
    public interface OnViewportChange { void onViewport(int currentPage, int totalPages, int totalItems); }

    private final List<Card> data = new ArrayList<>();
    private final LinearLayout stageCol;
    private final ScrollRail rail;
    private final List<MediaCard> slots = new ArrayList<>(12);
    private final LinearLayout[] rowViews = new LinearLayout[VISIBLE_ROWS];

    private int mode;
    private int customCols = 0;
    private int cols = 4;
    private int topRow = 0;
    private int cardWpx;
    private int cardHpx;
    private int colGapPx;
    private int rowGapPx;
    private int lastW;
    private int lastH;

    private OnPick onPick;
    private Runnable onNearEnd;
    private Runnable onExitTop;
    private Runnable onExitLeft;
    private OnViewportChange onViewportChange;

    private int pendingFocusDataIndex = -1;
    private long lastRowStepMs;
    private long waitingBottomDownAtMs;
    private int waitingBottomCol = 0;

    public CardGrid(Context c) {
        this(c, MODE_LANDSCAPE_16_9);
    }

    public CardGrid(Context c, int mode) {
        super(c);
        this.mode = mode;
        setClipChildren(false);
        setClipToPadding(false);

        stageCol = Ui.column(c);
        stageCol.setClipChildren(false);
        stageCol.setClipToPadding(false);
        LayoutParams slp = new LayoutParams(-1, -1);
        slp.rightMargin = Ui.dp(c, 10);
        addView(stageCol, slp);

        rail = new ScrollRail(c);
        LayoutParams rlp = new LayoutParams(Ui.dp(c, 3.5f), -1, Gravity.RIGHT);
        addView(rail, rlp);

        buildPool();
    }

    public void setMode(int newMode) {
        if (this.mode != newMode) {
            this.mode = newMode;
            this.topRow = 0;
            this.lastW = 0;
            this.lastH = 0;
            buildPool();
            if (getWidth() > 0) layoutGeometry(getWidth(), getHeight());
            rebindVisibleSlots(0);
        }
    }

    public void setOnPick(OnPick pick) { this.onPick = pick; }
    public void setOnNearEnd(Runnable nearEnd) { this.onNearEnd = nearEnd; }
    public void setOnExitTop(Runnable exitTop) { this.onExitTop = exitTop; }
    public void setOnExitLeft(Runnable exitLeft) { this.onExitLeft = exitLeft; }
    public void setOnViewportChange(OnViewportChange listener) { this.onViewportChange = listener; }

    public List<Card> items() { return data; }
    public int size() { return data.size(); }
    public int topRow() { return topRow; }

    private int totalRows() {
        return data.isEmpty() ? 0 : (data.size() + cols - 1) / cols;
    }

    public void setCustomColumns(int count) {
        int clamped = count > 0 ? Math.max(2, Math.min(6, count)) : 0;
        if (this.customCols != clamped) {
            this.customCols = clamped;
            this.lastW = 0;
            this.lastH = 0;
            buildPool();
            if (getWidth() > 0) layoutGeometry(getWidth(), getHeight());
            rebindVisibleSlots(0);
        }
    }

    private void buildPool() {
        Context c = getContext();
        cols = customCols > 0 ? customCols : ((mode == MODE_POSTER_3_4) ? 6 : 4);
        stageCol.removeAllViews();
        slots.clear();
        rowGapPx = Ui.dp(c, 14);
        colGapPx = Ui.dp(c, mode == MODE_POSTER_3_4 ? 12 : 16);

        int initWdp = (mode == MODE_POSTER_3_4) ? 126 : 204;
        int initHdp = (mode == MODE_POSTER_3_4) ? 156 : 115;

        for (int r = 0; r < VISIBLE_ROWS; r++) {
            LinearLayout row = Ui.row(c);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            rowViews[r] = row;
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            if (r > 0) rlp.topMargin = rowGapPx;
            stageCol.addView(row, rlp);

            for (int col = 0; col < cols; col++) {
                final int slotIdx = r * cols + col;
                MediaCard card = new MediaCard(c, initWdp, initHdp, mode == MODE_LANDSCAPE_16_9);
                card.setVisibility(INVISIBLE);
                card.setFocusable(false);
                card.setOnClickListener(v -> {
                    int dataIdx = topRow * cols + slotIdx;
                    if (dataIdx >= 0 && dataIdx < data.size() && onPick != null) {
                        onPick.onPick(data.get(dataIdx), dataIdx);
                    }
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.dp(c, initWdp + 4), -2);
                clp.leftMargin = col == 0 ? 0 : colGapPx;
                row.addView(card, clp);
                slots.add(card);
            }
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int hMode = MeasureSpec.getMode(heightMeasureSpec);
        if (hMode == MeasureSpec.UNSPECIFIED) {
            heightMeasureSpec = MeasureSpec.makeMeasureSpec(Ui.dp(getContext(), 412), MeasureSpec.EXACTLY);
        }
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        if (w > 0 && h > 0 && (w != lastW || h != lastH)) {
            layoutGeometry(w, h);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private void layoutGeometry(int totalW, int totalH) {
        lastW = totalW;
        lastH = totalH;
        Context c = getContext();
        int stageW = Math.max(Ui.dp(c, 320), totalW - Ui.dp(c, 10));
        int minGap = Ui.dp(c, mode == MODE_POSTER_3_4 ? 11 : 14);
        int padExtra = Ui.dp(c, 4);

        int rawCardOuterW = (stageW - minGap * (cols - 1)) / cols;
        int imgW = Math.max(Ui.dp(c, 80), rawCardOuterW - padExtra);
        int imgH = (mode == MODE_POSTER_3_4)
                ? Math.round(imgW * 4f / 3f)
                : Math.round(imgW * 9f / 16f);

        // Enforce strict 2-row fit inside totalH so bottom row titles/subtitles NEVER clip
        int textBlockPx = Ui.dp(c, mode == MODE_LANDSCAPE_16_9 ? 50 : 38);
        int vMarginPx = Ui.dp(c, 12);
        int maxImgH = Math.max(Ui.dp(c, 68), (totalH - vMarginPx - Ui.dp(c, 6)) / VISIBLE_ROWS - textBlockPx);
        if (imgH > maxImgH) {
            imgH = maxImgH;
            if (mode == MODE_POSTER_3_4) {
                imgW = Math.max(Ui.dp(c, 84), Math.min(imgW, Math.round(imgH * 0.78f)));
            }
        }

        cardWpx = imgW;
        cardHpx = imgH;
        int outerW = cardWpx + padExtra;
        colGapPx = cols > 1 ? Math.max(minGap, (stageW - cols * outerW) / (cols - 1)) : 0;
        int usedH = VISIBLE_ROWS * (cardHpx + textBlockPx) + vMarginPx;
        rowGapPx = Math.max(Ui.dp(c, 10), Math.min(Ui.dp(c, 20), vMarginPx + Math.max(0, (totalH - usedH) / 3)));

        for (int r = 0; r < VISIBLE_ROWS; r++) {
            LinearLayout row = rowViews[r];
            LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) row.getLayoutParams();
            int wantTop = r == 0 ? 0 : rowGapPx;
            if (rlp.topMargin != wantTop) {
                rlp.topMargin = wantTop;
                row.setLayoutParams(rlp);
            }
            for (int col = 0; col < cols; col++) {
                MediaCard card = slots.get(r * cols + col);
                card.resizePx(cardWpx, cardHpx);
                LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) card.getLayoutParams();
                int wantLeft = col == 0 ? 0 : colGapPx;
                if (clp.width != outerW || clp.leftMargin != wantLeft) {
                    clp.width = outerW;
                    clp.leftMargin = wantLeft;
                    card.setLayoutParams(clp);
                }
            }
        }
        rebindVisibleSlots(0);
    }

    public void setData(List<Card> cards) {
        boolean hadFocus = hasFocus();
        data.clear();
        if (cards != null) data.addAll(cards);
        topRow = 0;
        waitingBottomDownAtMs = 0L;
        rebindVisibleSlots(0);
        if (hadFocus && !data.isEmpty()) {
            focusIndex(0);
        } else if (pendingFocusDataIndex >= 0 && !data.isEmpty()) {
            int target = pendingFocusDataIndex;
            pendingFocusDataIndex = -1;
            focusIndex(target);
        }
        // 首屏行数较少时提前预热下一批，确保连续下刷零等待
        if (!data.isEmpty() && totalRows() <= VISIBLE_ROWS + 2 && onNearEnd != null) {
            post(onNearEnd);
        }
    }

    public void append(List<Card> cards) {
        if (cards == null || cards.isEmpty()) return;
        int prevRows = totalRows();
        data.addAll(cards);
        rebindVisibleSlots(0);
        // 若用户刚在底部按了 ↓ 等待续流（1.5s 内且焦点仍在末行），数据到达后自动顺滑推进一步！
        if (waitingBottomDownAtMs > 0L
                && SystemClock.uptimeMillis() - waitingBottomDownAtMs < 1500L
                && hasFocus()
                && totalRows() > prevRows) {
            waitingBottomDownAtMs = 0L;
            int slot = focusedSlotIndex();
            if (slot >= 0 && (topRow + slot / cols) == prevRows - 1) {
                int nextDataIdx = Math.min(data.size() - 1, prevRows * cols + waitingBottomCol);
                int nextCol = nextDataIdx % cols;
                if (slot / cols == 0) {
                    Ui.forceFocus(slots.get(cols + nextCol));
                } else {
                    topRow++;
                    rebindVisibleSlots(1);
                    Ui.forceFocus(slots.get(cols + nextCol));
                }
            }
        }
    }

    public void clear() {
        data.clear();
        topRow = 0;
        pendingFocusDataIndex = -1;
        rebindVisibleSlots(0);
    }

    /** 从播放页返回时 O(1) 刷新当前卡片观看进度条与角标，无需重新请求网络。 */
    public void refreshProgress() {
        if (data.isEmpty()) return;
        for (int i = 0; i < data.size(); i++) {
            Card c = data.get(i);
            if (c.payload instanceof VideoItem) {
                VideoItem v = (VideoItem) c.payload;
                c.progress = PlaybackMemory.progressRatio(v);
                c.bottomBadge = PlaybackMemory.badgeText(v);
            } else if (c.payload instanceof PgcSeason) {
                PgcSeason s = (PgcSeason) c.payload;
                PlaybackMemory.Record rec = PlaybackMemory.findSeason(s.seasonId);
                if (rec != null && rec.positionMs >= 1000L) {
                    c.bottomBadge = "续看 " + VideoItem.formatSeconds(rec.positionMs / 1000L);
                    c.progress = rec.durationMs > 0
                            ? Math.max(0.06f, Math.min(0.98f, (float) rec.positionMs / rec.durationMs)) : 0.25f;
                }
            }
        }
        for (int s = 0; s < slots.size(); s++) {
            int dataIdx = topRow * cols + s;
            if (dataIdx >= 0 && dataIdx < data.size()) {
                Card c = data.get(dataIdx);
                slots.get(s).updateProgress(c.progress, c.bottomBadge);
            }
        }
    }

    private void rebindVisibleSlots(int slideDir) {
        int start = topRow * cols;
        for (int s = 0; s < slots.size(); s++) {
            MediaCard view = slots.get(s);
            int idx = start + s;
            if (idx >= 0 && idx < data.size()) {
                Card item = data.get(idx);
                view.setVisibility(VISIBLE);
                view.setFocusable(true);
                view.bind(item.cover, item.title, item.topBadge, item.bottomBadge, item.subtitle, item.progress);
            } else {
                view.setFocusable(false);
                view.setVisibility(INVISIBLE);
            }
        }
        // Prefetch next unseen row covers into RAM LRU so downward paging has 0ms image pop-in
        if (cardWpx > 0) {
            int pfStart = (topRow + VISIBLE_ROWS) * cols;
            int pfEnd = Math.min(data.size(), pfStart + cols * 2);
            for (int i = pfStart; i < pfEnd; i++) {
                Images.prefetch(data.get(i).cover, cardWpx);
            }
        }
        if (slideDir != 0) {
            stageCol.animate().cancel();
            stageCol.setTranslationY(Ui.dp(getContext(), slideDir > 0 ? 12 : -12));
            stageCol.animate().translationY(0f).setDuration(90).setInterpolator(Ui.ease()).start();
        }
        rail.invalidate();
        notifyViewport();
    }

    private void notifyViewport() {
        if (onViewportChange == null) return;
        int tr = totalRows();
        int totalPages = Math.max(1, (tr + VISIBLE_ROWS - 1) / VISIBLE_ROWS);
        int curPage = tr == 0 ? 1 : Math.min(totalPages, (topRow / VISIBLE_ROWS) + 1);
        onViewportChange.onViewport(curPage, totalPages, data.size());
    }

    public boolean resetToTop() {
        if (topRow == 0) return false;
        topRow = 0;
        rebindVisibleSlots(-1);
        focusIndex(0);
        return true;
    }

    public boolean focusFirst() {
        return focusIndex(topRow * cols);
    }

    public boolean focusIndex(int dataIndex) {
        if (data.isEmpty() || dataIndex < 0) return false;
        int clamped = Math.min(dataIndex, data.size() - 1);
        int targetRow = clamped / cols;
        if (targetRow < topRow) {
            topRow = targetRow;
            rebindVisibleSlots(-1);
        } else if (targetRow >= topRow + VISIBLE_ROWS) {
            topRow = Math.max(0, targetRow - VISIBLE_ROWS + 1);
            rebindVisibleSlots(1);
        }
        int slotIdx = clamped - topRow * cols;
        if (slotIdx >= 0 && slotIdx < slots.size()) {
            MediaCard target = slots.get(slotIdx);
            if (target.getVisibility() == VISIBLE) {
                pendingFocusDataIndex = -1;
                return Ui.forceFocus(target);
            }
        }
        pendingFocusDataIndex = clamped;
        return false;
    }

    private int focusedSlotIndex() {
        View f = findFocus();
        if (f == null) return -1;
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i) == f) return i;
        }
        return -1;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event);
        }
        int slot = focusedSlotIndex();
        if (slot < 0) return super.dispatchKeyEvent(event);

        int key = event.getKeyCode();
        int r = slot / cols;
        int c = slot % cols;
        int dataIdx = topRow * cols + slot;
        int tr = totalRows();

        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (c > 0) {
                Ui.forceFocus(slots.get(r * cols + (c - 1)));
                return true;
            }
            if (onExitLeft != null) {
                onExitLeft.run();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (c + 1 < cols && dataIdx + 1 < data.size()) {
                Ui.forceFocus(slots.get(r * cols + (c + 1)));
            }
            return true;
        }

        if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
            long now = SystemClock.uptimeMillis();
            if (event.getRepeatCount() > 0 && now - lastRowStepMs < 85L) return true;
            lastRowStepMs = now;

            int curGlobalRow = topRow + r;
            if (curGlobalRow + 1 >= tr) {
                waitingBottomDownAtMs = now;
                waitingBottomCol = c;
                if (onNearEnd != null) onNearEnd.run();
                return true;
            }
            waitingBottomDownAtMs = 0L;
            int nextDataIdx = Math.min(data.size() - 1, (curGlobalRow + 1) * cols + c);
            int nextCol = nextDataIdx % cols;
            if (r == 0) {
                Ui.forceFocus(slots.get(cols + nextCol));
            } else {
                topRow++;
                rebindVisibleSlots(1);
                Ui.forceFocus(slots.get(cols + nextCol));
            }
            // 提前 3 行（12~18 张卡片）静默触发预加载，实现真正的无感无限滚动
            if (topRow + VISIBLE_ROWS + 3 >= tr && onNearEnd != null) {
                onNearEnd.run();
            }
            return true;
        }

        if (key == KeyEvent.KEYCODE_DPAD_UP) {
            long now = SystemClock.uptimeMillis();
            if (event.getRepeatCount() > 0 && now - lastRowStepMs < 85L) return true;
            lastRowStepMs = now;

            if (r == 1) {
                Ui.forceFocus(slots.get(c));
                return true;
            }
            if (topRow > 0) {
                topRow--;
                rebindVisibleSlots(-1);
                Ui.forceFocus(slots.get(c));
                return true;
            }
            if (onExitTop != null) {
                onExitTop.run();
                return true;
            }
            return false;
        }

        return super.dispatchKeyEvent(event);
    }
}

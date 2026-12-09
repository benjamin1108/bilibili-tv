package tv.bilibili.lite.ui.widget;

import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;

import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * 自适应列数、懒加载分批渲染、焦点驱动翻页的电视卡片网格（支持 16:9 宽屏四列 与 3:4 番剧海报六列）。
 */
public final class CardGrid extends LinearLayout {
    public static final int MODE_LANDSCAPE_16_9 = 0;
    public static final int MODE_POSTER_3_4 = 1;

    public static final class Card {
        public String id = "";
        public String cover = "";
        public String title = "";
        public String topBadge = "";
        public String bottomBadge = "";
        public String subtitle = "";
        public Object payload;

        public static Card fromVideo(VideoItem v) {
            Card c = new Card();
            c.id = v.canonicalId();
            c.cover = v.fixCover();
            c.title = v.title;
            c.topBadge = v.topLeftBadge();
            c.bottomBadge = v.bottomRightBadge();
            c.subtitle = v.subtitleLine();
            c.payload = v;
            return c;
        }

        public static Card fromPgc(PgcSeason s) {
            Card c = new Card();
            c.id = "ss" + s.seasonId;
            c.cover = s.fixCover();
            c.title = s.title;
            c.topBadge = s.badge;
            c.bottomBadge = (s.score != null && !s.score.isEmpty()) ? (s.score + "分") : "";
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
            c.subtitle = "主播 · " + r.uname;
            c.payload = r;
            return c;
        }
    }

    public interface OnPick { void onPick(Card card, int index); }

    private final List<Card> data = new ArrayList<>();
    private int mode = MODE_LANDSCAPE_16_9;
    private OnPick onPick;
    private Runnable onNearEnd;
    private int batchSize = 24;
    private int shown;
    private int cols = 4;
    private int cardW = 196;
    private int cardH = 110;
    private int colGap;
    private int rowGap;
    private int lastWidth;
    private boolean pendingRebuild;
    private int pendingFocusIndex = -1;
    private final ViewTreeObserver.OnGlobalFocusChangeListener focusWatcher;

    public CardGrid(Context c) {
        this(c, MODE_LANDSCAPE_16_9);
    }

    public CardGrid(Context c, int mode) {
        super(c);
        this.mode = mode;
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        rowGap = Ui.dp(c, 20);
        colGap = Ui.dp(c, 16);
        focusWatcher = (oldFocus, newFocus) -> {
            if (newFocus == null || !isDescendant(newFocus)) return;
            int idx = indexOfCard(newFocus);
            if (idx >= 0 && idx >= shown - cols * 2) {
                onScrollNearBottom();
            }
        };
    }

    public void setMode(int newMode) {
        if (this.mode != newMode) {
            this.mode = newMode;
            lastWidth = 0;
            clear();
        }
    }

    public void setOnPick(OnPick pick) { this.onPick = pick; }
    public void setOnNearEnd(Runnable nearEnd) { this.onNearEnd = nearEnd; }
    public List<Card> items() { return data; }
    public int size() { return data.size(); }

    public void onScrollNearBottom() {
        if (shown < data.size()) addBatch();
        if (shown >= data.size() - cols * 2 && onNearEnd != null) onNearEnd.run();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().removeOnGlobalFocusChangeListener(focusWatcher);
        getViewTreeObserver().addOnGlobalFocusChangeListener(focusWatcher);
        FocusScrollView sc = parentScroller();
        if (sc != null) sc.setOnNearBottom(this::onScrollNearBottom);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalFocusChangeListener(focusWatcher);
        FocusScrollView sc = parentScroller();
        if (sc != null) sc.setOnNearBottom(null);
        super.onDetachedFromWindow();
    }

    private FocusScrollView parentScroller() {
        ViewParent p = getParent();
        while (p != null) {
            if (p instanceof FocusScrollView) return (FocusScrollView) p;
            p = p.getParent();
        }
        return null;
    }

    public void setData(List<Card> cards) {
        boolean hadFocus = hasFocus();
        if (hadFocus) holdContainerFocus();
        data.clear();
        if (cards != null) data.addAll(cards);
        shown = 0;
        pendingFocusIndex = hadFocus ? 0 : -1;
        removeAllViews();
        if (lastWidth > 0) {
            addBatch();
            if (hadFocus) releaseContainerFocus();
        } else if (getWidth() > 0) {
            scheduleRebuild(getWidth());
        }
    }

    public void append(List<Card> cards) {
        if (cards == null || cards.isEmpty()) return;
        data.addAll(cards);
        if (lastWidth > 0) addBatch();
        else if (getWidth() > 0) scheduleRebuild(getWidth());
    }

    public void clear() {
        data.clear();
        shown = 0;
        pendingFocusIndex = -1;
        removeAllViews();
        releaseContainerFocus();
    }

    private void holdContainerFocus() {
        setFocusable(true);
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        Ui.forceFocus(this);
    }

    private void releaseContainerFocus() {
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        setFocusable(false);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && (w != lastWidth || (shown == 0 && !data.isEmpty()))) {
            scheduleRebuild(w);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (w > 0 && (w != lastWidth || (shown == 0 && !data.isEmpty()))) {
            scheduleRebuild(w);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private void scheduleRebuild(final int width) {
        if (pendingRebuild && width == lastWidth) return;
        pendingRebuild = true;
        post(() -> {
            pendingRebuild = false;
            if (!isAttachedToWindow()) return;
            int w = getWidth() > 0 ? getWidth() : width;
            if (w <= 0) return;
            Context c = getContext();
            float density = c.getResources().getDisplayMetrics().density;
            int targetCols = (mode == MODE_POSTER_3_4) ? 6 : 4;
            int minGapPx = Ui.dp(c, 14);
            int cardOuterPx = (w - minGapPx * (targetCols - 1)) / targetCols;
            int newWdp = Math.max(90, (int) (cardOuterPx / density) - 4);
            int newHdp = (mode == MODE_POSTER_3_4)
                    ? Math.round(newWdp * 4f / 3f)
                    : Math.round(newWdp * 9f / 16f);
            int actualOuterPx = Ui.dp(c, newWdp + 4);
            int newGapPx = targetCols > 1
                    ? Math.max(Ui.dp(c, 8), (w - targetCols * actualOuterPx) / (targetCols - 1))
                    : minGapPx;

            boolean changed = targetCols != cols || newWdp != cardW || newGapPx != colGap;
            lastWidth = w;
            if (changed || (shown == 0 && !data.isEmpty())) {
                boolean hadFocus = hasFocus();
                View curFocus = hadFocus ? findFocus() : null;
                int focusedIdx = (curFocus != null && curFocus != this)
                        ? indexOfCard(curFocus)
                        : (hadFocus && pendingFocusIndex < 0 ? 0 : pendingFocusIndex);
                if (hadFocus) holdContainerFocus();
                cols = targetCols;
                cardW = newWdp;
                cardH = newHdp;
                colGap = newGapPx;
                int keep = Math.max(shown, batchSize);
                shown = 0;
                removeAllViews();
                while (shown < keep && shown < data.size()) addBatch();
                if (focusedIdx >= 0 && focusedIdx < data.size()) {
                    releaseContainerFocus();
                    focusIndex(focusedIdx);
                } else if (hadFocus) {
                    releaseContainerFocus();
                }
            }
        });
    }

    private void addBatch() {
        if (data.isEmpty() || cols <= 0) return;
        int step = Math.max(batchSize, cols * 3);
        if (step % cols != 0) step += cols - (step % cols);
        int end = Math.min(data.size(), shown + step);
        LinearLayout row = null;
        int col = shown % cols;
        if (shown > 0 && col != 0 && getChildCount() > 0) {
            View last = getChildAt(getChildCount() - 1);
            if (last instanceof LinearLayout) row = (LinearLayout) last;
        }
        Context c = getContext();
        for (int i = shown; i < end; i++) {
            if (col == 0 || row == null) {
                row = Ui.row(c);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LayoutParams rp = new LayoutParams(-1, -2);
                rp.bottomMargin = rowGap;
                addView(row, rp);
            }
            final int index = i;
            final Card item = data.get(i);
            MediaCard view = new MediaCard(c, cardW, cardH, mode == MODE_LANDSCAPE_16_9);
            view.bind(item.cover, item.title, item.topBadge, item.bottomBadge, item.subtitle);
            view.setTag(index);
            view.setOnClickListener(v -> {
                if (!v.hasFocus()) Ui.forceFocus(v);
                if (onPick != null) onPick.onPick(item, index);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(c, cardW + 4), -2);
            lp.leftMargin = (col == 0) ? 0 : colGap;
            row.addView(view, lp);
            col = (col + 1) % cols;
        }
        shown = end;
        if (pendingFocusIndex >= 0 && pendingFocusIndex < shown) {
            int target = pendingFocusIndex;
            pendingFocusIndex = -1;
            focusIndex(target);
        }
    }

    public boolean focusFirst() {
        return focusIndex(0);
    }

    public boolean focusIndex(int index) {
        if (index < 0 || data.isEmpty()) return false;
        int clamped = Math.min(index, data.size() - 1);
        if (shown == 0 || getChildCount() == 0 || cols <= 0) {
            pendingFocusIndex = clamped;
            return false;
        }
        while (clamped >= shown && shown < data.size()) addBatch();
        int r = clamped / cols;
        int c = clamped % cols;
        if (r < getChildCount()) {
            View row = getChildAt(r);
            if (row instanceof LinearLayout && c < ((LinearLayout) row).getChildCount()) {
                pendingFocusIndex = -1;
                return Ui.forceFocus(((LinearLayout) row).getChildAt(c));
            }
        }
        pendingFocusIndex = clamped;
        return false;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN) {
            View focus = findFocus();
            int idx = focus == null ? -1 : indexOfCard(focus);
            if (idx >= 0 && cols > 0) {
                if (idx >= shown - cols * 2) onScrollNearBottom();
                int nextRow = idx / cols + 1;
                int lastRow = (shown - 1) / cols;
                if (idx + cols >= shown && nextRow <= lastRow) {
                    focusIndex(shown - 1);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean isDescendant(View v) {
        View cur = v;
        while (cur != null) {
            if (cur == this) return true;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return false;
    }

    private int indexOfCard(View v) {
        View cur = v;
        while (cur != null && cur != this) {
            Object tag = cur.getTag();
            if (tag instanceof Integer) return (Integer) tag;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return -1;
    }
}

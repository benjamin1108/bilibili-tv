package tv.bilibili.lite.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.util.Images;

/**
 * 60fps 大屏媒体卡片（零重排焦点高亮 + 底部观看进度记忆条，兼容 16:9 宽屏卡与 3:4 竖版海报卡）。
 */
public final class MediaCard extends LinearLayout {
    private static final class ProgressStrip extends View {
        private final Paint track = new Paint();
        private final Paint fill = new Paint();
        private float ratio;

        ProgressStrip(Context c) {
            super(c);
            track.setColor(0x77000000);
            fill.setColor(Ui.BILI_PINK);
        }

        void setRatio(float r) {
            float clamped = r <= 0.01f ? 0f : Math.min(1f, r);
            if (Math.abs(clamped - ratio) > 0.005f) {
                ratio = clamped;
                setVisibility(ratio > 0f ? VISIBLE : GONE);
                invalidate();
            } else if (ratio <= 0f && getVisibility() != GONE) {
                setVisibility(GONE);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (ratio <= 0f) return;
            int w = getWidth(), h = getHeight();
            canvas.drawRect(0, 0, w, h, track);
            canvas.drawRect(0, 0, w * ratio, h, fill);
        }
    }

    private final RoundFrame frame;
    private final ImageView cover;
    private final TextView placeholder;
    private final TextView topLeftBadge;
    private final TextView bottomRightBadge;
    private final ProgressStrip progressStrip;
    private final TextView titleView;
    private final TextView subtitleView;
    private int cardW;

    public MediaCard(Context c, int widthDp, int heightDp, boolean twoLineTitle) {
        super(c);
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        Ui.disableDefaultHighlight(this);
        setPadding(Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2));

        cardW = Ui.dp(c, widthDp);
        int cardH = Ui.dp(c, heightDp);

        frame = new RoundFrame(c, 11);
        frame.setBackgroundColor(Ui.SKELETON);
        addView(frame, new LayoutParams(cardW, cardH));

        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(cover, new FrameLayout.LayoutParams(-1, -1));

        placeholder = Ui.text(c, "bilibili", 12, Ui.TEXT_4, true);
        placeholder.setGravity(Gravity.CENTER);
        frame.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));

        View scrim = new View(c);
        scrim.setBackground(Ui.scrimBottom());
        frame.addView(scrim, new FrameLayout.LayoutParams(-1, Ui.dp(c, 38), Gravity.BOTTOM));

        topLeftBadge = makeBadge(c, true);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        tlp.leftMargin = Ui.dp(c, 7);
        tlp.topMargin = Ui.dp(c, 7);
        frame.addView(topLeftBadge, tlp);

        bottomRightBadge = makeBadge(c, false);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        blp.rightMargin = Ui.dp(c, 7);
        blp.bottomMargin = Ui.dp(c, 7);
        frame.addView(bottomRightBadge, blp);

        progressStrip = new ProgressStrip(c);
        progressStrip.setVisibility(GONE);
        frame.addView(progressStrip, new FrameLayout.LayoutParams(-1, Math.max(3, Ui.dp(c, 3.2f)), Gravity.BOTTOM));

        titleView = Ui.text(c, "", 13.5f, Ui.TEXT_2, false);
        titleView.setMaxLines(twoLineTitle ? 2 : 1);
        if (twoLineTitle) titleView.setMinLines(2);
        else titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams titleLp = new LayoutParams(cardW, -2);
        titleLp.topMargin = Ui.dp(c, 6);
        addView(titleView, titleLp);

        subtitleView = Ui.text(c, "", 11.5f, Ui.TEXT_3, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams subLp = new LayoutParams(cardW, -2);
        subLp.topMargin = Ui.dp(c, 2);
        addView(subtitleView, subLp);

        setFocusable(true);
        setClickable(true);
        setOnFocusChangeListener((v, hasFocus) -> {
            frame.setRing(hasFocus, Ui.FOCUS_RING, 2.8f);
            titleView.setTextColor(hasFocus ? Ui.TEXT : Ui.TEXT_2);
            titleView.getPaint().setFakeBoldText(hasFocus);
            titleView.invalidate();
            subtitleView.setTextColor(hasFocus ? Ui.ACCENT_TEXT : Ui.TEXT_3);
            float scale = hasFocus ? 1.028f : 1f;
            v.animate().cancel();
            v.animate().scaleX(scale).scaleY(scale).setDuration(95).setInterpolator(Ui.ease()).start();
        });
    }

    public void resizePx(int widthPx, int heightPx) {
        if (widthPx <= 0 || heightPx <= 0) return;
        this.cardW = widthPx;
        ViewGroupLayoutUpdate(frame, widthPx, heightPx);
        ViewGroupLayoutUpdate(titleView, widthPx, -2);
        ViewGroupLayoutUpdate(subtitleView, widthPx, -2);
    }

    private static void ViewGroupLayoutUpdate(View v, int w, int h) {
        LayoutParams lp = (LayoutParams) v.getLayoutParams();
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w;
            lp.height = h;
            v.setLayoutParams(lp);
        }
    }

    private static TextView makeBadge(Context c, boolean pinkAccent) {
        TextView t = Ui.text(c, "", 10.5f, 0xFFFFFFFF, true);
        t.setBackground(Ui.round(c, pinkAccent ? 0xD9FB588E : 0xC8090C12, 5));
        t.setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6), Ui.dp(c, 2));
        t.setSingleLine(true);
        t.setMaxWidth(Ui.dp(c, 156));
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setVisibility(GONE);
        return t;
    }

    public void bind(String coverUrl, String title, String topBadge, String bottomBadge, String subtitle) {
        bind(coverUrl, title, topBadge, bottomBadge, subtitle, 0f);
    }

    public void bind(String coverUrl, String title, String topBadge, String bottomBadge,
                     String subtitle, float progressRatio) {
        titleView.setText(title == null ? "" : title);
        String sub = subtitle == null ? "" : subtitle;
        subtitleView.setText(sub);
        subtitleView.setVisibility(sub.isEmpty() ? INVISIBLE : VISIBLE);

        setBadge(topLeftBadge, topBadge);
        setBadge(bottomRightBadge, bottomBadge);
        progressStrip.setRatio(progressRatio);

        if (coverUrl != null && !coverUrl.isEmpty()) {
            placeholder.setVisibility(GONE);
            Images.load(coverUrl, cover, cardW, 0);
        } else {
            cover.setTag(null);
            cover.setImageDrawable(null);
            placeholder.setVisibility(VISIBLE);
        }
    }

    public void updateProgress(float progressRatio, String bottomBadge) {
        progressStrip.setRatio(progressRatio);
        setBadge(bottomRightBadge, bottomBadge);
    }

    private static void setBadge(TextView v, String s) {
        if (s != null && !s.isEmpty()) {
            v.setText(s);
            v.setVisibility(VISIBLE);
        } else {
            v.setVisibility(GONE);
        }
    }
}

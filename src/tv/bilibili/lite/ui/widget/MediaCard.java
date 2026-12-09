package tv.bilibili.lite.ui.widget;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.util.Images;

/**
 * 大屏媒体卡片（兼容 16:9 视频/直播宽屏卡 与 3:4 番剧/电影竖版海报卡）。
 */
public final class MediaCard extends LinearLayout {
    private final RoundFrame frame;
    private final ImageView cover;
    private final TextView placeholder;
    private final TextView topLeftBadge;
    private final TextView bottomRightBadge;
    private final TextView titleView;
    private final TextView subtitleView;
    private final int cardW;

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

        frame = new RoundFrame(c, 12);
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
        frame.addView(scrim, new FrameLayout.LayoutParams(-1, Ui.dp(c, 44), Gravity.BOTTOM));

        topLeftBadge = makeBadge(c, true);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        tlp.leftMargin = Ui.dp(c, 7);
        tlp.topMargin = Ui.dp(c, 7);
        frame.addView(topLeftBadge, tlp);

        bottomRightBadge = makeBadge(c, false);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        blp.rightMargin = Ui.dp(c, 7);
        blp.bottomMargin = Ui.dp(c, 6);
        frame.addView(bottomRightBadge, blp);

        titleView = Ui.text(c, "", 13.5f, Ui.TEXT_2, false);
        titleView.setMaxLines(twoLineTitle ? 2 : 1);
        if (twoLineTitle) titleView.setMinLines(2);
        else titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams titleLp = new LayoutParams(cardW, -2);
        titleLp.topMargin = Ui.dp(c, 7);
        addView(titleView, titleLp);

        subtitleView = Ui.text(c, "", 11.5f, Ui.TEXT_3, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams subLp = new LayoutParams(cardW, -2);
        subLp.topMargin = Ui.dp(c, 3);
        addView(subtitleView, subLp);

        setFocusable(true);
        setClickable(true);
        setOnFocusChangeListener((v, hasFocus) -> {
            frame.setRing(hasFocus, Ui.FOCUS_RING, 3f);
            titleView.setTextColor(hasFocus ? Ui.TEXT : Ui.TEXT_2);
            titleView.setTypeface(Typeface.defaultFromStyle(hasFocus ? Typeface.BOLD : Typeface.NORMAL));
            subtitleView.setTextColor(hasFocus ? Ui.ACCENT_TEXT : Ui.TEXT_3);
            float scale = hasFocus ? 1.035f : 1f;
            v.animate().cancel();
            v.animate().scaleX(scale).scaleY(scale).setDuration(120).setInterpolator(Ui.ease()).start();
        });
    }

    private static TextView makeBadge(Context c, boolean pinkAccent) {
        TextView t = Ui.text(c, "", 10.5f, 0xFFFFFFFF, true);
        t.setBackground(Ui.round(c, pinkAccent ? 0xD9FB588E : 0xB8090C12, 6));
        t.setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6), Ui.dp(c, 2));
        t.setSingleLine(true);
        t.setMaxWidth(Ui.dp(c, 150));
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setVisibility(GONE);
        return t;
    }

    public void bind(String coverUrl, String title, String topBadge, String bottomBadge, String subtitle) {
        titleView.setText(title == null ? "" : title);
        String sub = subtitle == null ? "" : subtitle;
        subtitleView.setText(sub);
        subtitleView.setVisibility(sub.isEmpty() ? GONE : VISIBLE);

        setBadge(topLeftBadge, topBadge);
        setBadge(bottomRightBadge, bottomBadge);

        if (coverUrl != null && !coverUrl.isEmpty()) {
            placeholder.setVisibility(GONE);
            Images.load(coverUrl, cover, cardW, 0);
        } else {
            cover.setTag(null);
            cover.setImageDrawable(null);
            placeholder.setVisibility(VISIBLE);
        }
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

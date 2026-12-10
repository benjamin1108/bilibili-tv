package tv.bilibili.lite.ui;

import android.animation.TimeInterpolator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.R;

/**
 * 哔哩哔哩 TV 曜石粉蓝影院设计系统：
 * - 深曜石影院黑底 (#0B0E14) + B站标志樱花粉 (#FF6699) + 电光蓝 (#00AEEC) + 大会员/投币琥珀金 (#FFB027)；
 * - 按 960×540dp 基准视口自适应屏幕密度，兼容 720P / 1080P / 4K 电视与投影仪。
 */
public final class Ui {
    public static final int THEME_DARK = 0, THEME_LIGHT = 1;
    public static final String[] THEME_LABELS = {"深色影院", "浅色清爽"};

    public static final int BILI_PINK = 0xFFFF6699;
    public static final int BILI_CYAN = 0xFF00AEEC;
    public static final int BILI_GOLD = 0xFFFFB027;
    public static final int VIDEO_TEXT = 0xFFF5F7FA;

    public static int BG, SURFACE, SURFACE_2, SURFACE_3;
    public static int FILL, FILL_2, SEPARATOR;
    public static int PRIMARY, ACCENT_TEXT, TINT_PRIMARY, ON_ACCENT, CYAN, GOLD;
    public static int TEXT, TEXT_2, TEXT_3, TEXT_4, SKELETON;
    public static int FOCUS_FILL, ON_FOCUS, FOCUS_RING;

    static { setPalette(false); }

    private Ui() {}

    public static int themeMode(Context context) {
        int m = context.getSharedPreferences("bili_appearance", Context.MODE_PRIVATE)
                .getInt("theme_mode", THEME_DARK);
        return m == THEME_LIGHT ? THEME_LIGHT : THEME_DARK;
    }

    public static void saveTheme(Context context, int mode) {
        context.getSharedPreferences("bili_appearance", Context.MODE_PRIVATE)
                .edit().putInt("theme_mode", mode).apply();
        applyTheme(context);
    }

    public static void applyTheme(Context context) {
        setPalette(themeMode(context) == THEME_LIGHT);
    }

    private static void setPalette(boolean light) {
        BG = light ? 0xFFF3F5F9 : 0xFF0B0E14;
        SURFACE = light ? 0xFFFFFFFF : 0xFF151923;
        SURFACE_2 = light ? 0xFFEBEEF5 : 0xFF1E2433;
        SURFACE_3 = light ? 0xFFDCE1EC : 0xFF283044;
        FILL = light ? 0x14000000 : 0x22FFFFFF;
        FILL_2 = light ? 0x0C000000 : 0x16FFFFFF;
        SEPARATOR = light ? 0x263C3C43 : 0x24FFFFFF;

        PRIMARY = light ? 0xFFFB588E : BILI_PINK;
        ACCENT_TEXT = PRIMARY;
        TINT_PRIMARY = light ? 0x24FB588E : 0x2EFF6699;
        ON_ACCENT = light ? 0xFFFFFFFF : 0xFF18060D;
        CYAN = light ? 0xFF0095CC : BILI_CYAN;
        GOLD = light ? 0xFFD48806 : BILI_GOLD;

        TEXT = light ? 0xFF18191C : 0xFFF4F6FA;
        TEXT_2 = light ? 0xFF4E535C : 0xFFC5CCD8;
        TEXT_3 = light ? 0xFF868C96 : 0xFF8C95A6;
        TEXT_4 = light ? 0xFFB0B6C0 : 0xFF636B7A;
        SKELETON = light ? 0xFFE2E6EE : 0xFF1B202D;

        FOCUS_FILL = PRIMARY;
        ON_FOCUS = ON_ACCENT;
        FOCUS_RING = PRIMARY;
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static int dp(View v, float val) { return dp(v.getContext(), val); }

    private static float sSysDensity = -1f, sSysScaledDensity = -1f;
    private static int sSysDensityDpi = -1;

    public static void enforceLandscape(Activity activity) {
        if (activity == null) return;
        try {
            if (activity.getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }
        } catch (Throwable ignored) {}
    }

    public static void adaptScreen(Activity activity) {
        if (activity == null) return;
        enforceLandscape(activity);
        DisplayMetrics appDm = activity.getApplication().getResources().getDisplayMetrics();
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        if (sSysDensity <= 0f) {
            sSysDensity = appDm.density;
            sSysScaledDensity = appDm.scaledDensity;
            sSysDensityDpi = appDm.densityDpi;
        }
        int longSide = Math.max(dm.widthPixels, dm.heightPixels);
        int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
        float target = Math.min(longSide / 960f, shortSide / 540f);
        float useDensity;
        float useScaled;
        int useDpi;
        if (target > 0.4f && Math.abs(target - sSysDensity) > 0.02f && target < sSysDensity) {
            float fontScale = sSysDensity > 0f ? (sSysScaledDensity / sSysDensity) : 1f;
            fontScale = Math.max(0.88f, Math.min(1.12f, fontScale));
            useDensity = target;
            useScaled = target * fontScale;
            useDpi = Math.max(120, Math.round(target * 160f));
        } else {
            useDensity = sSysDensity;
            useScaled = sSysScaledDensity;
            useDpi = sSysDensityDpi;
        }
        dm.density = appDm.density = useDensity;
        dm.scaledDensity = appDm.scaledDensity = useScaled;
        dm.densityDpi = appDm.densityDpi = useDpi;
    }

    public static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable roundStroke(Context c, int color, float radiusDp,
                                               int strokeColor, float strokeDp) {
        GradientDrawable d = round(c, color, radiusDp);
        d.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        return d;
    }

    public static GradientDrawable pill(Context c, int color) {
        return round(c, color, 100);
    }

    public static GradientDrawable scrimBottom() {
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xEB080A0F, 0xB3080A0F, 0x33080A0F, 0x00080A0F});
    }

    public static GradientDrawable scrimTop() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE6080A0F, 0x99080A0F, 0x00080A0F});
    }

    public static TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s == null ? "" : s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.defaultFromStyle(bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setLineSpacing(dp(c, 3), 1f);
        return t;
    }

    public static TextView bold(Context c, String s, float sizeSp, int color) {
        return text(c, s, sizeSp, color, true);
    }

    public static TextView ellipsis(Context c, String s, float sizeSp, int color, int maxLines) {
        TextView t = text(c, s, sizeSp, color, false);
        t.setMaxLines(maxLines);
        if (maxLines == 1) t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    public static void disableDefaultHighlight(View v) {
        if (Build.VERSION.SDK_INT >= 26 && v != null) {
            v.setDefaultFocusHighlightEnabled(false);
        }
    }

    /**
     * 强制请求遥控器焦点：即使系统刚启动处于 Touch Mode（如插有无线空鼠接收器或模拟器默认触摸态），
     * 也能立即点亮焦点环，避免首次按键被系统吞掉。
     */
    public static boolean forceFocus(View v) {
        if (v == null) return false;
        if (v.isAttachedToWindow() && !v.isInTouchMode() && v.requestFocus()) {
            return true;
        }
        v.setFocusableInTouchMode(true);
        boolean ok = v.requestFocus();
        if (v.isAttachedToWindow() && !v.isInTouchMode()) {
            v.setFocusableInTouchMode(false);
        }
        return ok;
    }

    public static void icon(TextView view, int type, int color, int sizeDp) {
        IconDrawable drawable = new IconDrawable(type, color);
        int px = dp(view, sizeDp);
        drawable.setBounds(0, 0, px, px);
        view.setCompoundDrawables(drawable, null, null, null);
        view.setCompoundDrawablePadding(dp(view, 7));
    }

    public static void tintIcons(TextView view, int color) {
        for (Drawable d : view.getCompoundDrawables()) {
            if (d instanceof IconDrawable) ((IconDrawable) d).setColor(color);
        }
    }

    private static final class ActionText extends TextView {
        private boolean centerUnit = true;

        ActionText(Context c) { super(c); }

        @Override public void setTextColor(int color) {
            super.setTextColor(color);
            tintIcons(this, color);
        }

        @Override public void setGravity(int gravity) {
            int hMask = gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
            if (hMask == Gravity.LEFT || hMask == Gravity.START) {
                centerUnit = false;
                super.setGravity(gravity);
            } else {
                centerUnit = true;
                Drawable[] d = getCompoundDrawables();
                if (d != null && d[0] != null) {
                    super.setGravity((gravity & ~Gravity.HORIZONTAL_GRAVITY_MASK) | Gravity.LEFT | Gravity.CENTER_VERTICAL);
                } else {
                    super.setGravity((gravity & ~Gravity.HORIZONTAL_GRAVITY_MASK) | Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
                }
            }
        }

        @Override public void setCompoundDrawables(Drawable left, Drawable top, Drawable right, Drawable bottom) {
            super.setCompoundDrawables(left, top, right, bottom);
            if (centerUnit) {
                if (left != null) {
                    super.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
                } else {
                    super.setGravity(Gravity.CENTER);
                }
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            Drawable[] d = getCompoundDrawables();
            if (centerUnit && d[0] != null && getText() != null) {
                CharSequence cs = getText();
                float tw = getPaint().measureText(cs, 0, cs.length());
                float avail = getWidth() - getPaddingLeft() - getPaddingRight();
                float iconSpan = d[0].getBounds().width() + getCompoundDrawablePadding();
                float usedText = Math.min(tw, Math.max(0f, avail - iconSpan));
                float content = iconSpan + usedText;
                float shift = Math.max(0f, (avail - content) / 2f);
                if (shift > 0.5f) {
                    canvas.save();
                    canvas.translate(shift, 0);
                    super.onDraw(canvas);
                    canvas.restore();
                    return;
                }
            }
            super.onDraw(canvas);
        }
    }

    public static void buttonState(TextView view, boolean focused, boolean selected) {
        Context c = view.getContext();
        view.setBackground(focused
                ? pill(c, FOCUS_FILL)
                : (selected ? roundStroke(c, TINT_PRIMARY, 100, 0x66FF6699, 1f) : pill(c, FILL_2)));
        int fg = focused ? ON_FOCUS : selected ? ACCENT_TEXT : TEXT_2;
        view.setTextColor(fg);
        tintIcons(view, fg);
        view.getPaint().setFakeBoldText(focused || selected);
        view.invalidate();
    }

    public static void overlayPillState(TextView view, boolean focused, boolean active) {
        Context c = view.getContext();
        if (focused) {
            view.setBackground(pill(c, BILI_PINK));
            view.setTextColor(0xFF18060D);
            tintIcons(view, 0xFF18060D);
            view.getPaint().setFakeBoldText(true);
        } else {
            view.setBackground(roundStroke(c, active ? 0x38FF6699 : 0xCC121620, 100,
                    active ? 0xAAFF6699 : 0x30FFFFFF, 1f));
            int fg = active ? 0xFFFF88B2 : 0xFFF4F6FA;
            view.setTextColor(fg);
            tintIcons(view, fg);
            view.getPaint().setFakeBoldText(active);
        }
        view.invalidate();
    }

    public static TextView action(Context c, String label, int iconType, boolean selected) {
        TextView v = new ActionText(c);
        v.setText(label == null ? "" : label);
        v.setTextSize(14);
        v.setIncludeFontPadding(false);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setGravity(Gravity.CENTER);
        v.setFocusable(true);
        v.setClickable(true);
        disableDefaultHighlight(v);
        v.setMinHeight(dp(c, 42));
        padding(v, 18, 0, 18, 0);
        if (iconType >= 0) icon(v, iconType, TEXT, 17);
        buttonState(v, false, selected);
        v.setOnFocusChangeListener((view, has) -> buttonState(v, has, Boolean.TRUE.equals(v.getTag())));
        v.setTag(selected);
        return v;
    }

    public static void setSelectedState(TextView btn, boolean selected) {
        if (btn == null) return;
        btn.setTag(selected);
        buttonState(btn, btn.hasFocus(), selected);
    }

    public static TextView overlayAction(Context c, String label, int iconType, boolean active) {
        TextView v = new ActionText(c);
        v.setText(label == null ? "" : label);
        v.setTextSize(13.5f);
        v.setIncludeFontPadding(false);
        v.setSingleLine(true);
        v.setGravity(Gravity.CENTER);
        v.setFocusable(true);
        v.setClickable(true);
        disableDefaultHighlight(v);
        v.setMinHeight(dp(c, 40));
        padding(v, 16, 0, 16, 0);
        if (iconType >= 0) icon(v, iconType, VIDEO_TEXT, 16);
        v.setTag(active);
        overlayPillState(v, false, active);
        v.setOnFocusChangeListener((view, has) -> overlayPillState(v, has, Boolean.TRUE.equals(v.getTag())));
        return v;
    }

    public static void setOverlayActive(TextView btn, boolean active) {
        if (btn == null) return;
        btn.setTag(active);
        overlayPillState(btn, btn.hasFocus(), active);
    }

    public static FrameLayout brandIcon(Context c, int sizeDp) {
        FrameLayout box = new FrameLayout(c);
        float radius = Math.max(10f, Math.round(sizeDp * 0.25f));
        box.setBackground(roundStroke(c, 0xFF171B26, radius, 0x33FF6699, 1f));
        int pad = dp(c, Math.max(4, Math.round(sizeDp * 0.14f)));
        box.setPadding(pad, pad, pad, pad);
        try {
            if (c.getResources().getDrawable(R.drawable.brand_mark, c.getTheme()) != null) {
                ImageView mark = new ImageView(c);
                mark.setImageResource(R.drawable.brand_mark);
                mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
                box.addView(mark, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                return box;
            }
        } catch (Throwable ignored) {}
        IconView vec = new IconView(c, IconView.BANGUMI, Math.max(16, Math.round(sizeDp * 0.68f)));
        vec.setColor(BILI_PINK);
        box.addView(vec, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        return box;
    }

    public static TextView wordmark(Context c, float sizeSp) {
        SpannableString word = new SpannableString("哔哩哔哩 TV");
        word.setSpan(new ForegroundColorSpan(ACCENT_TEXT), 5, 7, 0);
        TextView t = text(c, "", sizeSp, TEXT, true);
        t.setText(word);
        t.setSingleLine(true);
        return t;
    }

    public static View pauseIndicator(Context c) {
        LinearLayout badge = column(c);
        badge.setGravity(Gravity.CENTER);
        padding(badge, 24, 16, 24, 15);
        badge.setBackground(roundStroke(c, 0xD9141822, 18, 0x40FF6699, 1f));
        IconView iv = new IconView(c, IconView.PAUSE, 28);
        iv.setColor(BILI_PINK);
        badge.addView(iv, lp(dp(c, 30), dp(c, 30)));
        badge.addView(bold(c, "已暂停", 13.5f, VIDEO_TEXT), margin(-2, -2, 0, dp(c, 5), 0, 0));
        badge.setVisibility(View.GONE);
        return badge;
    }

    public static TimeInterpolator ease() {
        return new PathInterpolator(0.2f, 0f, 0f, 1f);
    }

    public static void fadeIn(final View v, long ms) {
        if (v == null) return;
        v.animate().cancel();
        if (v.getVisibility() != View.VISIBLE) {
            v.setAlpha(0f);
            v.setVisibility(View.VISIBLE);
        }
        v.animate().alpha(1f).setDuration(ms).setInterpolator(ease()).start();
    }

    public static void fadeOut(final View v, long ms) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        v.animate().cancel();
        v.animate().alpha(0f).setDuration(ms).setInterpolator(ease()).withEndAction(() -> {
            v.setVisibility(View.GONE);
            v.setAlpha(1f);
        }).start();
    }

    public static void popIn(View v) {
        v.setAlpha(0f);
        v.setScaleX(0.95f);
        v.setScaleY(0.95f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(ease()).start();
    }

    private static final class NoticeText extends TextView {
        Runnable hideTask;
        NoticeText(Context c) { super(c); }
    }

    public static void notice(final FrameLayout host, String message) {
        if (host == null || message == null || message.isEmpty()) return;
        Context c = host.getContext();
        NoticeText view = null;
        for (int i = 0; i < host.getChildCount(); i++) {
            View ch = host.getChildAt(i);
            if (ch instanceof NoticeText) { view = (NoticeText) ch; break; }
        }
        if (view == null) {
            view = new NoticeText(c);
            view.setTextSize(15.5f);
            view.setTextColor(0xFFFFFFFF);
            view.setTypeface(Typeface.DEFAULT_BOLD);
            view.setIncludeFontPadding(false);
            view.setGravity(Gravity.CENTER);
            view.setBackground(roundStroke(c, 0xEE181D2A, 24, 0x55FF6699, 1f));
            padding(view, 24, 12, 24, 12);
            view.setMaxWidth(dp(c, 720));
            view.setVisibility(View.GONE);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(c, 36);
            host.addView(view, lp);
        }
        final NoticeText target = view;
        if (target.hideTask != null) target.removeCallbacks(target.hideTask);
        target.animate().cancel();
        target.setText(message);
        host.bringChildToFront(target);
        if (target.getVisibility() != View.VISIBLE) {
            target.setAlpha(0f);
            target.setTranslationY(-dp(c, 8));
            target.setVisibility(View.VISIBLE);
        }
        target.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(ease()).start();
        target.hideTask = () -> target.animate().alpha(0f).translationY(-dp(c, 8)).setDuration(200)
                .setInterpolator(ease()).withEndAction(() -> target.setVisibility(View.GONE)).start();
        target.postDelayed(target.hideTask, 2300);
    }

    public static void closeOnBack(Dialog dialog) {
        final boolean[] pressed = {false};
        final long openedAt = SystemClock.uptimeMillis();
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK && key != KeyEvent.KEYCODE_ESCAPE
                    && key != KeyEvent.KEYCODE_BUTTON_B) return false;
            if (event.getDownTime() < openedAt) return true;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                pressed[0] = true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean close = pressed[0] && !event.isCanceled();
                pressed[0] = false;
                if (close) dialog.dismiss();
            }
            return true;
        });
    }

    /**
     * 统一的居中空状态 / 登录引导卡片组件（彻底杜绝文字偏左、全屏空黑框或按钮偏移）。
     */
    public static LinearLayout emptyStateCard(Context c, int iconType, String title,
                                              String desc, String actionLabel,
                                              int actionIcon, Runnable onAction,
                                              TextView[] outActionBtn) {
        LinearLayout card = column(c);
        card.setGravity(Gravity.CENTER);
        card.setBackground(roundStroke(c, SURFACE, 20, SEPARATOR, 1f));
        padding(card, 38, 32, 38, 32);

        if (iconType >= 0) {
            int circlePx = dp(c, 54);
            FrameLayout badge = new FrameLayout(c);
            badge.setBackground(roundStroke(c, TINT_PRIMARY, 100, 0x44FF6699, 1f));
            IconView iv = new IconView(c, iconType, 25);
            iv.setColor(BILI_PINK);
            badge.addView(iv, new FrameLayout.LayoutParams(dp(c, 25), dp(c, 25), Gravity.CENTER));
            card.addView(badge, margin(circlePx, circlePx, 0, 0, 0, dp(c, 16)));
        }

        TextView titleTv = bold(c, title, 18.5f, TEXT);
        titleTv.setGravity(Gravity.CENTER);
        card.addView(titleTv, lp(-2, -2));

        if (desc != null && !desc.isEmpty()) {
            TextView descTv = text(c, desc, 13f, TEXT_3, false);
            descTv.setGravity(Gravity.CENTER);
            descTv.setMaxWidth(dp(c, 390));
            card.addView(descTv, margin(-2, -2, 0, dp(c, 8), 0, dp(c, actionLabel != null ? 20 : 0)));
        }

        if (actionLabel != null && !actionLabel.isEmpty()) {
            TextView btn = action(c, actionLabel, actionIcon, true);
            btn.setMinHeight(dp(c, 42));
            btn.setMinWidth(dp(c, 168));
            padding(btn, 22, 0, 22, 0);
            if (onAction != null) btn.setOnClickListener(v -> onAction.run());
            card.addView(btn, lp(-2, dp(c, 42)));
            if (outActionBtn != null && outActionBtn.length > 0) outActionBtn[0] = btn;
        }
        return card;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBaselineAligned(false);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams margin(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static void padding(View v, float l, float t, float r, float b) {
        v.setPadding(dp(v, l), dp(v, t), dp(v, r), dp(v, b));
    }
}

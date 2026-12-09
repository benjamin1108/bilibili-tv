package tv.bilibili.lite.ui.widget;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;

/**
 * 大屏原生确认框与一级/二级列表选择框（支持遥控器返回键防误触与焦点归位）。
 */
public final class TvDialog {
    public interface Pick { void pick(int index); }

    private TvDialog() {}

    public static Dialog confirm(Activity host, String title, String message,
                                 String actionLabel, Runnable onConfirm) {
        Dialog d = new Dialog(host);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = Ui.column(host);
        Ui.padding(panel, 28, 24, 28, 24);
        panel.setBackground(Ui.roundStroke(host, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        panel.addView(Ui.bold(host, title, 20, Ui.TEXT), Ui.lp(-1, -2));
        if (message != null && !message.isEmpty()) {
            panel.addView(Ui.text(host, message, 14.5f, Ui.TEXT_2, false),
                    Ui.margin(-1, -2, 0, Ui.dp(host, 12), 0, 0));
        }
        LinearLayout actions = Ui.row(host);
        actions.setGravity(Gravity.RIGHT);
        panel.addView(actions, Ui.margin(-1, -2, 0, Ui.dp(host, 24), 0, 0));

        TextView cancel = Ui.action(host, "取消", -1, false);
        cancel.setOnClickListener(v -> d.dismiss());
        actions.addView(cancel, Ui.lp(-2, Ui.dp(host, 44)));

        TextView ok = Ui.action(host, actionLabel, -1, true);
        ok.setOnClickListener(v -> {
            d.dismiss();
            if (onConfirm != null) onConfirm.run();
        });
        actions.addView(ok, Ui.margin(-2, Ui.dp(host, 44), Ui.dp(host, 14), 0, 0, 0));

        d.setContentView(panel);
        Ui.popIn(panel);
        d.setCanceledOnTouchOutside(false);
        Ui.closeOnBack(d);
        d.show();
        styleWindow(host, d, 480);
        cancel.requestFocus();
        return d;
    }

    public static Dialog choose(Activity host, String title, String hint, String[] options,
                                int selected, View returnFocus, Pick pick) {
        return options(host, title, hint, options, selected, Math.max(0, selected), returnFocus, pick);
    }

    public static Dialog options(Activity host, String title, String hint, String[] options,
                                 int selected, int focusIndex, View returnFocus, Pick pick) {
        Dialog d = new Dialog(host);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = Ui.column(host);
        Ui.padding(panel, 24, 20, 24, 18);
        panel.setBackground(Ui.roundStroke(host, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        panel.addView(Ui.bold(host, title, 19.5f, Ui.TEXT), Ui.lp(-1, -2));
        if (hint != null && !hint.isEmpty()) {
            panel.addView(Ui.text(host, hint, 12.5f, Ui.TEXT_3, false),
                    Ui.margin(-1, -2, 0, Ui.dp(host, 6), 0, 0));
        }

        ScrollView scroll = new FocusScrollView(host);
        LinearLayout list = Ui.column(host);
        Ui.padding(list, 0, 12, 0, 4);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));

        final boolean[] pickedFlag = {false};
        View targetFocus = null;
        int wantFocus = options.length == 0 ? 0 : Math.max(0, Math.min(options.length - 1, focusIndex));
        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            final boolean isSelected = (i == selected);
            String[] parts = options[i].split("\t", 2);
            final boolean isParent = parts.length > 1;

            LinearLayout row = Ui.row(host);
            row.setFocusable(true);
            row.setClickable(true);
            Ui.disableDefaultHighlight(row);
            Ui.padding(row, 16, 0, 14, 0);

            final TextView label = Ui.text(host, parts[0], 15.5f, Ui.TEXT, isSelected);
            row.addView(label, Ui.lp(0, -2, 1f));

            final TextView val = isParent ? Ui.text(host, parts[1], 14f, Ui.TEXT_3, false) : null;
            if (val != null) {
                row.addView(val, Ui.margin(-2, -2, 0, 0, Ui.dp(host, 8), 0));
            }
            final IconView mark = new IconView(host,
                    isParent ? IconView.CHEVRON_RIGHT : IconView.CHECK, isParent ? 15 : 17);
            mark.setVisibility(isParent || isSelected ? View.VISIBLE : View.INVISIBLE);
            row.addView(mark, Ui.lp(Ui.dp(host, 18), Ui.dp(host, 18)));

            Runnable repaint = () -> {
                boolean f = row.hasFocus();
                row.setBackground(f ? Ui.round(host, Ui.FOCUS_FILL, 12)
                        : (isSelected ? Ui.round(host, Ui.TINT_PRIMARY, 12) : null));
                int fg = f ? Ui.ON_FOCUS : (isSelected ? Ui.ACCENT_TEXT : Ui.TEXT);
                label.setTextColor(fg);
                label.setTypeface(Typeface.defaultFromStyle(f || isSelected ? Typeface.BOLD : Typeface.NORMAL));
                mark.setColor(f ? Ui.ON_FOCUS : (isParent ? Ui.TEXT_3 : fg));
                if (val != null) val.setTextColor(f ? Ui.ON_FOCUS : Ui.TEXT_2);
            };
            repaint.run();
            row.setOnFocusChangeListener((v, f) -> repaint.run());
            row.setOnClickListener(v -> {
                pickedFlag[0] = true;
                d.dismiss();
                if (pick != null) pick.pick(idx);
            });
            list.addView(row, Ui.margin(-1, Ui.dp(host, 46), 0, 0, 0, Ui.dp(host, 4)));
            if (i == wantFocus) targetFocus = row;
        }

        int maxH = host.getResources().getDisplayMetrics().heightPixels - Ui.dp(host, 160);
        panel.addView(scroll, Ui.lp(-1, Math.min(maxH, Ui.dp(host, 20 + options.length * 50))));
        d.setContentView(panel);
        Ui.popIn(panel);
        Ui.closeOnBack(d);
        d.setOnDismissListener(di -> {
            if (!pickedFlag[0] && returnFocus != null) {
                returnFocus.post(returnFocus::requestFocus);
            }
        });
        d.show();
        styleWindow(host, d, 460);
        if (targetFocus != null) targetFocus.requestFocus();
        return d;
    }

    private static void styleWindow(Activity host, Dialog d, int widthDp) {
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int maxW = host.getResources().getDisplayMetrics().widthPixels - Ui.dp(host, 48);
            w.setLayout(Math.min(Ui.dp(host, widthDp), maxW), -2);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.6f);
        }
    }
}

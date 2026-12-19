package tv.bilibili.lite.update;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.ui.Ui;

/** 在同一个窗口切换检查、下载与重试，保留弹窗下的遥控器焦点。 */
final class UpdateDialog extends Dialog {
    private final TextView title;
    private final TextView body;
    private final TextView cancel;
    private final TextView action;
    private final ProgressBar progress;

    UpdateDialog(Activity host) {
        super(host);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = Ui.column(host);
        Ui.padding(panel, 26, 24, 26, 24);
        panel.setBackground(Ui.roundStroke(host, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        title = Ui.bold(host, "", 20, Ui.TEXT);
        panel.addView(title, Ui.lp(-1, -2));
        body = Ui.ellipsis(host, "", 14, Ui.TEXT_2, 6);
        body.setLineSpacing(Ui.dp(host, 3), 1f);
        panel.addView(body, Ui.margin(-1, -2, 0, Ui.dp(host, 12), 0, 0));
        progress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.PRIMARY));
        progress.setIndeterminateTintList(ColorStateList.valueOf(Ui.PRIMARY));
        panel.addView(progress, Ui.margin(-1, Ui.dp(host, 10), 0, Ui.dp(host, 16), 0, 0));
        LinearLayout buttons = Ui.row(host);
        buttons.setGravity(Gravity.END);
        cancel = Ui.action(host, "取消", -1, false);
        cancel.setOnClickListener(v -> dismiss());
        buttons.addView(cancel, Ui.lp(-2, Ui.dp(host, 44)));
        action = Ui.action(host, "", -1, true);
        buttons.addView(action, Ui.margin(-2, Ui.dp(host, 44), Ui.dp(host, 12), 0, 0, 0));
        panel.addView(buttons, Ui.margin(-1, -2, 0, Ui.dp(host, 20), 0, 0));
        setContentView(panel);
        setCanceledOnTouchOutside(false);
        Ui.closeOnBack(this);
        show();
        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.6f);
            w.setLayout(Math.min(Ui.dp(host, 480),
                    host.getResources().getDisplayMetrics().widthPixels - Ui.dp(host, 48)), -2);
        }
        Ui.popIn(panel);
    }

    void screen(String heading, String message, String secondary, String primary, Runnable run) {
        title.setText(heading);
        body.setText(message);
        cancel.setText(secondary);
        action.setVisibility(run == null ? View.GONE : View.VISIBLE);
        action.setText(primary);
        action.setOnClickListener(run == null ? null : v -> run.run());
        progress.setVisibility(View.GONE);
        Ui.forceFocus(run == null ? cancel : action);
    }

    void busy(String heading, String message) {
        screen(heading, message, "取消", "", null);
        progress.setIndeterminate(true);
        progress.setVisibility(View.VISIBLE);
    }

    void progress(int percent) {
        progress.setIndeterminate(false);
        progress.setProgress(percent);
        body.setText(percent == 100 ? "正在校验安装包并准备安装…" : "正在下载更新包  " + percent + "%");
    }
}

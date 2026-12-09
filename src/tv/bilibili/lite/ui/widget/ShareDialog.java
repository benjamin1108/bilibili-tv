package tv.bilibili.lite.ui.widget;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.util.Images;

/**
 * 手机扫码分享弹窗（本地生成 B 站原链接二维码，微信或手机 B 站扫一扫直达）。
 */
public final class ShareDialog {
    private ShareDialog() {}

    public static void show(Activity host, String title, String shareUrl, String subtitle) {
        if (host == null || shareUrl == null || shareUrl.isEmpty()) return;
        Dialog d = new Dialog(host);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout panel = Ui.column(host);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.padding(panel, 28, 24, 28, 22);
        panel.setBackground(Ui.roundStroke(host, Ui.SURFACE, 20, Ui.SEPARATOR, 1f));

        panel.addView(Ui.bold(host, "手机扫码在 B 站打开 / 分享", 18.5f, Ui.TEXT));
        if (title != null && !title.isEmpty()) {
            TextView tv = Ui.ellipsis(host, title, 13.5f, Ui.TEXT_2, 2);
            tv.setGravity(Gravity.CENTER);
            panel.addView(tv, Ui.margin(-1, -2, 0, Ui.dp(host, 8), 0, Ui.dp(host, 14)));
        }

        int qrPx = Ui.dp(host, 176);
        Bitmap qr = Images.qr(shareUrl, qrPx);
        FrameLayout qrBox = new FrameLayout(host);
        qrBox.setBackground(Ui.round(host, Color.WHITE, 14));
        Ui.padding(qrBox, 10, 10, 10, 10);
        ImageView iv = new ImageView(host);
        if (qr != null) iv.setImageBitmap(qr);
        qrBox.addView(iv, new FrameLayout.LayoutParams(qrPx, qrPx));
        panel.addView(qrBox, Ui.margin(-2, -2, 0, Ui.dp(host, 4), 0, Ui.dp(host, 12)));

        panel.addView(Ui.text(host, subtitle != null && !subtitle.isEmpty()
                ? subtitle : shareUrl, 12f, Ui.ACCENT_TEXT, true));

        TextView close = Ui.action(host, "关闭", -1, true);
        close.setOnClickListener(v -> d.dismiss());
        panel.addView(close, Ui.margin(-2, Ui.dp(host, 42), 0, Ui.dp(host, 16), 0, 0));

        d.setContentView(panel);
        Ui.popIn(panel);
        Ui.closeOnBack(d);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Ui.dp(host, 400), -2);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.6f);
        }
        close.requestFocus();
    }
}

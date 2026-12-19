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
 * 手机扫码分享 / 局域网手机助手二维码弹窗（全元素严格水平居中排版）。
 */
public final class ShareDialog {
    private ShareDialog() {}

    public static Dialog show(Activity host, String title, String shareUrl, String subtitle) {
        if (host == null || shareUrl == null || shareUrl.isEmpty()) return null;
        Dialog d = new Dialog(host);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout panel = Ui.column(host);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.padding(panel, 28, 24, 28, 22);
        panel.setBackground(Ui.roundStroke(host, Ui.SURFACE, 20, Ui.SEPARATOR, 1f));

        boolean isLanHelper = shareUrl.contains(":8899") || shareUrl.contains(":890");
        TextView head = Ui.bold(host, isLanHelper ? "手机扫码输入 & 链接投屏" : "手机扫码在 B 站打开 / 分享", 18.5f, Ui.TEXT);
        head.setGravity(Gravity.CENTER);
        panel.addView(head, Ui.lp(-2, -2));

        if (title != null && !title.isEmpty()) {
            TextView tv = Ui.ellipsis(host, title, 13f, Ui.TEXT_2, 2);
            tv.setGravity(Gravity.CENTER);
            panel.addView(tv, Ui.margin(-1, -2, 0, Ui.dp(host, 8), 0, Ui.dp(host, 14)));
        }

        int qrPx = Ui.dp(host, 176);
        int boxPx = qrPx + Ui.dp(host, 20);
        Bitmap qr = Images.qr(shareUrl, qrPx);
        FrameLayout qrBox = new FrameLayout(host);
        qrBox.setBackground(Ui.round(host, Color.WHITE, 14));
        ImageView iv = new ImageView(host);
        if (qr != null) iv.setImageBitmap(qr);
        qrBox.addView(iv, new FrameLayout.LayoutParams(qrPx, qrPx, Gravity.CENTER));
        panel.addView(qrBox, Ui.margin(boxPx, boxPx, 0, Ui.dp(host, 4), 0, Ui.dp(host, 12)));

        TextView urlTv = Ui.text(host, subtitle != null && !subtitle.isEmpty()
                ? subtitle : shareUrl, 12.5f, Ui.ACCENT_TEXT, true);
        urlTv.setGravity(Gravity.CENTER);
        panel.addView(urlTv, Ui.lp(-2, -2));

        TextView close = Ui.action(host, "关闭", -1, true);
        close.setMinWidth(Ui.dp(host, 124));
        close.setMinHeight(Ui.dp(host, 40));
        close.setOnClickListener(v -> d.dismiss());
        panel.addView(close, Ui.margin(-2, Ui.dp(host, 40), 0, Ui.dp(host, 16), 0, 0));

        d.setContentView(panel);
        Ui.popIn(panel);
        Ui.closeOnBack(d);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Ui.dp(host, 412), -2);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.62f);
        }
        Ui.forceFocus(close);
        return d;
    }
}

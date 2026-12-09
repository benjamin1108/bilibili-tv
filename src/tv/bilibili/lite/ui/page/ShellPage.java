package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.widget.FrameLayout;

/**
 * 主界面各顶部分区页基类。
 */
public abstract class ShellPage extends FrameLayout {
    protected final ShellHost host;

    protected ShellPage(Context context, ShellHost host) {
        super(context);
        this.host = host;
    }

    public void onShow() {}
    public void onHide() {}
    public void refresh() {}
    public abstract boolean focusFirst();
}

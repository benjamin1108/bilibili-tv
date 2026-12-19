package tv.bilibili.lite.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import android.widget.LinearLayout;

/**
 * 纯矢量图标视图（24×24 网格实时绘制，零位图锯齿）。
 */
public final class IconView extends View {
    public static final int HOME = 0, SEARCH = 1, USER = 2, PLAY = 3, PAUSE = 4,
            THUMB_UP = 5, COIN = 6, STAR = 7, DANMAKU_ON = 8, DANMAKU_OFF = 9,
            COMMENT = 10, QUALITY = 11, SPEED = 12, EPISODES = 13, REFRESH = 14,
            LIVE = 15, BANGUMI = 16, HOT = 17, DYNAMIC = 18, SHARE = 19,
            SETTING = 20, CHECK = 21, CHEVRON_RIGHT = 22, BACK = 23, PLUS = 24,
            TRASH = 25, REWIND = 26, FAST_FORWARD = 27, HISTORY = 28, BACKSPACE = 29;

    private final IconDrawable icon;

    public IconView(Context c, int type, int sizeDp) {
        super(c);
        icon = new IconDrawable(type, Ui.TEXT_2);
        int px = Ui.dp(c, sizeDp);
        setLayoutParams(new LinearLayout.LayoutParams(px, px));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setColor(int color) { icon.setColor(color); invalidate(); }
    public void setType(int type) { icon.setType(type); invalidate(); }
    public void setFilled(boolean filled) { icon.setFilled(filled); invalidate(); }

    @Override
    protected void onDraw(Canvas canvas) {
        icon.setBounds(0, 0, getWidth(), getHeight());
        icon.draw(canvas);
    }
}

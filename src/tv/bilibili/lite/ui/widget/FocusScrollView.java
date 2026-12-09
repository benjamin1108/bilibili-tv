package tv.bilibili.lite.ui.widget;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.widget.ScrollView;

import tv.bilibili.lite.ui.Ui;

/**
 * 遥控器焦点平滑滚入视窗容器 + 触底预加载回调。
 */
public class FocusScrollView extends ScrollView {
    private Runnable onNearBottom;

    public FocusScrollView(Context context) {
        super(context);
        setSmoothScrollingEnabled(true);
        setVerticalScrollBarEnabled(false);
        setClipToPadding(false);
    }

    public void setOnNearBottom(Runnable listener) {
        this.onNearBottom = listener;
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        checkNearBottom();
    }

    public void checkNearBottom() {
        if (onNearBottom == null || getChildCount() == 0 || getHeight() <= 0) return;
        View content = getChildAt(0);
        if (content.getHeight() <= 0) return;
        int remaining = content.getBottom() - (getScrollY() + getHeight());
        if (remaining <= Ui.dp(getContext(), 420)) {
            onNearBottom.run();
        }
    }

    @Override
    protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
        return 0;
    }

    @Override
    public void requestChildFocus(View child, View focused) {
        super.requestChildFocus(child, focused);
        if (focused != null) {
            post(() -> scrollFocusedChildIntoView(focused));
        }
    }

    public void scrollFocusedChildIntoView(View focused) {
        if (focused == null || !isDescendant(focused)) return;
        Rect rect = new Rect(0, 0, focused.getWidth(), focused.getHeight());
        offsetDescendantRectToMyCoords(focused, rect);
        rect.top -= Ui.dp(getContext(), 28);
        rect.bottom += Ui.dp(getContext(), 28);
        int delta = super.computeScrollDeltaToGetChildRectOnScreen(rect);
        if (delta != 0) smoothScrollBy(0, delta);
    }

    private boolean isDescendant(View view) {
        View cur = view;
        while (cur != null && cur != this) {
            if (!(cur.getParent() instanceof View)) return false;
            cur = (View) cur.getParent();
        }
        return cur == this;
    }
}

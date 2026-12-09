package tv.bilibili.lite.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import tv.bilibili.lite.ui.Ui;

/**
 * 硬件加速圆角裁切容器 + 严格同心高亮聚焦环（EVEN_ODD 双圆角差集，四角不留黑缝）。
 */
public final class RoundFrame extends FrameLayout {
    private final float radiusPx;
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path ringPath = new Path();
    private boolean showRing;
    private int ringColor;
    private float ringWidthPx;

    public RoundFrame(Context context, float radiusDp) {
        super(context);
        this.radiusPx = Ui.dp(context, radiusDp);
        setWillNotDraw(false);
        ringPaint.setStyle(Paint.Style.FILL);
        if (Build.VERSION.SDK_INT >= 21) {
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                }
            });
        }
    }

    public void setRing(boolean show, int color, float widthDp) {
        this.showRing = show;
        this.ringColor = color;
        this.ringWidthPx = Ui.dp(getContext(), widthDp);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clipPath.reset();
        clipPath.addRoundRect(new RectF(0, 0, w, h), radiusPx, radiusPx, Path.Direction.CW);
    }

    @Override
    public void draw(Canvas canvas) {
        if (Build.VERSION.SDK_INT < 21) {
            int save = canvas.save();
            canvas.clipPath(clipPath);
            super.draw(canvas);
            canvas.restoreToCount(save);
        } else {
            super.draw(canvas);
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (showRing && ringWidthPx > 0 && getWidth() > 0 && getHeight() > 0) {
            ringPath.reset();
            ringPath.setFillType(Path.FillType.EVEN_ODD);
            RectF outer = new RectF(0, 0, getWidth(), getHeight());
            ringPath.addRoundRect(outer, radiusPx, radiusPx, Path.Direction.CW);
            float inR = Math.max(0f, radiusPx - ringWidthPx);
            RectF inner = new RectF(ringWidthPx, ringWidthPx,
                    getWidth() - ringWidthPx, getHeight() - ringWidthPx);
            ringPath.addRoundRect(inner, inR, inR, Path.Direction.CW);
            ringPaint.setColor(ringColor);
            canvas.drawPath(ringPath, ringPaint);
        }
    }
}

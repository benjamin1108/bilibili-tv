package tv.bilibili.lite.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.View;

/**
 * 电视可聚焦进度条（遥控器焦点落在进度条上时按 ← / → 精细拖拽跳转，带缓冲进度与樱花粉高亮圆点）。
 */
public final class SeekLine extends View {
    public interface OnSeek {
        void onStepSeek(int deltaSeconds);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bufferPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private long positionMs;
    private long bufferedMs;
    private long durationMs;
    private OnSeek onSeek;

    public SeekLine(Context c) {
        super(c);
        setFocusable(true);
        setClickable(true);
        Ui.disableDefaultHighlight(this);
        trackPaint.setColor(0x38FFFFFF);
        bufferPaint.setColor(0x66FFFFFF);
        progressPaint.setColor(Ui.BILI_PINK);
        thumbPaint.setColor(0xFFFFFFFF);
        setOnFocusChangeListener((v, has) -> invalidate());
    }

    public void setOnSeek(OnSeek onSeek) {
        this.onSeek = onSeek;
    }

    public void update(long posMs, long bufMs, long durMs) {
        this.positionMs = Math.max(0L, posMs);
        this.bufferedMs = Math.max(0L, bufMs);
        this.durationMs = Math.max(0L, durMs);
        invalidate();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            int step = event.getRepeatCount() > 3 ? -30 : -10;
            if (onSeek != null) onSeek.onStepSeek(step);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int step = event.getRepeatCount() > 3 ? 30 : 10;
            if (onSeek != null) onSeek.onStepSeek(step);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        boolean focused = hasFocus();
        float padX = Ui.dp(getContext(), 10);
        float availW = Math.max(1f, w - padX * 2f);
        float barH = Ui.dp(getContext(), focused ? 7f : 4.5f);
        float cy = h / 2f;
        float r = barH / 2f;

        rect.set(padX, cy - r, padX + availW, cy + r);
        canvas.drawRoundRect(rect, r, r, trackPaint);

        if (durationMs > 0) {
            float bufRatio = Math.min(1f, (float) bufferedMs / durationMs);
            rect.set(padX, cy - r, padX + availW * bufRatio, cy + r);
            canvas.drawRoundRect(rect, r, r, bufferPaint);

            float posRatio = Math.min(1f, (float) positionMs / durationMs);
            float px = padX + availW * posRatio;
            rect.set(padX, cy - r, px, cy + r);
            canvas.drawRoundRect(rect, r, r, progressPaint);

            float thumbR = Ui.dp(getContext(), focused ? 8.5f : 5.5f);
            if (focused) {
                progressPaint.setAlpha(90);
                canvas.drawCircle(px, cy, thumbR * 1.6f, progressPaint);
                progressPaint.setAlpha(255);
            }
            thumbPaint.setColor(focused ? Ui.BILI_PINK : 0xFFFFFFFF);
            canvas.drawCircle(px, cy, thumbR, thumbPaint);
        }
    }
}

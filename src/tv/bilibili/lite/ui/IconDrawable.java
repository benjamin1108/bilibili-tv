package tv.bilibili.lite.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 24×24 纯 Canvas 矢量图标绘制引擎（包含 B 站特色点赞、硬币、收藏星、小电视番剧、弹幕开关等图标）。
 */
public final class IconDrawable extends Drawable {
    private static final float STROKE = 1.85f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final CornerPathEffect soft = new CornerPathEffect(1.5f);
    private int type;
    private int color;
    private boolean filled;

    public IconDrawable(int type, int color) {
        this.type = type;
        this.color = color;
    }

    public void setColor(int c) { color = c; invalidateSelf(); }
    public void setType(int t) { type = t; invalidateSelf(); }
    public void setFilled(boolean f) { filled = f; invalidateSelf(); }

    private void stroke() {
        paint.setStyle(Paint.Style.STROKE);
        paint.setPathEffect(null);
    }

    private void fill() {
        paint.setStyle(Paint.Style.FILL);
        paint.setPathEffect(soft);
    }

    private void flush(Canvas c) {
        c.drawPath(path, paint);
        path.reset();
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        int save = canvas.save();
        float size = Math.min(b.width(), b.height());
        canvas.translate(b.left + (b.width() - size) / 2f, b.top + (b.height() - size) / 2f);
        float sc = size / 24f;
        canvas.scale(sc, sc);

        paint.setColor(color);
        paint.setStrokeWidth(STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        stroke();
        path.reset();

        switch (type) {
            case IconView.BACKSPACE:
                path.moveTo(2, 12); path.lineTo(8, 5); path.lineTo(22, 5);
                path.lineTo(22, 19); path.lineTo(8, 19); path.close();
                path.moveTo(11, 9); path.lineTo(17, 15);
                path.moveTo(11, 15); path.lineTo(17, 9);
                break;
            case IconView.HOME:
                path.moveTo(3.5f, 10.5f); path.lineTo(12f, 3.8f); path.lineTo(20.5f, 10.5f);
                path.lineTo(20.5f, 19.5f); path.lineTo(14.5f, 19.5f); path.lineTo(14.5f, 14.5f);
                path.lineTo(9.5f, 14.5f); path.lineTo(9.5f, 19.5f); path.lineTo(3.5f, 19.5f);
                path.close();
                if (filled) fill();
                break;
            case IconView.SEARCH:
                path.addCircle(10.6f, 10.6f, 6.6f, Path.Direction.CW);
                path.moveTo(15.6f, 15.6f); path.lineTo(20.4f, 20.4f);
                break;
            case IconView.USER:
                path.addCircle(12f, 8.2f, 3.8f, Path.Direction.CW);
                path.moveTo(4.8f, 20.2f);
                path.cubicTo(4.8f, 16.2f, 8f, 13.8f, 12f, 13.8f);
                path.cubicTo(16f, 13.8f, 19.2f, 16.2f, 19.2f, 20.2f);
                break;
            case IconView.PLAY:
                path.moveTo(7f, 4.8f); path.lineTo(19.2f, 12f); path.lineTo(7f, 19.2f); path.close();
                fill();
                break;
            case IconView.PAUSE:
                path.addRoundRect(new RectF(6.2f, 4.8f, 10.4f, 19.2f), 1.6f, 1.6f, Path.Direction.CW);
                path.addRoundRect(new RectF(13.6f, 4.8f, 17.8f, 19.2f), 1.6f, 1.6f, Path.Direction.CW);
                fill();
                break;
            case IconView.THUMB_UP:
                path.addRoundRect(new RectF(3.5f, 10.8f, 7.3f, 19.8f), 1.2f, 1.2f, Path.Direction.CW);
                path.moveTo(7.3f, 11.5f); path.lineTo(11.2f, 4.5f);
                path.quadTo(13.2f, 4.5f, 13.2f, 6.8f); path.lineTo(12.6f, 10.2f);
                path.lineTo(18.5f, 10.2f); path.quadTo(20.4f, 10.5f, 19.8f, 13f);
                path.lineTo(18.4f, 18.4f); path.quadTo(18f, 19.8f, 16.2f, 19.8f);
                path.lineTo(7.3f, 19.8f);
                if (filled) fill();
                break;
            case IconView.COIN:
                path.addCircle(12f, 12f, 8.6f, Path.Direction.CW);
                flush(canvas);
                path.moveTo(8.5f, 9.2f); path.lineTo(15.5f, 9.2f);
                path.moveTo(12f, 7.2f); path.lineTo(12f, 17f);
                path.addRoundRect(new RectF(8.6f, 11.6f, 15.4f, 15.6f), 1.2f, 1.2f, Path.Direction.CW);
                break;
            case IconView.STAR:
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + i * Math.PI / 5;
                    float r = (i % 2 == 0) ? 9.2f : 4.4f;
                    float x = 12f + r * (float) Math.cos(a);
                    float y = 12.4f + r * (float) Math.sin(a);
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                path.close();
                if (filled) fill();
                break;
            case IconView.DANMAKU_ON:
            case IconView.DANMAKU_OFF:
                path.addRoundRect(new RectF(3f, 5f, 21f, 19f), 3.2f, 3.2f, Path.Direction.CW);
                path.moveTo(6.8f, 9.5f); path.lineTo(13.5f, 9.5f);
                path.moveTo(10.2f, 14.2f); path.lineTo(17.2f, 14.2f);
                if (type == IconView.DANMAKU_OFF) {
                    path.moveTo(4.2f, 19.8f); path.lineTo(19.8f, 4.2f);
                }
                break;
            case IconView.COMMENT:
                path.addRoundRect(new RectF(3.2f, 4.2f, 20.8f, 17.2f), 5f, 5f, Path.Direction.CW);
                path.moveTo(7.5f, 17.2f); path.lineTo(5.8f, 20.4f); path.lineTo(11f, 17.2f);
                flush(canvas);
                fill();
                path.addCircle(8.5f, 10.7f, 1.2f, Path.Direction.CW);
                path.addCircle(12f, 10.7f, 1.2f, Path.Direction.CW);
                path.addCircle(15.5f, 10.7f, 1.2f, Path.Direction.CW);
                break;
            case IconView.QUALITY:
                path.addRoundRect(new RectF(3.2f, 5.4f, 20.8f, 18.6f), 3f, 3f, Path.Direction.CW);
                path.moveTo(7.4f, 9.4f); path.lineTo(7.4f, 14.6f);
                path.moveTo(10.8f, 9.4f); path.lineTo(10.8f, 14.6f);
                path.moveTo(7.4f, 12f); path.lineTo(10.8f, 12f);
                path.moveTo(14f, 9.4f); path.lineTo(14f, 14.6f);
                path.quadTo(17.4f, 14.6f, 17.4f, 12f); path.quadTo(17.4f, 9.4f, 14f, 9.4f);
                break;
            case IconView.SPEED:
                path.addArc(new RectF(3.5f, 4.5f, 20.5f, 21.5f), 150, 240);
                path.moveTo(12f, 13f); path.lineTo(16.6f, 8.6f);
                break;
            case IconView.EPISODES:
                for (int r = 0; r < 3; r++) {
                    float y = 6.5f + r * 5.5f;
                    path.moveTo(8.6f, y); path.lineTo(20.2f, y);
                }
                flush(canvas);
                fill();
                for (int r = 0; r < 3; r++) {
                    path.addCircle(4.8f, 6.5f + r * 5.5f, 1.3f, Path.Direction.CW);
                }
                break;
            case IconView.REFRESH:
                path.addArc(new RectF(4f, 4f, 20f, 20f), 25, 295);
                path.moveTo(16.2f, 3.8f); path.lineTo(19.6f, 7.6f); path.lineTo(15.2f, 8.4f);
                break;
            case IconView.LIVE:
                path.addCircle(12f, 12f, 2.5f, Path.Direction.CW);
                path.addArc(new RectF(6.5f, 6.5f, 17.5f, 17.5f), 140, 80);
                path.addArc(new RectF(6.5f, 6.5f, 17.5f, 17.5f), -40, 80);
                path.addArc(new RectF(3.2f, 3.2f, 20.8f, 20.8f), 140, 80);
                path.addArc(new RectF(3.2f, 3.2f, 20.8f, 20.8f), -40, 80);
                break;
            case IconView.BANGUMI:
                // Bilibili iconic little TV
                path.moveTo(8f, 3.5f); path.lineTo(10.6f, 6.5f);
                path.moveTo(16f, 3.5f); path.lineTo(13.4f, 6.5f);
                path.addRoundRect(new RectF(3.5f, 6.5f, 20.5f, 18.8f), 3.6f, 3.6f, Path.Direction.CW);
                path.moveTo(8.5f, 11.4f); path.lineTo(10.2f, 12.8f);
                path.moveTo(15.5f, 11.4f); path.lineTo(13.8f, 12.8f);
                break;
            case IconView.HOT:
                path.moveTo(12.5f, 3.2f);
                path.cubicTo(16f, 7f, 19f, 10.5f, 18.5f, 14.8f);
                path.cubicTo(18f, 18.5f, 15.2f, 20.6f, 12f, 20.6f);
                path.cubicTo(8.5f, 20.6f, 5.5f, 18f, 5.5f, 14.2f);
                path.cubicTo(5.5f, 11.2f, 7.5f, 9f, 9.2f, 7.6f);
                path.cubicTo(9.2f, 10f, 10.8f, 11f, 12.5f, 3.2f);
                break;
            case IconView.DYNAMIC:
                path.addCircle(12f, 12f, 3f, Path.Direction.CW);
                for (int k = 0; k < 4; k++) {
                    double a = k * Math.PI / 2;
                    float x = 12f + 7.5f * (float) Math.cos(a);
                    float y = 12f + 7.5f * (float) Math.sin(a);
                    path.moveTo(12f + 3.2f * (float) Math.cos(a), 12f + 3.2f * (float) Math.sin(a));
                    path.lineTo(x, y);
                }
                break;
            case IconView.SHARE:
                path.addCircle(17.5f, 6f, 2.5f, Path.Direction.CW);
                path.addCircle(6.5f, 12f, 2.5f, Path.Direction.CW);
                path.addCircle(17.5f, 18f, 2.5f, Path.Direction.CW);
                path.moveTo(8.8f, 10.8f); path.lineTo(15.2f, 7.2f);
                path.moveTo(8.8f, 13.2f); path.lineTo(15.2f, 16.8f);
                break;
            case IconView.SETTING:
                path.addCircle(12f, 12f, 3.2f, Path.Direction.CW);
                path.addCircle(12f, 12f, 7.8f, Path.Direction.CW);
                break;
            case IconView.CHECK:
                path.moveTo(5f, 12.5f); path.lineTo(9.8f, 17.2f); path.lineTo(19.2f, 7.2f);
                break;
            case IconView.CHEVRON_RIGHT:
                path.moveTo(9f, 6f); path.lineTo(15f, 12f); path.lineTo(9f, 18f);
                break;
            case IconView.BACK:
                path.moveTo(15f, 5.5f); path.lineTo(8.5f, 12f); path.lineTo(15f, 18.5f);
                break;
            case IconView.PLUS:
                path.moveTo(12f, 5.5f); path.lineTo(12f, 18.5f);
                path.moveTo(5.5f, 12f); path.lineTo(18.5f, 12f);
                break;
            case IconView.TRASH:
                path.moveTo(5f, 7f); path.lineTo(19f, 7f);
                path.moveTo(9.5f, 7f); path.lineTo(9.5f, 4.8f); path.lineTo(14.5f, 4.8f); path.lineTo(14.5f, 7f);
                path.addRoundRect(new RectF(6.8f, 7f, 17.2f, 19.6f), 2f, 2f, Path.Direction.CW);
                break;
            case IconView.REWIND:
                path.moveTo(11.5f, 7f); path.lineTo(5f, 12f); path.lineTo(11.5f, 17f); path.close();
                path.moveTo(18.5f, 7f); path.lineTo(12f, 12f); path.lineTo(18.5f, 17f); path.close();
                fill();
                break;
            case IconView.FAST_FORWARD:
                path.moveTo(5.5f, 7f); path.lineTo(12f, 12f); path.lineTo(5.5f, 17f); path.close();
                path.moveTo(12.5f, 7f); path.lineTo(19f, 12f); path.lineTo(12.5f, 17f); path.close();
                fill();
                break;
            case IconView.HISTORY:
            default:
                path.addCircle(12f, 12f, 8.4f, Path.Direction.CW);
                path.moveTo(12f, 7.4f); path.lineTo(12f, 12.2f); path.lineTo(15.4f, 14.2f);
                break;
        }
        flush(canvas);
        canvas.restoreToCount(save);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

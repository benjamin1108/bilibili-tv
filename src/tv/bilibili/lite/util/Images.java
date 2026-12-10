package tv.bilibili.lite.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.LruCache;
import android.widget.ImageView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.Http;
import tv.bilibili.lite.ui.Ui;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 轻量图片异步加载与 LRU 缓存器（前景可见图优先队列 + 切页瞬时丢弃过期请求 + 独立低优预取池）及本地二维码生成器。
 */
public final class Images {
    private static final ExecutorService IMAGE_POOL = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "bilitv-img");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.setDaemon(true);
        return t;
    });
    private static final ThreadPoolExecutor PREFETCH_POOL = createPrefetchPool();

    private static ThreadPoolExecutor createPrefetchPool() {
        ThreadPoolExecutor tp = new ThreadPoolExecutor(
                2, 2, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16),
                r -> {
                    Thread t = new Thread(r, "bilitv-img-pf");
                    t.setPriority(Thread.MIN_PRIORITY);
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy());
        tp.allowCoreThreadTimeOut(true);
        return tp;
    }
    private static final int MAX_IMAGE_BYTES = 6 * 1024 * 1024;
    private static final int CACHE_BYTES = (int) Math.min(36L * 1024 * 1024,
            Math.max(12L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 7L));

    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null || value.isRecycled() ? 0 : value.getByteCount();
        }
    };

    private Images() {}

    public static void clear() {
        CACHE.evictAll();
    }

    public static long usedBytes() {
        return CACHE.size();
    }

    public static void prefetch(final String rawUrl, final int widthPx) {
        final String url = optimizeBiliImageUrl(rawUrl, widthPx);
        if (url.isEmpty()) return;
        final String key = url + "#" + widthPx + "#0";
        Bitmap cached = CACHE.get(key);
        if (cached != null && !cached.isRecycled()) return;
        PREFETCH_POOL.execute(() -> fetchAndDecode(url, key, widthPx, 0));
    }

    public static void load(final String rawUrl, final ImageView view, final int widthPx, final int radiusPx) {
        String url = optimizeBiliImageUrl(rawUrl, widthPx);
        if (url.isEmpty()) {
            view.setTag(null);
            view.setImageDrawable(null);
            return;
        }
        final String key = url + "#" + widthPx + "#" + radiusPx;
        final Bitmap cached = CACHE.get(key);
        view.setTag(key);
        view.animate().cancel();
        if (cached != null && !cached.isRecycled()) {
            view.setAlpha(1f);
            view.setImageBitmap(cached);
            return;
        }
        view.setImageDrawable(null);
        final String finalUrl = url;
        IMAGE_POOL.execute(() -> {
            // Fast-abort stale queued loads from previous tabs/categories before touching network I/O
            if (!key.equals(view.getTag())) return;
            final Bitmap loaded = fetchAndDecode(finalUrl, key, widthPx, radiusPx);
            Async.ui(() -> {
                if (loaded != null && !loaded.isRecycled() && key.equals(view.getTag())) {
                    view.animate().cancel();
                    if (view.isShown()) {
                        view.setAlpha(0f);
                        view.setImageBitmap(loaded);
                        view.animate().alpha(1f).setDuration(150).setInterpolator(Ui.ease()).start();
                    } else {
                        view.setAlpha(1f);
                        view.setImageBitmap(loaded);
                    }
                }
            });
        });
    }

    private static String optimizeBiliImageUrl(String rawUrl, int widthPx) {
        String u = VideoItem.normalizeUrl(rawUrl);
        if (u.isEmpty()) return "";
        // Add Bilibili CDN server-side thumbnail suffix to save bandwidth & TV RAM if not already sized
        if (u.contains("hdslb.com/bfs/") && !u.contains("@") && (u.endsWith(".jpg") || u.endsWith(".png"))) {
            int w = widthPx > 0 ? Math.min(960, Math.max(240, widthPx)) : 480;
            u = u + "@" + w + "w.jpg";
        }
        return u;
    }

    private static Bitmap fetchAndDecode(String url, String key, int widthPx, int radiusPx) {
        Bitmap cached = CACHE.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", Http.UA);
            c.setRequestProperty("Referer", "https://www.bilibili.com/");
            if (c.getResponseCode() >= 400) return null;
            byte[] data = readBytes(c);
            if (data == null || data.length == 0) return null;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);

            int targetW = widthPx > 0 ? Math.min(widthPx, 960) : 480;
            int sample = 1;
            if (bounds.outWidth > 0) {
                while (bounds.outWidth / (sample * 2) >= targetW) sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            if (radiusPx == 0) {
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bmp != null) {
                if (bmp.getWidth() > targetW) {
                    int h = Math.max(1, bmp.getHeight() * targetW / bmp.getWidth());
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, targetW, h, true);
                    if (scaled != bmp) bmp.recycle();
                    bmp = scaled;
                }
                if (radiusPx != 0) bmp = roundBitmap(bmp, radiusPx);
                CACHE.put(key, bmp);
                return bmp;
            }
        } catch (OutOfMemoryError oom) {
            CACHE.trimToSize(CACHE.size() / 2);
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static byte[] readBytes(HttpURLConnection c) throws Exception {
        try (InputStream is = c.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > MAX_IMAGE_BYTES) return null;
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static Bitmap roundBitmap(Bitmap src, int radiusPx) {
        int w = src.getWidth(), h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        if (radiusPx < 0) {
            canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, paint);
        } else {
            Path path = new Path();
            path.addRoundRect(new RectF(0, 0, w, h), radiusPx, radiusPx, Path.Direction.CW);
            canvas.drawPath(path, paint);
        }
        src.recycle();
        return out;
    }

    public static Bitmap qr(String text, int sizePx) {
        if (text == null || text.isEmpty() || sizePx <= 0) return null;
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.MARGIN, 1);
            QRCodeWriter writer = new QRCodeWriter();
            BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            int[] pixels = new int[sizePx * sizePx];
            for (int y = 0; y < sizePx; y++) {
                int row = y * sizePx;
                for (int x = 0; x < sizePx; x++) {
                    pixels[row + x] = matrix.get(x, y) ? 0xFF111318 : 0xFFFFFFFF;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    public static void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File f : children) {
                if (f.isDirectory()) deleteDir(f);
                else f.delete();
            }
        }
    }
}

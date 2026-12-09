package tv.bilibili.lite.util;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 三级隔离异步调度器：前景交互池、后台静默池（弹幕分片预取/历史上报）、独立扫码登录池。
 */
public final class Async {
    public interface Fn<T> { T run() throws Exception; }
    public interface Cb<T> { void done(T value, Exception error); }

    private static final AtomicInteger FG_SEQ = new AtomicInteger();
    private static final AtomicInteger BG_SEQ = new AtomicInteger();

    private static final ThreadPoolExecutor POOL = createForegroundPool();
    private static final ThreadPoolExecutor BG_POOL = createBackgroundPool();
    private static final ExecutorService LOGIN_POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "bilitv-login");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static ThreadPoolExecutor createForegroundPool() {
        ThreadPoolExecutor tp = new ThreadPoolExecutor(
                8, 8, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "bilitv-io-" + FG_SEQ.incrementAndGet());
                    t.setDaemon(true);
                    t.setPriority(Thread.NORM_PRIORITY);
                    return t;
                });
        tp.allowCoreThreadTimeOut(true);
        return tp;
    }

    private static ThreadPoolExecutor createBackgroundPool() {
        ThreadPoolExecutor tp = new ThreadPoolExecutor(
                3, 3, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                r -> {
                    Thread t = new Thread(r, "bilitv-bg-" + BG_SEQ.incrementAndGet());
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy());
        tp.allowCoreThreadTimeOut(true);
        return tp;
    }

    private Async() {}

    public static <T> void run(final Fn<T> fn, final Cb<T> cb) {
        submit(POOL, fn, cb);
    }

    public static <T> void runBg(final Fn<T> fn, final Cb<T> cb) {
        submit(BG_POOL, fn, cb);
    }

    public static <T> void runLogin(final Fn<T> fn, final Cb<T> cb) {
        submit(LOGIN_POOL, fn, cb);
    }

    private static <T> void submit(final ExecutorService pool, final Fn<T> fn, final Cb<T> cb) {
        pool.execute(() -> {
            T value = null;
            Exception err = null;
            try {
                value = fn.run();
            } catch (Exception e) {
                err = e;
            } catch (Throwable t) {
                err = new RuntimeException(t);
            }
            final T v = value;
            final Exception e = err;
            if (cb != null) {
                MAIN.post(() -> cb.done(v, e));
            }
        });
    }

    public static void ui(Runnable r) {
        MAIN.post(r);
    }

    public static void uiDelayed(Runnable r, long delayMs) {
        MAIN.postDelayed(r, delayMs);
    }

    public static void cancelUi(Runnable r) {
        MAIN.removeCallbacks(r);
    }

    public static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}

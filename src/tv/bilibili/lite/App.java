package tv.bilibili.lite;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import tv.bilibili.lite.net.BiliApi;
import tv.bilibili.lite.util.AccountVault;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Diag;
import tv.bilibili.lite.util.PlaybackMemory;
import tv.bilibili.lite.util.ShareHub;
import tv.bilibili.lite.util.Store;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/**
 * 全局应用单例：初始化接口客户端、多账号保险箱、局域网手机助手、15分钟 WBI 保活及崩溃诊断落盘。
 */
public final class App extends Application {
    private static App instance;
    private static volatile boolean coldStartPicked;

    private Store store;
    private BiliApi api;
    private AccountVault accounts;
    private volatile Activity currentActivity;

    public static App get() { return instance; }
    public Store store() { return store; }
    public BiliApi api() { return api; }
    public AccountVault accounts() { return accounts; }
    public Activity currentActivity() { return currentActivity; }

    public static boolean isColdStartPicked() { return coldStartPicked; }
    public static void markColdStartPicked() { coldStartPicked = true; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Diag.init(this);
        installCrashLogger();

        store = new Store(this);
        api = new BiliApi(this);
        accounts = new AccountVault(this, api, store);
        accounts.syncCurrentSessionToVault();
        PlaybackMemory.hydrateFromHistory(store.localHistory());
        syncCloudHistoryToMemoryAsync();

        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { currentActivity = a; }
            @Override public void onActivityStarted(Activity a) { currentActivity = a; }
            @Override public void onActivityResumed(Activity a) { currentActivity = a; }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {
                if (currentActivity == a) currentActivity = null;
            }
        });

        ShareHub.start(store);
        startSessionHeartbeat();
    }

    public void syncCloudHistoryToMemoryAsync() {
        if (api == null || !api.loggedIn()) return;
        Async.runBg(() -> api.cloudHistory(), (cloud, err) -> {
            if (cloud != null && !cloud.isEmpty()) {
                PlaybackMemory.hydrateFromCloudHistory(cloud);
                Activity act = currentActivity;
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).onPlaybackMemoryHydrated();
                }
            }
        });
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String trace = sw.toString();
                Diag.e("crash", "Uncaught in " + t.getName() + ": " + trace, e);
                File f = new File(getCacheDir(), "last_crash.txt");
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(trace.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    private void startSessionHeartbeat() {
        Thread hb = new Thread(() -> {
            // Immediate background bootstrap for buvid3/buvid4 & WBI keys
            try { api.wbi().ensureMixinKey(); } catch (Throwable ignored) {}
            while (true) {
                try {
                    Thread.sleep(15L * 60L * 1000L);
                    if (!api.isAddingAccount()) {
                        api.fetchSelfProfile();
                        accounts.syncCurrentSessionToVault();
                    }
                } catch (Throwable ignored) {}
            }
        }, "bilitv-heartbeat");
        hb.setDaemon(true);
        hb.start();
    }
}

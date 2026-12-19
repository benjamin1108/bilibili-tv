package tv.bilibili.lite.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

import tv.bilibili.lite.util.Async;

import java.io.InterruptedIOException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** 与主界面同生命周期。只在首页空闲时自动提示，下载必须由用户确认。 */
public final class AppUpdater {
    public interface Home { boolean idle(); }

    private static final String ACCESS_STATE = "update.awaitingAccess";
    private static final long DAY = TimeUnit.DAYS.toMillis(1);
    private final Activity host;
    private final Context app;
    private final Home home;
    private final SharedPreferences prefs;
    private final PackageInfo local;
    private final Runnable startup = this::automatic;
    private final Runnable timeout = this::installTimeout;
    private UpdateDialog dialog;
    private UpdateRelease release;
    private boolean foreground, checking, awaitingAccess;
    private int session = -1;
    private volatile int generation;

    public AppUpdater(Activity host, Home home, Bundle savedState) {
        this.host = host;
        this.home = home;
        app = host.getApplicationContext();
        prefs = app.getSharedPreferences("app_updates", Context.MODE_PRIVATE);
        PackageInfo info = null;
        try {
            info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException ignored) {}
        local = info;
        String saved = savedState == null ? null : savedState.getString(ACCESS_STATE);
        if (saved != null) {
            try {
                release = new UpdateRelease(saved);
                awaitingAccess = local != null && release.code > UpdateInstaller.versionCode(local);
            } catch (UpdateRelease.Problem ignored) {}
        }
    }

    public void resume() {
        foreground = true;
        if (awaitingAccess) {
            awaitingAccess = false;
            prepare();
        } else if (session >= 0) {
            armTimeout();
        } else {
            Async.uiDelayed(startup, 4000);
        }
    }

    public void pause() {
        foreground = false;
        Async.cancelUi(startup);
        Async.cancelUi(timeout);
    }

    public void save(Bundle state) {
        if (awaitingAccess) state.putString(ACCESS_STATE, release.json);
    }

    public void destroy() {
        pause();
        if (dialog != null) dialog.dismiss();
        reset();
    }

    private void reset() {
        generation++;
        checking = false;
        awaitingAccess = false;
        dialog = null;
        release = null;
        Async.cancelUi(timeout);
        UpdateInstaller.abandon(app, session);
        session = -1;
    }

    private UpdateDialog window() {
        if (dialog == null) {
            dialog = new UpdateDialog(host);
            dialog.setOnDismissListener(d -> { if (dialog == d) reset(); });
        }
        return dialog;
    }

    private boolean recent(String key, long period) {
        long elapsed = System.currentTimeMillis() - prefs.getLong(key, 0);
        return elapsed >= 0 && elapsed < period;
    }

    private void automatic() {
        if (!foreground || !home.idle() || local == null || dialog != null || checking
                || !UpdateRelease.PACKAGE.equals(app.getPackageName()) || recent("checked", DAY)) return;
        check();
    }

    public void manual() {
        if (!foreground || session >= 0) return;
        Async.cancelUi(startup);
        if (local == null || !UpdateRelease.PACKAGE.equals(app.getPackageName())) {
            window().screen("无法检查更新", "当前安装包不支持此更新渠道。", "知道了", "", null);
            return;
        }
        window().busy("正在检查更新", "当前版本  v" + local.versionName);
        if (!checking) check();
    }

    private void check() {
        checking = true;
        prefs.edit().putLong("checked", System.currentTimeMillis()).apply();
        int token = ++generation;
        Async.run(UpdateRelease::latest, (latest, error) -> {
            if (token != generation) return;
            checking = false;
            boolean manual = dialog != null;
            if (manual && !dialog.isShowing()) return;
            if (!manual && (!foreground || !home.idle())) return;
            if (error != null) {
                if (manual) dialog.screen("未能检查更新", reason(error, "无法连接 GitHub，请检查网络后重试。"),
                        "关闭", "重试", this::manual);
                return;
            }
            if (latest == null || latest.code <= UpdateInstaller.versionCode(local)) {
                if (manual) dialog.screen(latest == null ? "暂未发布可用更新" : "当前无需更新",
                        "已安装  v" + local.versionName, "知道了", "", null);
                return;
            }
            if (!manual && latest.code == prefs.getInt("offered", -1) && recent("reminded", DAY * 3)) return;
            release = latest;
            prefs.edit().putInt("offered", release.code).putLong("reminded", System.currentTimeMillis()).apply();
            String size = String.format(Locale.ROOT, "%.1f MB", release.size / 1048576.0);
            String details = "当前 v" + local.versionName + "   ·   " + size + "   ·   需在系统中确认安装";
            if (!release.notes.isEmpty()) details += "\n\n" + release.notes;
            window().screen("发现新版本  v" + release.version, details, "稍后提醒", "下载并安装", this::prepare);
        });
    }

    private void prepare() {
        final UpdateRelease update = release;
        int token = ++generation;
        window().busy("正在更新到 v" + update.version, "正在准备安装包…");
        UpdateRelease.Progress progress = new UpdateRelease.Progress() {
            int last = -1;
            @Override public void report(int percent) throws InterruptedIOException {
                if (generation != token) throw new InterruptedIOException();
                if (last == percent) return;
                last = percent;
                Async.ui(() -> { if (token == generation && dialog != null) dialog.progress(percent); });
            }
        };
        Async.run(() -> UpdateInstaller.stage(app, update, progress), (id, error) -> {
            if (generation != token || dialog == null || !dialog.isShowing()) {
                if (id != null) UpdateInstaller.abandon(app, id);
                return;
            }
            if (error != null) {
                retry(reason(error, "无法获取安装包，请检查网络及电视剩余空间。"));
            } else if (id == UpdateInstaller.NEEDS_ACCESS) {
                dialog.screen("需要安装权限", "请在系统设置中允许「哔哩哔哩 TV」安装未知应用。返回后将继续安装。",
                        "稍后提醒", "去设置", this::requestAccess);
            } else if (!foreground) {
                UpdateInstaller.abandon(app, id);
                dialog.screen("安装包已就绪", "更新到 v" + update.version, "稍后提醒", "继续安装", this::prepare);
            } else {
                session = id;
                dialog.busy("准备安装", "请在系统弹窗中确认安装。");
                armTimeout();
                try {
                    UpdateInstaller.commit(app, session, this);
                } catch (RuntimeException e) {
                    installFailed(id, "无法启动系统安装程序。");
                }
            }
        });
    }

    private void requestAccess() {
        awaitingAccess = true;
        try {
            host.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.getPackageName())));
        } catch (RuntimeException e) {
            try {
                host.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
            } catch (RuntimeException ignored) {
                awaitingAccess = false;
                retry("请在电视的安全设置中允许此应用安装未知应用，再返回重试。");
            }
        }
    }

    private void armTimeout() {
        Async.cancelUi(timeout);
        Async.uiDelayed(timeout, 30000);
    }

    private void installTimeout() {
        if (foreground && session >= 0) installFailed(session, "未收到系统安装结果，请检查安装权限后重试。");
    }

    boolean installStatus(int id, int status, Intent callback) {
        if (session != id || dialog == null || !dialog.isShowing()) return false;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = callback.getParcelableExtra(Intent.EXTRA_INTENT);
            if (foreground && confirm != null) {
                try {
                    host.startActivity(confirm);
                    return true;
                } catch (RuntimeException ignored) {}
            }
            installFailed(id, "无法打开系统确认界面，请在电视上重试。");
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            session = -1;
            Async.cancelUi(timeout);
            dialog.screen("更新完成", "重新打开应用即可使用新版本。", "知道了", "", null);
        } else {
            installFailed(id, status == PackageInstaller.STATUS_FAILURE_ABORTED ? "已取消安装。"
                    : status == PackageInstaller.STATUS_FAILURE_STORAGE ? "电视剩余空间不足，请清理后重试。"
                    : "系统未能安装更新，请检查安装权限。");
        }
        return true;
    }

    void installFailed(int id, String message) {
        if (session != id) return;
        session = -1;
        Async.cancelUi(timeout);
        UpdateInstaller.abandon(app, id);
        retry(message);
    }

    private void retry(String message) {
        dialog.screen("未完成更新", message, "稍后提醒", "重试", this::prepare);
    }

    private static String reason(Exception e, String fallback) {
        return e instanceof UpdateRelease.Problem ? e.getMessage() : fallback;
    }
}

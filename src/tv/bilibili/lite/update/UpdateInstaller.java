package tv.bilibili.lite.update;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import tv.bilibili.lite.util.Async;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashSet;

/** 只通过系统安装会话交付应用私有缓存中的完整 APK。 */
public final class UpdateInstaller extends BroadcastReceiver {
    static final int NEEDS_ACCESS = -1;
    private static WeakReference<AppUpdater> waiting = new WeakReference<>(null);

    static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    static void verifyPackage(PackageInfo local, PackageInfo apk, UpdateRelease release)
            throws UpdateRelease.Problem {
        if (apk == null || !UpdateRelease.PACKAGE.equals(local.packageName)
                || !local.packageName.equals(apk.packageName) || versionCode(apk) != release.code
                || !release.version.equals(apk.versionName) || release.code <= versionCode(local)) {
            throw new UpdateRelease.Problem("安装包与应用或版本信息不符，已停止安装。");
        }
        if (!sameSigners(signers(local), signers(apk))) {
            throw new UpdateRelease.Problem("安装包与当前应用签名不一致，无法覆盖安装。请使用同一来源的版本。");
        }
    }

    static boolean sameSigners(Signature[] installed, Signature[] incoming) {
        if (installed == null || incoming == null || installed.length == 0 || installed.length != incoming.length)
            return false;
        HashSet<Signature> signers = new HashSet<>(Arrays.asList(installed));
        return signers.size() == installed.length && !signers.contains(null)
                && signers.equals(new HashSet<>(Arrays.asList(incoming)));
    }

    // 串行处理，避免取消后立即重试时同时读写同一份缓存。
    static synchronized int stage(Context context, UpdateRelease release, UpdateRelease.Progress progress)
            throws Exception {
        progress.report(0);
        File dir = new File(context.getCacheDir(), "app-update");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new UpdateRelease.Problem("无法写入缓存，请检查剩余空间。");
        File apk = new File(dir, release.digest + ".apk");
        File[] old = dir.listFiles();
        if (old != null) {
            for (File file : old) if (!file.equals(apk) || file.length() != release.size) file.delete();
        }
        if (!apk.isFile()) {
            File partial = new File(dir, "download.part");
            try {
                release.download(partial, progress);
                if (!partial.renameTo(apk)) throw new UpdateRelease.Problem("保存安装包失败，请检查剩余空间。");
            } finally {
                partial.delete();
            }
        }
        progress.report(100);
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        try {
            verifyPackage(pm.getPackageInfo(context.getPackageName(), flags),
                    pm.getPackageArchiveInfo(apk.getPath(), flags), release);
            if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) return NEEDS_ACCESS;
            return writeSession(pm.getPackageInstaller(), apk, release, progress);
        } catch (UpdateRelease.Problem invalid) {
            apk.delete();
            throw invalid;
        }
    }

    private static int writeSession(PackageInstaller installer, File apk, UpdateRelease release,
                                    UpdateRelease.Progress progress) throws Exception {
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(UpdateRelease.PACKAGE);
        p.setSize(release.size);
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int id = installer.createSession(p);
        try (PackageInstaller.Session session = installer.openSession(id);
             FileInputStream in = new FileInputStream(apk);
             OutputStream out = session.openWrite("base.apk", 0, release.size)) {
            release.verifyCopy(in, out, ignored -> progress.report(100));
            session.fsync(out);
            return id;
        } catch (Exception e) {
            installer.abandonSession(id);
            throw e;
        }
    }

    static void commit(Context context, int id, AppUpdater owner) {
        waiting = new WeakReference<>(owner);
        // 系统需回填安装状态和确认 Intent；用显式、非导出的接收器限制回调范围。
        Intent callback = new Intent(context, UpdateInstaller.class).putExtra("id", id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent result = PendingIntent.getBroadcast(context, id, callback, flags);
        Async.run(() -> {
            try (PackageInstaller.Session session = context.getPackageManager().getPackageInstaller().openSession(id)) {
                session.commit(result.getIntentSender());
            }
            return true;
        }, (ok, e) -> {
            if (e != null) owner.installFailed(id, "无法启动系统安装程序，请稍后重试。");
        });
    }

    static void abandon(Context context, int id) {
        if (id < 0) return;
        Async.run(() -> {
            context.getPackageManager().getPackageInstaller().abandonSession(id);
            return true;
        }, null);
    }

    @Override public void onReceive(Context context, Intent intent) {
        int id = intent.getIntExtra("id", -1);
        if (id < 0 || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, id) != id) return;
        AppUpdater owner = waiting.get();
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (owner != null && owner.installStatus(id, status, intent)) return;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) abandon(context.getApplicationContext(), id);
    }
}

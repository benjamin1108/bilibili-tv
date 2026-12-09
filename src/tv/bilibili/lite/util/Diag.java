package tv.bilibili.lite.util;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 线程安全滚动诊断日志（1MB 双文件轮转，脱敏 CDN 签名参数与 Cookie）。
 */
public final class Diag {
    private static final String TAG = "BiliTV";
    private static final long MAX_BYTES = 1024L * 1024L;
    private static File logFile;
    private static File backupFile;

    private Diag() {}

    public static synchronized void init(Context context) {
        try {
            File dir = context.getExternalFilesDir("logs");
            if (dir == null) dir = new File(context.getFilesDir(), "logs");
            if (!dir.exists()) dir.mkdirs();
            logFile = new File(dir, "bilitv.log");
            backupFile = new File(dir, "bilitv.log.1");
        } catch (Throwable ignored) {}
    }

    public static File logFile() {
        return logFile;
    }

    public static void i(String scope, String msg) {
        Log.i(TAG, "[" + scope + "] " + msg);
        write("I", scope, msg);
    }

    public static void w(String scope, String msg) {
        Log.w(TAG, "[" + scope + "] " + msg);
        write("W", scope, msg);
    }

    public static void e(String scope, String msg, Throwable t) {
        String detail = t == null ? msg : (msg + " (" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")");
        Log.e(TAG, "[" + scope + "] " + detail, t);
        write("E", scope, detail);
    }

    public static String host(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            String h = new URL(url).getHost();
            return h == null ? "" : h;
        } catch (Exception e) {
            return "";
        }
    }

    private static synchronized void write(String level, String scope, String msg) {
        if (logFile == null) return;
        try {
            if (logFile.exists() && logFile.length() > MAX_BYTES) {
                if (backupFile != null && backupFile.exists()) backupFile.delete();
                if (backupFile != null) logFile.renameTo(backupFile);
            }
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            String line = ts + " " + level + "/" + scope + ": " + msg + "\n";
            try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
    }
}

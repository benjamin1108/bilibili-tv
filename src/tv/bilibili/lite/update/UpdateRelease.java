package tv.bilibili.lite.update;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

/** 固定仓库及发布文件名。清单不能指定下载主机或本地路径。 */
final class UpdateRelease {
    static final String PACKAGE = "tv.bilibili.lite";
    private static final String REPOSITORY = "/benjamin1108/bilibili-tv/releases/";
    private static final String ROOT = "https://github.com" + REPOSITORY;
    private static final int MAX_METADATA = 64 * 1024;
    private static final int MAX_APK = 128 * 1024 * 1024;

    static final class Problem extends IOException {
        Problem(String message) { super(message); }
    }

    interface Progress {
        void report(int percent) throws IOException;
    }

    final String json;
    final int code;
    final String version;
    final String notes;
    final String digest;
    final int size;

    UpdateRelease(String json) throws Problem {
        this.json = json;
        try {
            JSONObject o = new JSONObject(json);
            code = positiveInt(o.opt("versionCode"), 2100000000);
            size = positiveInt(o.opt("size"), MAX_APK);
            version = string(o, "versionName");
            digest = string(o, "sha256");
            notes = string(o, "notes").trim();
            if (!Integer.valueOf(1).equals(o.opt("schema")) || !PACKAGE.equals(o.opt("packageName"))
                    || !version.matches("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}")
                    || !("BilibiliTV-" + version + ".apk").equals(o.opt("apk"))
                    || !digest.matches("[a-f0-9]{64}")) throw new JSONException("release");
        } catch (JSONException e) {
            throw new Problem("更新信息格式不正确，请稍后再试。");
        }
    }

    private static String string(JSONObject o, String key) throws JSONException {
        if (!(o.opt(key) instanceof String)) throw new JSONException(key);
        return o.getString(key);
    }

    private static int positiveInt(Object value, int max) throws JSONException {
        if (!(value instanceof Integer || value instanceof Long)) throw new JSONException("type");
        long n = ((Number) value).longValue();
        if (n < 1 || n > max) throw new JSONException("range");
        return (int) n;
    }

    String url() {
        return ROOT + "download/v" + version + "/BilibiliTV-" + version + ".apk";
    }

    static boolean trusted(URL url) {
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                || (url.getPort() != -1 && url.getPort() != 443)) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        if ("github.com".equals(host)) {
            String path = url.getPath();
            return path.startsWith(REPOSITORY) && !path.contains("..") && !path.contains("%") && !path.contains("\\");
        }
        return "release-assets.githubusercontent.com".equals(host)
                || "objects.githubusercontent.com".equals(host)
                || "github-releases.githubusercontent.com".equals(host);
    }

    private static HttpsURLConnection open(String address, boolean metadata) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop <= 5; hop++) {
            if (!trusted(url)) throw new Problem("更新地址不受信任，已停止下载。");
            HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
            boolean keep = false;
            try {
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(7000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "BilibiliTV-Updater");
                c.setRequestProperty("Accept-Encoding", "identity");
                int status = c.getResponseCode();
                if (status == 200) {
                    keep = true;
                    return c;
                }
                if (metadata && status == 404) return null;
                String next = c.getHeaderField("Location");
                if ((status == 301 || status == 302 || status == 303 || status == 307 || status == 308)
                        && next != null) {
                    url = new URL(url, next);
                    continue;
                }
                throw new Problem("GitHub 暂时无法提供更新（" + status + "），请稍后重试。");
            } finally {
                if (!keep) c.disconnect();
            }
        }
        throw new Problem("更新地址跳转次数过多，请稍后重试。");
    }

    static UpdateRelease latest() throws IOException {
        HttpsURLConnection c = open(ROOT + "latest/download/update.json", true);
        if (c == null) return null;
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] bytes = new byte[4096];
            int n;
            while ((n = in.read(bytes)) != -1) {
                if (buffer.size() + n > MAX_METADATA) throw new Problem("更新信息超出大小限制。");
                buffer.write(bytes, 0, n);
            }
            return new UpdateRelease(buffer.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }

    void download(File target, Progress progress) throws Exception {
        HttpsURLConnection c = open(url(), false);
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(target)) {
            if (c.getContentLength() >= 0 && c.getContentLength() != size)
                throw new Problem("安装包大小与发布信息不符，已停止下载。");
            verifyCopy(in, out, progress);
        } finally {
            c.disconnect();
        }
    }

    // 同时用于网络下载和写入系统安装会话，授权期间缓存被改动也不能安装。
    void verifyCopy(InputStream in, OutputStream out, Progress progress) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65536];
        int n, total = 0;
        while ((n = in.read(block)) != -1) {
            total += n;
            if (total > size) throw new Problem("安装包超过预期大小，已停止下载。");
            progress.report((int) (100L * total / size));
            sha.update(block, 0, n);
            out.write(block, 0, n);
        }
        if (total != size) throw new Problem("安装包下载不完整，请重试。");
        StringBuilder hex = new StringBuilder();
        for (byte b : sha.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        if (!digest.contentEquals(hex)) throw new Problem("安装包 SHA-256 校验失败，已停止安装。");
    }
}

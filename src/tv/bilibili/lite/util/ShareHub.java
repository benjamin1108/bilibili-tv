package tv.bilibili.lite.util;

import tv.bilibili.lite.net.Http;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电视内置局域网手机助手（端口 8899..8909）：
 * 手机与电视同一 Wi-Fi 扫码即可输入中文关键词触发电视搜索，或粘贴 B 站 BV/b23.tv/番剧/直播链接一键投送到电视播放。
 */
public final class ShareHub {
    public interface Listener {
        void onSearchKeyword(String keyword);
        void onPlayTarget(Store.ShareEntry entry);
    }

    private static final Pattern PAT_BV = Pattern.compile("(BV[0-9A-Za-z]{10})");
    private static final Pattern PAT_EP = Pattern.compile("(?:ep|EP)([0-9]{3,12})");
    private static final Pattern PAT_SS = Pattern.compile("(?:ss|SS)([0-9]{3,12})");
    private static final Pattern PAT_AV = Pattern.compile("(?:av|AV)([0-9]{3,16})");
    private static final Pattern PAT_B23 = Pattern.compile("(https?://b23\\.tv/[0-9A-Za-z_-]+)");
    private static final Pattern PAT_LIVE = Pattern.compile("live\\.bilibili\\.com/([0-9]{2,14})");

    private static ShareHub instance;
    private final Store store;
    private volatile int port = 8899;
    private volatile boolean running;
    private volatile Listener listener;
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));

    private ShareHub(Store store) {
        this.store = store;
    }

    public static synchronized void start(Store store) {
        if (instance != null) return;
        instance = new ShareHub(store);
        instance.boot();
    }

    public static ShareHub get() {
        return instance;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public String homeUrl() {
        return "http://" + lanIp() + ":" + port + "/";
    }

    public String searchUrl() {
        return "http://" + lanIp() + ":" + port + "/search";
    }

    private void boot() {
        Thread t = new Thread(() -> {
            for (int p = 8899; p <= 8909; p++) {
                try {
                    ServerSocket ss = new ServerSocket(p);
                    port = p;
                    running = true;
                    Diag.i("sharehub", "LAN helper listening on port " + p);
                    while (running) {
                        try {
                            final Socket s = ss.accept();
                            try {
                                clients.execute(() -> handle(s));
                            } catch (RejectedExecutionException ex) {
                                s.close();
                            }
                        } catch (Exception ignored) {}
                    }
                    return;
                } catch (Exception ignored) {}
            }
        }, "bilitv-lan-hub");
        t.setDaemon(true);
        t.start();
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(6000);
            InputStream in = s.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int trail = 0, c, count = 0;
            while ((c = in.read()) >= 0 && count++ < 16384) {
                head.write(c);
                trail = (trail << 8) | (c & 0xff);
                if (trail == 0x0D0A0D0A || (trail & 0xFFFF) == 0x0A0A) break;
            }
            String header = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = header.split("\r\n");
            String[] first = lines.length > 0 ? lines[0].split(" ") : new String[0];
            if (first.length < 2) return;
            String target = first[1];
            int contentLength = 0;
            for (String line : lines) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Exception ignored) {}
                }
            }
            String body = "";
            if (contentLength > 0) {
                byte[] buf = new byte[Math.min(contentLength, 32768)];
                int read = 0;
                while (read < buf.length) {
                    int n = in.read(buf, read, buf.length - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }
            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }

            String html;
            if ("/search".equals(path)) {
                html = renderPage("search", "");
            } else if ("/do_search".equals(path)) {
                String kw = param(query, "q");
                if (kw.isEmpty()) kw = param(body, "q");
                kw = kw.trim();
                if (kw.isEmpty()) {
                    html = renderPage("search", "请输入搜索关键词");
                } else {
                    store.addSearchHistory(kw);
                    final String finalKw = kw;
                    final Listener l = listener;
                    if (l != null) Async.ui(() -> l.onSearchKeyword(finalKw));
                    html = renderPage("search", "已发送到电视搜索：「" + escHtml(kw) + "」");
                }
            } else if ("/send".equals(path)) {
                String text = param(query, "text");
                if (text.isEmpty()) text = param(body, "text");
                String playNow = param(query, "play");
                if (playNow.isEmpty()) playNow = param(body, "play");
                Store.ShareEntry entry = parseShareText(text);
                if (entry == null) {
                    html = renderPage("home", "未识别到 B 站链接或 BV/ep/直播间号，请直接粘贴 B 站 App 分享文本后重试。");
                } else {
                    store.addShare(entry);
                    final Listener l = listener;
                    if (!"0".equals(playNow) && l != null) {
                        Async.ui(() -> l.onPlayTarget(entry));
                    }
                    html = renderPage("home", "已投送到电视：" + escHtml(entry.id) + "！");
                }
            } else if ("/favicon.ico".equals(path)) {
                s.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
                return;
            } else {
                html = renderPage("home", "");
            }

            byte[] data = html.getBytes(StandardCharsets.UTF_8);
            OutputStream out = s.getOutputStream();
            String respHead = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                    + data.length + "\r\nConnection: close\r\n\r\n";
            out.write(respHead.getBytes(StandardCharsets.ISO_8859_1));
            out.write(data);
            out.flush();
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    public static Store.ShareEntry parseShareText(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return null;
        String text = rawText.trim();

        // Resolve b23.tv short URL first if present
        Matcher mb23 = PAT_B23.matcher(text);
        if (mb23.find()) {
            try {
                Http.Resp r = Http.getNoRedirect(mb23.group(1), null, null);
                String loc = r.header("Location");
                if (loc != null && !loc.isEmpty()) text = text + " " + loc;
            } catch (Exception ignored) {}
        }

        String extractedTitle = "";
        int lq = text.indexOf('【');
        int rq = text.indexOf('】');
        if (lq >= 0 && rq > lq + 1) {
            extractedTitle = text.substring(lq + 1, rq).trim();
        }

        Matcher mlive = PAT_LIVE.matcher(text);
        if (mlive.find()) {
            Store.ShareEntry e = new Store.ShareEntry();
            e.targetType = "live";
            e.id = mlive.group(1);
            e.title = extractedTitle.isEmpty() ? ("直播间 " + e.id) : extractedTitle;
            e.time = System.currentTimeMillis();
            return e;
        }
        Matcher mbv = PAT_BV.matcher(text);
        if (mbv.find()) {
            Store.ShareEntry e = new Store.ShareEntry();
            e.targetType = "video";
            e.id = mbv.group(1);
            e.title = extractedTitle.isEmpty() ? e.id : extractedTitle;
            e.time = System.currentTimeMillis();
            return e;
        }
        Matcher mep = PAT_EP.matcher(text);
        if (mep.find()) {
            Store.ShareEntry e = new Store.ShareEntry();
            e.targetType = "pgc_ep";
            e.id = mep.group(1);
            e.title = extractedTitle.isEmpty() ? ("番剧 ep" + e.id) : extractedTitle;
            e.time = System.currentTimeMillis();
            return e;
        }
        Matcher mss = PAT_SS.matcher(text);
        if (mss.find()) {
            Store.ShareEntry e = new Store.ShareEntry();
            e.targetType = "pgc_ss";
            e.id = mss.group(1);
            e.title = extractedTitle.isEmpty() ? ("番剧 ss" + e.id) : extractedTitle;
            e.time = System.currentTimeMillis();
            return e;
        }
        Matcher mav = PAT_AV.matcher(text);
        if (mav.find()) {
            Store.ShareEntry e = new Store.ShareEntry();
            e.targetType = "av";
            e.id = mav.group(1);
            e.title = extractedTitle.isEmpty() ? ("av" + e.id) : extractedTitle;
            e.time = System.currentTimeMillis();
            return e;
        }
        return null;
    }

    private static String renderPage(String mode, String notice) {
        boolean isSearch = "search".equals(mode);
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>")
          .append("<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,viewport-fit=cover'>")
          .append("<title>哔哩哔哩 TV 手机助手</title>")
          .append("<style>")
          .append("*,*::before,*::after{box-sizing:border-box;}")
          .append("body{margin:0;min-height:100dvh;padding:20px;display:flex;align-items:center;justify-content:center;background:#0B0E14;color:#F4F6FA;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Helvetica Neue',sans-serif;-webkit-font-smoothing:antialiased;}")
          .append(".card{width:100%;max-width:440px;background:#151923;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:24px 22px;box-shadow:0 16px 40px rgba(0,0,0,.45);}")
          .append("h1{margin:0 0 6px;font-size:20px;text-align:center;color:#FF6699;}p{margin:0 0 18px;text-align:center;color:#8C95A6;font-size:13.5px;line-height:1.5;}")
          .append("input,textarea{width:100%;font-family:inherit;-webkit-appearance:none;appearance:none;background:#0F131C;border:1px solid rgba(255,255,255,.16);color:#F4F6FA;border-radius:12px;padding:13px 14px;font-size:16px;line-height:1.45;margin:0 0 14px;outline:none;}")
          .append("input:focus,textarea:focus{border-color:#FF6699;}")
          .append("button{width:100%;display:flex;align-items:center;justify-content:center;text-align:center;font-family:inherit;-webkit-appearance:none;appearance:none;background:#FF6699;color:#18060D;font-weight:700;border:0;border-radius:999px;height:46px;padding:0 18px;font-size:15.5px;cursor:pointer;}")
          .append(".tabs{display:flex;gap:10px;margin-bottom:18px;}.tabs a{flex:1;display:flex;align-items:center;justify-content:center;text-align:center;height:38px;padding:0 12px;border-radius:999px;text-decoration:none;font-size:13.5px;background:#1E2433;color:#C5CCD8;}")
          .append(".tabs a.on{background:#FF6699;color:#18060D;font-weight:700;}")
          .append(".msg{padding:11px 14px;border-radius:12px;text-align:center;background:rgba(255,102,153,.16);border:1px solid rgba(255,102,153,.35);color:#FF8AB3;font-size:13.5px;margin-bottom:14px;}")
          .append("</style></head><body><div class='card'>")
          .append("<h1>哔哩哔哩 TV · 手机助手</h1>")
          .append("<p>同一 Wi-Fi 下输入中文或粘贴链接即可直投电视</p>")
          .append("<div class='tabs'>")
          .append("<a href='/search' class='").append(isSearch ? "on" : "").append("'>搜索视频/番剧</a>")
          .append("<a href='/' class='").append(!isSearch ? "on" : "").append("'>投送B站链接</a>")
          .append("</div>");
        if (notice != null && !notice.isEmpty()) {
            sb.append("<div class='msg'>").append(notice).append("</div>");
        }
        if (isSearch) {
            sb.append("<form method='POST' action='/do_search'>")
              .append("<input name='q' placeholder='输入B站视频、UP主、番剧或直播关键词…' autofocus>")
              .append("<button type='submit'>发送到电视搜索</button></form>");
        } else {
            sb.append("<form method='POST' action='/send'>")
              .append("<textarea name='text' rows='4' placeholder='粘贴手机B站「分享 → 复制链接」的整段文字，或输入 BV号 / b23.tv / ep号 / 直播间URL…'></textarea>")
              .append("<button type='submit'>立即在电视上播放</button></form>");
        }
        sb.append("</div></body></html>");
        return sb.toString();
    }

    private static String param(String encoded, String key) {
        if (encoded == null || encoded.isEmpty()) return "";
        String prefix = key + "=";
        for (String p : encoded.split("&")) {
            if (p.startsWith(prefix)) {
                try {
                    return URLDecoder.decode(p.substring(prefix.length()), "UTF-8");
                } catch (Exception e) {
                    return p.substring(prefix.length());
                }
            }
        }
        return "";
    }

    private static String escHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static String lanIp() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (ip != null && !ip.startsWith("169.254.")) return ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }
}

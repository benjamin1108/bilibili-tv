package tv.bilibili.lite.util;

import org.json.JSONArray;
import org.json.JSONObject;

import tv.bilibili.lite.App;
import tv.bilibili.lite.R;
import tv.bilibili.lite.net.BiliApi;
import tv.bilibili.lite.net.Http;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电视内置局域网手机助手（端口 8899..8909）：
 * 手机与电视同一 Wi-Fi 扫码即可输入中文关键词触发电视搜索，或粘贴 B 站 BV/b23.tv/番剧/直播链接一键投送到电视播放。
 */
public final class ShareHub {
    public static final int MAX_SEARCH_LENGTH = BiliApi.MAX_SEARCH_LENGTH;

    public interface Listener {
        boolean canSearch();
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
    // 上游联想即使超时也不能占满手机提交搜索和链接投送的连接线程。
    private final ThreadPoolExecutor suggestions = new ThreadPoolExecutor(
            2, 2, 15L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2));

    private ShareHub(Store store) {
        this.store = store;
        suggestions.allowCoreThreadTimeOut(true);
    }

    public static synchronized void start(Store store) {
        if (instance != null) return;
        instance = new ShareHub(store);
        instance.boot();
    }

    public static ShareHub get() {
        return instance;
    }

    public boolean isReady() {
        return running;
    }

    public synchronized void setListener(Listener l) {
        this.listener = l;
    }

    public synchronized void clearListener(Listener l) {
        if (listener == l) listener = null;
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
                try (ServerSocket ss = new ServerSocket()) {
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(p));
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
        boolean handedOff = false;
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
            if (contentLength < 0 || contentLength > 32768) {
                reply(s, "413 Payload Too Large", "text/plain", "输入过长");
                return;
            }
            if (contentLength > 0) {
                byte[] buf = new byte[contentLength];
                int read = 0;
                while (read < buf.length) {
                    int n = in.read(buf, read, buf.length - read);
                    if (n < 0) return;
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
            } else if ("/suggest".equals(path)) {
                String kw = param(body, "q").trim();
                if (!validKeyword(kw)) {
                    reply(s, "400 Bad Request", "application/json", "[]");
                    return;
                }
                try {
                    suggestions.execute(() -> suggest(s, kw));
                    handedOff = true;
                } catch (RejectedExecutionException ex) {
                    reply(s, "503 Service Unavailable", "application/json", "[]");
                }
                return;
            } else if ("/do_search".equals(path)) {
                String kw = param(query, "q");
                if (kw.isEmpty()) kw = param(body, "q");
                kw = kw.trim();
                String error = submitSearch(kw);
                if ("json".equals(param(query, "format"))) {
                    JSONObject result = new JSONObject().put("ok", error == null).put("error", error);
                    reply(s, "200 OK", "application/json", result.toString());
                    return;
                }
                // 保留无脚本浏览器的表单提交及已输文字。
                html = renderPage("search", error == null ? "电视已收到搜索词" : error, validKeyword(kw) ? kw : "");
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
                    html = renderPage("home", l == null ? "已保存到电视收件箱，请回到电视主界面查看。" : "已投送到电视：" + entry.id + "！");
                }
            } else if ("/favicon.ico".equals(path)) {
                s.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
                return;
            } else {
                html = renderPage("home", "");
            }

            reply(s, "200 OK", "text/html", html);
        } catch (Exception ignored) {
        } finally {
            if (!handedOff) try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static void reply(Socket s, String status, String type, String body) throws java.io.IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + "Content-Length: " + data.length + "\r\nConnection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.flush();
    }

    private static boolean validKeyword(String kw) {
        if (kw.isEmpty() || kw.length() > MAX_SEARCH_LENGTH) return false;
        for (int i = 0; i < kw.length(); i++) {
            if (Character.isISOControl(kw.charAt(i))) return false;
        }
        return true;
    }

    private static void suggest(Socket s, String kw) {
        try {
            JSONArray words = new JSONArray();
            for (String word : App.get().api().searchSuggestions(kw)) {
                if (word != null && validKeyword(word)) words.put(word);
                if (words.length() == 8) break;
            }
            reply(s, "200 OK", "application/json", words.toString());
        } catch (Exception ignored) {
            try { reply(s, "503 Service Unavailable", "application/json", "[]"); } catch (Exception ignoredAgain) {}
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    // UI 线程确认主界面可用后才回执。历史由 SearchPage 在接受搜索时统一写入。
    private String submitSearch(String kw) {
        if (!validKeyword(kw)) return "请输入 1 至 " + MAX_SEARCH_LENGTH + " 个字符的搜索词";
        Listener target = listener;
        String unavailable = "请回到电视端哔哩哔哩主界面，再点重试";
        if (target == null) return unavailable;
        FutureTask<Boolean> accepted = new FutureTask<>(() -> {
            if (listener != target || !target.canSearch()) return false;
            target.onSearchKeyword(kw);
            return true;
        });
        Async.ui(accepted);
        try {
            return accepted.get(2, TimeUnit.SECONDS) ? null : unavailable;
        } catch (TimeoutException timeout) {
            return "电视响应较慢，请查看电视后重试";
        } catch (Exception ex) {
            return "搜索未发送，请重试";
        } finally {
            accepted.cancel(false);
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
        return renderPage(mode, notice, "");
    }

    private static String renderPage(String mode, String notice, String keyword) {
        boolean isSearch = "search".equals(mode);
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>")
          .append("<meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'>")
          .append("<title>哔哩哔哩 TV 手机助手</title>")
          .append("<style>")
          .append("*,*::before,*::after{box-sizing:border-box;}")
          .append("body{margin:0;padding:14px;padding-top:max(14px,env(safe-area-inset-top));background:#0B0E14;color:#F4F6FA;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Helvetica Neue',sans-serif;-webkit-font-smoothing:antialiased;}")
          .append(".card{margin:auto;max-width:460px;background:#151923;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:20px 16px;box-shadow:0 16px 40px rgba(0,0,0,.45);}")
          .append("h1{margin:0 0 6px;font-size:20px;text-align:center;color:#FF6699;}p{margin:0 0 18px;text-align:center;color:#8C95A6;font-size:13.5px;line-height:1.5;}")
          .append("input,textarea{width:100%;font-family:inherit;-webkit-appearance:none;appearance:none;background:#0F131C;border:1px solid rgba(255,255,255,.16);color:#F4F6FA;border-radius:12px;padding:13px 14px;font-size:16px;line-height:1.45;margin:0 0 14px;outline:none;}")
          .append("input:focus,textarea:focus{border-color:#FF6699;}")
          .append("button{width:100%;display:flex;align-items:center;justify-content:center;text-align:center;font-family:inherit;-webkit-appearance:none;appearance:none;background:#FF6699;color:#18060D;font-weight:700;border:0;border-radius:999px;height:46px;padding:0 18px;font-size:15.5px;cursor:pointer;}")
          .append(".tabs{display:flex;gap:10px;margin-bottom:16px;}.tabs a{flex:1;display:flex;align-items:center;justify-content:center;text-align:center;height:42px;padding:0 8px;border-radius:999px;text-decoration:none;font-size:14px;background:#1E2433;color:#C5CCD8;}")
          .append(".tabs a.on{background:#FF6699;color:#18060D;font-weight:700;}")
          .append(".msg{padding:11px 14px;border-radius:12px;text-align:center;background:rgba(255,102,153,.16);border:1px solid rgba(255,102,153,.35);color:#FF8AB3;font-size:13.5px;margin-bottom:14px;}")
          .append("#search{display:flex;gap:8px}#q{min-width:0;flex:1;height:46px;margin:0;padding:0 10px}#send{width:76px;border-radius:12px;padding:0 8px}")
          .append("button:disabled{opacity:.6}button:active{filter:brightness(1.2)}")
          .append("#status{margin:10px 0 0;min-height:20px;text-align:left;color:#ABB6CA;font-size:14px;overflow-wrap:anywhere}")
          .append("#status[data-state=ok]{color:#7DDFC4}#status[data-state=error]{color:#FF98B9}")
          .append("#words:not(:empty){margin-top:8px}#words div{display:flex;align-items:center;border-top:1px solid #2C3444}")
          .append("#words button{height:auto;min-height:48px;justify-content:flex-start;min-width:0;flex:1;padding:10px 2px;border-radius:0;background:transparent;color:#F4F6FA;font-weight:400;text-align:left;overflow-wrap:anywhere}")
          .append("#words button+button{flex:none;width:54px;justify-content:center;color:#FF8AB3;font-size:14px}#words button:active{background:#222A38}")
          .append("@media(max-height:540px){body{padding:6px}.card{padding:10px 12px}h1,.card>p:first-of-type{display:none}.tabs{margin-bottom:10px}}")
          .append("</style></head><body><div class='card'>")
          .append("<h1>哔哩哔哩 TV · 手机助手</h1>")
          .append("<p>请将手机和电视连接到同一 Wi-Fi</p>")
          .append("<div class='tabs'>")
          .append("<a href='/search' class='").append(isSearch ? "on" : "").append("'>电视搜索</a>")
          .append("<a href='/' class='").append(!isSearch ? "on" : "").append("'>链接投送</a>")
          .append("</div>");
        if (isSearch) {
            sb.append("<form id='search' method='POST' action='/do_search' role='search'>")
              .append("<input id='q' name='q' type='search' enterkeyhint='search' required maxlength='")
              .append(MAX_SEARCH_LENGTH).append("' value='").append(escHtml(keyword))
              .append("' placeholder='视频、番剧、直播、UP 主' aria-label='搜索词' autocomplete='off'>")
              .append("<button id='send' type='submit'>搜索</button></form>")
              .append("<p id='status' role='status'>")
              .append(notice.isEmpty() ? "搜索结果将在电视上显示" : escHtml(notice)).append("</p>")
              .append("<div id='words' aria-label='搜索建议'></div>")
              .append("<script>").append(searchScript()).append("</script>");
        } else {
            if (!notice.isEmpty()) sb.append("<div class='msg'>").append(escHtml(notice)).append("</div>");
            sb.append("<form method='POST' action='/send'>")
              .append("<textarea name='text' rows='4' placeholder='粘贴手机B站「分享 → 复制链接」的整段文字，或输入 BV号 / b23.tv / ep号 / 直播间URL…'></textarea>")
              .append("<button type='submit'>立即在电视上播放</button></form>");
        }
        sb.append("</div></body></html>");
        return sb.toString();
    }

    private static String searchScript() {
        try (InputStream in = App.get().getResources().openRawResource(R.raw.phone_search)) {
            ByteArrayOutputStream js = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) != -1) js.write(buffer, 0, n);
            return js.toString("UTF-8");
        } catch (Exception ignored) {
            return ""; // 资源不可用时仍能通过原生表单提交。
        }
    }

    private static String param(String encoded, String key) {
        if (encoded == null || encoded.isEmpty()) return "";
        String prefix = key + "=";
        for (String p : encoded.split("&")) {
            if (p.startsWith(prefix)) {
                try {
                    return URLDecoder.decode(p.substring(prefix.length()), "UTF-8");
                } catch (Exception e) {
                    return "";
                }
            }
        }
        return "";
    }

    private static String escHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("'", "&#39;").replace("\"", "&quot;");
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

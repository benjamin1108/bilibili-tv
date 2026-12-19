package tv.bilibili.lite.net;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * 零依赖 HTTP 客户端：
 * - 5 跳手动重定向并逐跳同步 Set-Cookie；
 * - 智能识别并解压 gzip、标准 zlib deflate 以及 B 站弹幕 list.so 特有的无头 raw RFC-1951 deflate。
 */
public final class Http {
    public static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final class Resp {
        public int status;
        public String url;
        public String text;
        public byte[] bytes;
        public Map<String, List<String>> headers;

        public String header(String name) {
            if (headers == null || name == null) return null;
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)
                        && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return null;
        }
    }

    private Http() {}

    public static Resp request(String method, String url, Map<String, String> headers, String body,
                               CookieStore cookies, boolean follow, boolean binary) throws IOException {
        return request(method, url, headers,
                body == null ? null : body.getBytes(StandardCharsets.UTF_8),
                cookies, follow, binary);
    }

    public static Resp request(String method, String url, Map<String, String> headers, byte[] body,
                               CookieStore cookies, boolean follow, boolean binary) throws IOException {
        return request(method, url, headers, body, cookies, follow, binary, 8000, 14000);
    }

    /** 高频联想使用匿名短请求，不携带账号 Cookie，也不跟随重定向。 */
    static Resp getAnonymous(String url, int connectMs, int readMs) throws IOException {
        return request("GET", url, null, null, null, false, false, connectMs, readMs);
    }

    private static Resp request(String method, String url, Map<String, String> headers, byte[] body,
                                CookieStore cookies, boolean follow, boolean binary,
                                int connectMs, int readMs) throws IOException {
        String currentUrl = url;
        String currentMethod = method;
        byte[] currentBody = body;
        boolean manualFollow = follow && cookies != null;
        int maxHops = manualFollow ? 5 : 0;

        for (int hop = 0; ; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(currentUrl).openConnection();
            c.setRequestMethod(currentMethod);
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(follow && !manualFollow);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            c.setRequestProperty("Accept-Encoding", binary ? "identity" : "gzip, deflate");
            c.setRequestProperty("Referer", "https://www.bilibili.com/");
            if (cookies != null) {
                String ck = cookies.headerFor(currentUrl);
                if (!ck.isEmpty()) c.setRequestProperty("Cookie", ck);
            }
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        if (hop > 0 && "Cookie".equalsIgnoreCase(e.getKey())) continue;
                        c.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (currentBody != null) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(currentBody.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(currentBody);
                } catch (IOException e) {
                    c.disconnect();
                    throw e;
                }
            }
            Resp r = new Resp();
            try {
                r.status = c.getResponseCode();
            } catch (IOException e) {
                c.disconnect();
                throw e;
            }
            r.url = c.getURL().toString();
            r.headers = c.getHeaderFields();
            if (cookies != null) cookies.mergeResponseHeaders(r.url, r.headers);

            if (manualFollow && hop < maxHops
                    && (r.status == 301 || r.status == 302 || r.status == 303 || r.status == 307 || r.status == 308)) {
                String loc = r.header("Location");
                if (loc != null && !loc.isEmpty()) {
                    drainQuietly(c, r.status);
                    currentUrl = new URL(new URL(currentUrl), loc).toString();
                    if (r.status == 303 || ((r.status == 301 || r.status == 302) && "POST".equalsIgnoreCase(currentMethod))) {
                        currentMethod = "GET";
                        currentBody = null;
                    }
                    continue;
                }
            }

            try {
                InputStream is;
                try {
                    is = r.status >= 400 ? c.getErrorStream() : c.getInputStream();
                } catch (IOException e) {
                    is = c.getErrorStream();
                }
                byte[] raw = readAll(is);
                String enc = c.getContentEncoding();
                byte[] decoded = smartDecompress(raw, enc);
                r.bytes = decoded;
                if (!binary) {
                    r.text = new String(decoded, StandardCharsets.UTF_8);
                }
            } catch (IOException e) {
                c.disconnect();
                throw e;
            }
            return r;
        }
    }

    /**
     * 兼容 gzip (1F 8B)、标准 zlib deflate (78 9C/01/DA) 与 B 站 XML 弹幕无头 raw deflate。
     */
    public static byte[] smartDecompress(byte[] raw, String contentEncoding) {
        if (raw == null || raw.length == 0) return new byte[0];
        String enc = contentEncoding == null ? "" : contentEncoding.toLowerCase(Locale.ROOT);
        if (raw.length >= 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            try {
                return readAll(new GZIPInputStream(new ByteArrayInputStream(raw)));
            } catch (Exception ignored) {}
        }
        if (enc.contains("deflate")) {
            int b0 = raw[0] & 0xff;
            int b1 = raw.length > 1 ? (raw[1] & 0xff) : 0;
            boolean looksZlib = (b0 & 0x0f) == 8 && (((b0 << 8) | b1) % 31 == 0);
            if (looksZlib) {
                byte[] z = tryInflate(raw, false);
                if (z != null) return z;
            }
            byte[] rawDef = tryInflate(raw, true);
            if (rawDef != null) return rawDef;
            if (!looksZlib) {
                byte[] z2 = tryInflate(raw, false);
                if (z2 != null) return z2;
            }
        }
        return raw;
    }

    private static byte[] tryInflate(byte[] raw, boolean nowrap) {
        Inflater inf = new Inflater(nowrap);
        try {
            return readAll(new InflaterInputStream(new ByteArrayInputStream(raw), inf));
        } catch (Exception e) {
            return null;
        } finally {
            inf.end();
        }
    }

    private static void drainQuietly(HttpURLConnection c, int status) {
        try (InputStream is = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
            if (is != null) {
                byte[] skip = new byte[1024];
                while (is.read(skip) > 0) { /* drain */ }
            }
        } catch (Exception ignored) {}
    }

    public static Resp get(String url, Map<String, String> headers, CookieStore cookies) throws IOException {
        return request("GET", url, headers, (String) null, cookies, true, false);
    }

    public static Resp getNoRedirect(String url, Map<String, String> headers, CookieStore cookies) throws IOException {
        return request("GET", url, headers, (String) null, cookies, false, false);
    }

    public static Resp postForm(String url, Map<String, String> headers, String body, CookieStore cookies) throws IOException {
        Map<String, String> h = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(headers);
        if (!h.containsKey("Content-Type")) {
            h.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        }
        return request("POST", url, h, body, cookies, true, false);
    }

    public static Resp getBytes(String url, Map<String, String> headers, CookieStore cookies) throws IOException {
        return request("GET", url, headers, (String) null, cookies, true, true);
    }

    private static byte[] readAll(InputStream is) throws IOException {
        if (is == null) return new byte[0];
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    /** RFC-3986 URL 编码（空格编码为 %20，大写十六进制，严格匹配 B 站 WBI 签名规范）。 */
    public static String enc(String s) {
        if (s == null) return "";
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (byte b : bytes) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xf, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return sb.toString();
    }

    public static String query(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getValue() == null) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    public static Map<String, String> map(Object... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        }
        return m;
    }
}

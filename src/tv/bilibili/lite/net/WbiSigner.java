package tv.bilibili.lite.net;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * B 站 Web 端 WBI 动态混淆签名器（w_rid + wts）及设备指纹（buvid3 / buvid4 / _uuid）自动初始化器。
 */
public final class WbiSigner {
    private static final int[] MIXIN_KEY_ENC_TAB = {
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
            33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40,
            61, 26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11,
            36, 20, 34, 44, 52
    };

    private static final long KEY_TTL_MS = 45L * 60L * 1000L;

    private final CookieStore cookies;
    private String mixinKey = "";
    private long fetchedAtMs;

    public WbiSigner(CookieStore cookies) {
        this.cookies = cookies;
    }

    public synchronized void invalidate() {
        mixinKey = "";
        fetchedAtMs = 0L;
    }

    public synchronized void updateFromNavData(JSONObject data) {
        if (data == null) return;
        JSONObject wbi = data.optJSONObject("wbi_img");
        if (wbi == null) return;
        String img = extractStem(wbi.optString("img_url", ""));
        String sub = extractStem(wbi.optString("sub_url", ""));
        if (img.length() >= 16 && sub.length() >= 16) {
            String raw = img + sub;
            if (raw.length() >= 64) {
                StringBuilder sb = new StringBuilder(32);
                for (int i = 0; i < 32; i++) {
                    sb.append(raw.charAt(MIXIN_KEY_ENC_TAB[i]));
                }
                mixinKey = sb.toString();
                fetchedAtMs = System.currentTimeMillis();
            }
        }
    }

    public void ensureDeviceCookies() {
        if (cookies == null) return;
        if (!cookies.has("_uuid")) {
            cookies.put("_uuid", UUID.randomUUID().toString().toUpperCase(Locale.ROOT) + "infoc");
        }
        if (cookies.has("buvid3") && cookies.has("buvid4")) return;
        try {
            Http.Resp r = Http.get("https://api.bilibili.com/x/frontend/finger/spi", null, cookies);
            if (r.text != null && !r.text.isEmpty()) {
                JSONObject root = new JSONObject(r.text);
                JSONObject d = root.optJSONObject("data");
                if (d != null) {
                    String b3 = d.optString("b_3", "");
                    String b4 = d.optString("b_4", "");
                    if (!b3.isEmpty()) cookies.put("buvid3", b3);
                    if (!b4.isEmpty()) cookies.put("buvid4", b4);
                    if (!cookies.has("b_nut")) {
                        cookies.put("b_nut", String.valueOf(System.currentTimeMillis() / 1000L));
                    }
                }
            }
        } catch (Exception ignored) {
            if (!cookies.has("buvid3")) {
                cookies.put("buvid3", UUID.randomUUID().toString().toUpperCase(Locale.ROOT) + "infoc");
            }
        }
    }

    public String ensureMixinKey() throws Exception {
        ensureDeviceCookies();
        synchronized (this) {
            if (!mixinKey.isEmpty() && System.currentTimeMillis() - fetchedAtMs < KEY_TTL_MS) {
                return mixinKey;
            }
        }
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/nav", null, cookies);
        if (r.text != null && !r.text.isEmpty()) {
            JSONObject root = new JSONObject(r.text);
            updateFromNavData(root.optJSONObject("data"));
        }
        synchronized (this) {
            return mixinKey;
        }
    }

    public String signQuery(Map<String, String> params) throws Exception {
        String key = ensureMixinKey();
        TreeMap<String, String> sorted = new TreeMap<>();
        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    sorted.put(e.getKey(), stripForbiddenChars(e.getValue()));
                }
            }
        }
        sorted.put("wts", String.valueOf(System.currentTimeMillis() / 1000L));

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(Http.enc(e.getKey())).append('=').append(Http.enc(e.getValue()));
        }
        String queryStr = sb.toString();
        String wrid = md5Hex(queryStr + key);
        return queryStr + "&w_rid=" + wrid;
    }

    private static String stripForbiddenChars(String v) {
        if (v == null || v.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            if (ch != '!' && ch != '\'' && ch != '(' && ch != ')' && ch != '*') {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String extractStem(String url) {
        if (url == null || url.isEmpty()) return "";
        int slash = url.lastIndexOf('/');
        String name = slash >= 0 ? url.substring(slash + 1) : url;
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    public static String md5Hex(String input) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}

package tv.bilibili.lite.net;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 持久化 B 站登录态 Cookie 管理器：
 * - 严格保护 SESSDATA / bili_jct / DedeUserID 等核心鉴权凭证不被临时空头覆盖；
 * - 域名白名单隔离，仅向 bilibili / hdslb / bilivideo 域名发送凭证；
 * - 支持 JSON 快照导出与导入以实现多账号 0 秒无损切换。
 */
public final class CookieStore {
    private static final Set<String> AUTH_COOKIES = new HashSet<>(Arrays.asList(
            "SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid"
    ));

    private final SharedPreferences prefs;
    private final Map<String, String> map = new LinkedHashMap<>();
    private String refreshToken = "";

    public CookieStore(Context ctx) {
        if (ctx != null) {
            prefs = ctx.getSharedPreferences("bili_cookies", Context.MODE_PRIVATE);
            String raw = prefs.getString("jar", "");
            refreshToken = prefs.getString("refresh_token", "");
            parseJarLocked(raw);
        } else {
            prefs = null;
        }
    }

    private void parseJarLocked(String raw) {
        if (raw == null || raw.isEmpty()) return;
        for (String part : raw.split(";;")) {
            int i = part.indexOf('=');
            if (i > 0) {
                map.put(part.substring(0, i), part.substring(i + 1));
            }
        }
    }

    public synchronized String get(String name) {
        String v = map.get(name);
        return v == null ? "" : v;
    }

    public synchronized boolean has(String name) {
        return !get(name).isEmpty();
    }

    public synchronized void put(String name, String value) {
        if (name == null || name.isEmpty()) return;
        if (value == null || value.isEmpty()) map.remove(name);
        else map.put(name, value);
        saveLocked();
    }

    public synchronized void setRefreshToken(String token) {
        refreshToken = token == null ? "" : token;
        saveLocked();
    }

    public synchronized String headerFor(String urlOrHost) {
        if (!isBiliHost(extractHost(urlOrHost))) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public synchronized void mergeResponseHeaders(String urlOrHost, Map<String, List<String>> headers) {
        if (headers == null) return;
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie") && e.getValue() != null) {
                for (String v : e.getValue()) mergeSetCookie(urlOrHost, v);
            }
        }
    }

    public synchronized void mergeSetCookie(String urlOrHost, String setCookieHeader) {
        if (setCookieHeader == null || setCookieHeader.isEmpty()) return;
        String host = extractHost(urlOrHost);
        if (!host.isEmpty() && !isBiliHost(host)) return;
        boolean changed = false;
        for (String line : setCookieHeader.split("\\n")) {
            String[] segs = line.split(";");
            if (segs.length == 0) continue;
            String first = segs[0].trim();
            int eq = first.indexOf('=');
            if (eq <= 0) continue;
            String name = first.substring(0, eq).trim();
            String value = first.substring(eq + 1).trim();
            if (name.toLowerCase(Locale.ROOT).contains("expires")) continue;

            boolean expired = false;
            for (int s = 1; s < segs.length; s++) {
                String attr = segs[s].trim();
                int aeq = attr.indexOf('=');
                String ak = (aeq > 0 ? attr.substring(0, aeq) : attr).trim().toLowerCase(Locale.ROOT);
                String av = aeq > 0 ? attr.substring(aeq + 1).trim() : "";
                if ("max-age".equals(ak)) {
                    try { if (Long.parseLong(av) <= 0) expired = true; } catch (Exception ignored) {}
                } else if ("expires".equals(ak) && (av.contains("1970") || av.contains("1969"))) {
                    expired = true;
                }
            }

            boolean isAuth = AUTH_COOKIES.contains(name);
            boolean deleted = value.isEmpty() || "deleted".equalsIgnoreCase(value) || "\"\"".equals(value);
            if (isAuth) {
                if (expired || deleted) continue;
                map.put(name, value);
                changed = true;
            } else if (expired || deleted) {
                if (map.remove(name) != null) changed = true;
            } else {
                map.put(name, value);
                changed = true;
            }
        }
        if (changed) saveLocked();
    }

    public synchronized void clearAuthOnlyKeepDevice() {
        for (String auth : AUTH_COOKIES) map.remove(auth);
        refreshToken = "";
        saveLocked();
    }

    public synchronized void clearAll() {
        map.clear();
        refreshToken = "";
        saveLocked();
    }

    public synchronized JSONObject exportSnapshot() {
        JSONObject o = new JSONObject();
        try {
            o.put("jar", formatInternalLocked());
            if (!refreshToken.isEmpty()) o.put("refresh_token", refreshToken);
        } catch (Exception ignored) {}
        return o;
    }

    public synchronized void importSnapshot(JSONObject snap) {
        String b3 = map.get("buvid3");
        String b4 = map.get("buvid4");
        String bnut = map.get("b_nut");
        map.clear();
        refreshToken = "";
        if (snap != null) {
            parseJarLocked(snap.optString("jar", ""));
            refreshToken = snap.optString("refresh_token", "");
        }
        if (!map.containsKey("buvid3") && b3 != null) map.put("buvid3", b3);
        if (!map.containsKey("buvid4") && b4 != null) map.put("buvid4", b4);
        if (!map.containsKey("b_nut") && bnut != null) map.put("b_nut", bnut);
        saveLocked();
    }

    private String formatInternalLocked() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append(";;");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private void saveLocked() {
        if (prefs == null) return;
        prefs.edit()
                .putString("jar", formatInternalLocked())
                .putString("refresh_token", refreshToken)
                .apply();
    }

    private static String extractHost(String urlOrHost) {
        if (urlOrHost == null || urlOrHost.isEmpty()) return "";
        if (!urlOrHost.contains("://")) return urlOrHost.toLowerCase(Locale.ROOT);
        try {
            String h = new URL(urlOrHost).getHost();
            return h == null ? "" : h.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isBiliHost(String host) {
        return host.equals("bilibili.com") || host.endsWith(".bilibili.com")
                || host.endsWith(".hdslb.com") || host.endsWith(".bilivideo.com")
                || host.endsWith(".bilivideo.cn") || host.endsWith(".biliapi.net");
    }
}

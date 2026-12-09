package tv.bilibili.lite.util;

import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * B 站视频 CDN 智能选路评分器：
 * 默认优先官方镜像大节点（upos-sz-mirror*.bilivideo.com），降级易限速的 MCDN / PCDN 节点，
 * 并在运行期动态记录超时或 403 失败主机以便后续选流自动绕开。
 */
public final class PlayRoute {
    private static final Map<String, Integer> PENALTY = new HashMap<>();

    private PlayRoute() {}

    public static synchronized void penalize(String url) {
        String h = hostOf(url);
        if (h.isEmpty()) return;
        Integer cur = PENALTY.get(h);
        PENALTY.put(h, (cur == null ? 0 : cur) + 35);
    }

    public static synchronized void reward(String url) {
        String h = hostOf(url);
        if (h.isEmpty()) return;
        Integer cur = PENALTY.get(h);
        if (cur != null && cur > 0) {
            PENALTY.put(h, Math.max(0, cur - 10));
        }
    }

    public static synchronized int scoreOf(String url) {
        if (url == null || url.isEmpty()) return -9999;
        String h = hostOf(url);
        int score = 100;
        if (h.contains("upos-sz-mirror") || h.contains("upos-hz-mirror")) {
            score += 40;
        } else if (h.endsWith(".bilivideo.com")) {
            score += 20;
        }
        // Deprioritize PCDN / MCDN home-broadband relay nodes that frequently stall on TVs
        if (h.contains("mcdn.bilivideo") || h.contains("szbdyd.com") || h.contains("pcdn")) {
            score -= 65;
        }
        if (h.matches("^[0-9.]+$") || url.matches("^https?://[0-9.]+(:[0-9]+)?/.*")) {
            score -= 50;
        }
        Integer pen = PENALTY.get(h);
        if (pen != null) score -= pen;
        return score;
    }

    public static void sortUrls(List<String> urls) {
        if (urls == null || urls.size() <= 1) return;
        Collections.sort(urls, (a, b) -> Integer.compare(scoreOf(b), scoreOf(a)));
    }

    private static String hostOf(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            String h = new URL(url).getHost();
            return h == null ? "" : h.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }
}

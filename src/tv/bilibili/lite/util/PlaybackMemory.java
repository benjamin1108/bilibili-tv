package tv.bilibili.lite.util;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内存级毫秒续播点记忆（切清晰度、切解码器、短暂返回再进秒级恢复）。
 */
public final class PlaybackMemory {
    private static final Map<String, Long> POS = new LinkedHashMap<String, Long>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > 200;
        }
    };

    private PlaybackMemory() {}

    public static synchronized void save(String videoKey, long cid, long posMs, long durationMs) {
        if (videoKey == null || videoKey.isEmpty()) return;
        String key = videoKey + "#" + cid;
        if (durationMs > 8000L && posMs >= durationMs - 3000L) {
            POS.remove(key);
            POS.remove(videoKey);
            return;
        }
        if (posMs > 2000L) {
            POS.put(key, posMs);
            POS.put(videoKey, posMs);
        }
    }

    public static synchronized long get(String videoKey, long cid) {
        if (videoKey == null || videoKey.isEmpty()) return 0L;
        Long exact = POS.get(videoKey + "#" + cid);
        if (exact != null && exact > 0L) return exact;
        Long fallback = POS.get(videoKey);
        return fallback != null && fallback > 0L ? fallback : 0L;
    }

    public static synchronized void clearAll() {
        POS.clear();
    }
}

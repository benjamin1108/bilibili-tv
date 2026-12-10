package tv.bilibili.lite.model;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 统一的 B 站视频 / 分 P / 合集单集 / 历史记录 / 收藏条目模型。
 */
public final class VideoItem {
    public static final class PagePart {
        public long cid;
        public int page;
        public String partTitle = "";
        public int durationSec;
    }

    public String bvid = "";
    public long aid;
    public long cid;
    public long epId;
    public long seasonId;
    public boolean isPgc;

    public String title = "";
    public String cover = "";
    public String desc = "";
    public int durationSec;
    public long pubDate;

    public long authorMid;
    public String authorName = "";
    public String authorAvatar = "";

    public long viewCount;
    public long danmakuCount;
    public long likeCount;
    public long coinCount;
    public long favCount;
    public long shareCount;
    public long replyCount;

    public boolean liked;
    public boolean favored;
    public int coinedCount;

    public String rcmdReason = "";
    public String badge = "";
    public int tid;
    public String tname = "";
    public long progressSec;
    public long viewedAt;
    public int lastPartIndex;
    public int partCount;

    public String seasonTitle = "";
    public final List<PagePart> pages = new ArrayList<>();
    public final List<VideoItem> ugcEpisodes = new ArrayList<>();

    public String canonicalId() {
        if (isPgc && epId > 0) return "ep" + epId;
        if (bvid != null && !bvid.isEmpty()) return bvid;
        if (aid > 0) return "av" + aid;
        if (seasonId > 0) return "ss" + seasonId;
        return "";
    }

    /** 多维去重匹配（同时检查 bvid、aid 与 UP主+标准化标题指纹，彻底杜绝跨接口混入重复视频）。 */
    public boolean matchesAnyKey(java.util.Set<String> keys) {
        if (keys == null || keys.isEmpty()) return false;
        if (bvid != null && !bvid.isEmpty() && keys.contains(bvid)) return true;
        if (aid > 0 && keys.contains("av" + aid)) return true;
        if (isPgc && epId > 0 && keys.contains("ep" + epId)) return true;
        String fp = titleFingerprint();
        return !fp.isEmpty() && keys.contains(fp);
    }

    public void registerKeys(java.util.Set<String> keys) {
        if (keys == null) return;
        if (bvid != null && !bvid.isEmpty()) keys.add(bvid);
        if (aid > 0) keys.add("av" + aid);
        if (isPgc && epId > 0) keys.add("ep" + epId);
        String fp = titleFingerprint();
        if (!fp.isEmpty()) keys.add(fp);
    }

    private String titleFingerprint() {
        if (title == null || title.isEmpty()) return "";
        String norm = title.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        if (norm.length() < 4) return "";
        return "fp:" + authorMid + ":" + norm;
    }

    public String fixCover() {
        return normalizeUrl(cover);
    }

    public String fixAvatar() {
        return normalizeUrl(authorAvatar);
    }

    public static String normalizeUrl(String u) {
        if (u == null || u.isEmpty()) return "";
        String t = u.trim();
        if (t.startsWith("//")) return "https:" + t;
        if (t.startsWith("http://")) return "https://" + t.substring(7);
        return t;
    }

    public String durationText() {
        return formatSeconds(durationSec);
    }

    public static String formatSeconds(long totalSec) {
        if (totalSec <= 0) return "";
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public static String formatCount(long n) {
        if (n <= 0) return "0";
        if (n >= 100000000L) return trimDecimal(n / 100000000.0) + "亿";
        if (n >= 10000L) return trimDecimal(n / 10000.0) + "万";
        return String.valueOf(n);
    }

    private static String trimDecimal(double v) {
        String s = String.format(Locale.US, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    public String bottomRightBadge() {
        if (progressSec > 5 && durationSec > 0 && progressSec < durationSec - 3) {
            return "已看 " + formatSeconds(progressSec) + " / " + durationText();
        }
        String d = durationText();
        if (!d.isEmpty()) return d;
        return badge == null ? "" : badge;
    }

    public String topLeftBadge() {
        if (badge != null && !badge.isEmpty()) return badge;
        if (rcmdReason != null && !rcmdReason.isEmpty()) return rcmdReason;
        return "";
    }

    public String subtitleLine() {
        StringBuilder sb = new StringBuilder();
        if (authorName != null && !authorName.isEmpty()) {
            sb.append("UP ").append(authorName);
        }
        if (viewCount > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(formatCount(viewCount)).append("播放");
        }
        if (danmakuCount > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(formatCount(danmakuCount)).append("弹幕");
        }
        return sb.toString();
    }

    public JSONObject toLocalJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("bvid", bvid);
            o.put("aid", aid);
            o.put("cid", cid);
            o.put("epId", epId);
            o.put("seasonId", seasonId);
            o.put("isPgc", isPgc);
            o.put("title", title);
            o.put("cover", fixCover());
            o.put("durationSec", durationSec);
            o.put("authorMid", authorMid);
            o.put("authorName", authorName);
            o.put("authorAvatar", fixAvatar());
            o.put("viewCount", viewCount);
            o.put("danmakuCount", danmakuCount);
            o.put("progressSec", progressSec);
            o.put("viewedAt", viewedAt);
            o.put("lastPartIndex", lastPartIndex);
            o.put("partCount", Math.max(partCount, pages.size()));
            if (tid > 0) o.put("tid", tid);
            if (tname != null && !tname.isEmpty()) o.put("tname", tname);
        } catch (Exception ignored) {}
        return o;
    }

    public static VideoItem fromLocalJson(JSONObject o) {
        if (o == null) return null;
        VideoItem v = new VideoItem();
        v.bvid = o.optString("bvid", "");
        v.aid = o.optLong("aid", 0);
        v.cid = o.optLong("cid", 0);
        v.epId = o.optLong("epId", 0);
        v.seasonId = o.optLong("seasonId", 0);
        v.isPgc = o.optBoolean("isPgc", false);
        v.title = o.optString("title", "");
        v.cover = o.optString("cover", "");
        v.durationSec = o.optInt("durationSec", 0);
        v.authorMid = o.optLong("authorMid", 0);
        v.authorName = o.optString("authorName", "");
        v.authorAvatar = o.optString("authorAvatar", "");
        v.viewCount = o.optLong("viewCount", 0);
        v.danmakuCount = o.optLong("danmakuCount", 0);
        v.progressSec = o.optLong("progressSec", 0);
        v.viewedAt = o.optLong("viewedAt", 0);
        v.lastPartIndex = o.optInt("lastPartIndex", 0);
        v.partCount = o.optInt("partCount", 0);
        v.tid = o.optInt("tid", 0);
        v.tname = o.optString("tname", "");
        return v.canonicalId().isEmpty() ? null : v;
    }

    public static int parseDurationString(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        String[] parts = raw.trim().split(":");
        int total = 0;
        try {
            for (String p : parts) {
                total = total * 60 + Integer.parseInt(p.trim());
            }
        } catch (Exception e) {
            return 0;
        }
        return total;
    }

    public static String stripHtmlTags(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replaceAll("<[^>]+>", "")
                .replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&#39;", "'")
                .trim();
    }
}

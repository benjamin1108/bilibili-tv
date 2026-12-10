package tv.bilibili.lite.util;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import tv.bilibili.lite.App;
import tv.bilibili.lite.model.VideoItem;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 持久化偏好设置与按账号隔离的本地历史、推荐去重库、搜索词与局域网投送收件箱。
 */
public final class Store {
    public static final class ShareEntry {
        public String targetType = "video"; // video, pgc, live
        public String id = "";              // BV..., ep..., ss..., room...
        public String title = "";
        public String from = "手机投送";
        public long time;

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("type", targetType);
                o.put("id", id);
                o.put("title", title);
                o.put("from", from);
                o.put("time", time);
            } catch (Exception ignored) {}
            return o;
        }

        static ShareEntry fromJson(JSONObject o) {
            if (o == null) return null;
            ShareEntry e = new ShareEntry();
            e.targetType = o.optString("type", "video");
            e.id = o.optString("id", "");
            e.title = o.optString("title", "");
            e.from = o.optString("from", "手机投送");
            e.time = o.optLong("time", 0L);
            return e.id.isEmpty() ? null : e;
        }
    }

    private final SharedPreferences prefs;

    public Store(Context context) {
        this.prefs = context.getSharedPreferences("bilitv_store", Context.MODE_PRIVATE);
    }

    private String acctSuffix() {
        try {
            App app = App.get();
            if (app != null && app.accounts() != null) {
                String id = app.accounts().activeAccountId();
                if (id != null && !id.isEmpty()) return "_" + id;
            }
        } catch (Throwable ignored) {}
        return "_guest";
    }

    // ---- 播放与解码设置
    public int preferredQualityQn() { return prefs.getInt("pref_qn", 116); } // 默认优先 1080P60 / 1080P
    public void setPreferredQualityQn(int qn) { prefs.edit().putInt("pref_qn", qn).apply(); }

    public boolean preferHevc() { return prefs.getBoolean("prefer_hevc", false); }
    public void setPreferHevc(boolean v) { prefs.edit().putBoolean("prefer_hevc", v).apply(); }

    public int speedIndex() { return prefs.getInt("speed_idx", 2); } // 0:0.5x, 1:0.75x, 2:1.0x, 3:1.25x, 4:1.5x, 5:2.0x
    public void setSpeedIndex(int idx) { prefs.edit().putInt("speed_idx", idx).apply(); }

    public boolean autoNext() { return prefs.getBoolean("auto_next", true); }
    public void setAutoNext(boolean v) { prefs.edit().putBoolean("auto_next", v).apply(); }

    // ---- 推荐流破圈探索比例（在个人兴趣流中无重复混入热门与少看分区内容）
    public static final int[] EXPLORE_RATIOS = {0, 15, 25, 35, 50, 65};
    public static final String[] EXPLORE_SHORT_LABELS = {
            "纯兴趣 0%", "破圈 15%", "破圈 25%", "破圈 35%", "破圈 50%", "破圈 65%"
    };
    public static final String[] EXPLORE_OPTION_LINES = {
            "纯个人兴趣 (0%)\t仅 B 站个性化推荐",
            "轻度探索 (15%)\t约每 7 条穿插 1 条热门/少看分区",
            "均衡破圈 (25% · 推荐)\t约每 4 条穿插 1 条热门/少看分区",
            "进阶拓宽 (35%)\t约每 3 条穿插 1 条跨领域内容",
            "五五均衡 (50%)\t个人兴趣与热门跨区各占一半",
            "深度漫游 (65%)\t大幅探索平时少看的热门与宝藏领域"
    };

    public int exploreRatioIndex() {
        int idx = prefs.getInt("explore_ratio_idx" + acctSuffix(), 2); // 默认 25% 均衡破圈
        return Math.max(0, Math.min(EXPLORE_RATIOS.length - 1, idx));
    }

    public void setExploreRatioIndex(int idx) {
        int clamped = Math.max(0, Math.min(EXPLORE_RATIOS.length - 1, idx));
        prefs.edit().putInt("explore_ratio_idx" + acctSuffix(), clamped).apply();
    }

    public int exploreRatioPercent() {
        return EXPLORE_RATIOS[exploreRatioIndex()];
    }

    public String exploreShortLabel() {
        return EXPLORE_SHORT_LABELS[exploreRatioIndex()];
    }

    /** 记录用户实际消费的内容一级分区频次，供破圈推荐引擎识别「平时不怎么看的领域」。 */
    public synchronized void recordRegionInterest(int mainRid, int weight) {
        if (mainRid <= 0 || weight <= 0) return;
        Map<Integer, Integer> counts = regionInterestCounts();
        int cur = counts.containsKey(mainRid) ? counts.get(mainRid) : 0;
        counts.put(mainRid, cur + weight);
        int total = 0;
        for (int v : counts.values()) total += v;
        if (total > 240) {
            for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
                e.setValue(Math.max(1, e.getValue() / 2));
            }
        }
        JSONObject obj = new JSONObject();
        for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
            try { obj.put(String.valueOf(e.getKey()), e.getValue()); } catch (Exception ignored) {}
        }
        prefs.edit().putString("region_interest" + acctSuffix(), obj.toString()).apply();
    }

    public synchronized Map<Integer, Integer> regionInterestCounts() {
        Map<Integer, Integer> out = new HashMap<>();
        String raw = prefs.getString("region_interest" + acctSuffix(), "{}");
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.optString(i, "");
                    int rid = Integer.parseInt(k);
                    int val = obj.optInt(k, 0);
                    if (rid > 0 && val > 0) out.put(rid, val);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---- 高可靠弹幕设置
    public boolean danmakuOn() { return prefs.getBoolean("dm_on", true); }
    public void setDanmakuOn(boolean on) { prefs.edit().putBoolean("dm_on", on).apply(); }

    /** 0=1/4屏, 1=半屏(默认), 2=3/4屏, 3=满屏 */
    public int danmakuArea() { return prefs.getInt("dm_area", 1); }
    public void setDanmakuArea(int idx) { prefs.edit().putInt("dm_area", idx).apply(); }

    /** 0=小, 1=标准(默认), 2=大, 3=超大 */
    public int danmakuSize() { return prefs.getInt("dm_size", 1); }
    public void setDanmakuSize(int idx) { prefs.edit().putInt("dm_size", idx).apply(); }

    /** 0=35%, 1=60%, 2=85%(默认), 3=100% */
    public int danmakuAlpha() { return prefs.getInt("dm_alpha", 2); }
    public void setDanmakuAlpha(int idx) { prefs.edit().putInt("dm_alpha", idx).apply(); }

    /** 0=慢, 1=标准(默认), 2=快 */
    public int danmakuSpeed() { return prefs.getInt("dm_speed", 1); }
    public void setDanmakuSpeed(int idx) { prefs.edit().putInt("dm_speed", idx).apply(); }

    /** 0=全开(不过滤), 1=标准智能过滤(weight>=3), 2=精选防刷屏(weight>=6) */
    public int danmakuShieldLevel() { return prefs.getInt("dm_shield", 0); }
    public void setDanmakuShieldLevel(int idx) { prefs.edit().putInt("dm_shield", idx).apply(); }

    public boolean danmakuAllowTop() { return prefs.getBoolean("dm_top", true); }
    public void setDanmakuAllowTop(boolean v) { prefs.edit().putBoolean("dm_top", v).apply(); }

    public boolean danmakuAllowBottom() { return prefs.getBoolean("dm_bottom", true); }
    public void setDanmakuAllowBottom(boolean v) { prefs.edit().putBoolean("dm_bottom", v).apply(); }

    public boolean danmakuAllowColor() { return prefs.getBoolean("dm_color", true); }
    public void setDanmakuAllowColor(boolean v) { prefs.edit().putBoolean("dm_color", v).apply(); }

    // ---- 推荐刷新计数与已看去重
    public synchronized int nextFreshIdx() {
        int cur = prefs.getInt("fresh_idx" + acctSuffix(), 0) + 1;
        prefs.edit().putInt("fresh_idx" + acctSuffix(), cur).apply();
        return cur;
    }

    public synchronized Set<String> seenFeedIds() {
        Set<String> out = new LinkedHashSet<>();
        String raw = prefs.getString("seen" + acctSuffix(), "");
        if (!raw.isEmpty()) {
            for (String s : raw.split(",")) {
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    public synchronized void markFeedSeen(String id) {
        if (id == null || id.isEmpty()) return;
        Set<String> set = seenFeedIds();
        set.remove(id);
        set.add(id);
        while (set.size() > 1500) {
            String first = set.iterator().next();
            set.remove(first);
        }
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        prefs.edit().putString("seen" + acctSuffix(), sb.toString()).apply();
    }

    // ---- 本地观看历史（带精确续播秒数）
    public synchronized List<VideoItem> localHistory() {
        List<VideoItem> list = new ArrayList<>();
        String raw = prefs.getString("history" + acctSuffix(), "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                VideoItem v = VideoItem.fromLocalJson(arr.optJSONObject(i));
                if (v != null) list.add(v);
            }
        } catch (Exception ignored) {}
        return list;
    }

    public synchronized void recordHistory(VideoItem item, long posMs) {
        if (item == null || item.canonicalId().isEmpty()) return;
        List<VideoItem> cur = localHistory();
        String cidKey = item.canonicalId();
        for (int i = cur.size() - 1; i >= 0; i--) {
            if (cidKey.equals(cur.get(i).canonicalId())) cur.remove(i);
        }
        item.progressSec = Math.max(0L, posMs / 1000L);
        item.viewedAt = System.currentTimeMillis() / 1000L;
        cur.add(0, item);
        while (cur.size() > 120) cur.remove(cur.size() - 1);
        JSONArray arr = new JSONArray();
        for (VideoItem v : cur) arr.put(v.toLocalJson());
        prefs.edit().putString("history" + acctSuffix(), arr.toString()).apply();
    }

    public synchronized void clearLocalHistory() {
        prefs.edit().remove("history" + acctSuffix()).apply();
    }

    // ---- 搜索历史
    public synchronized List<String> searchHistory() {
        List<String> out = new ArrayList<>();
        String raw = prefs.getString("search_hist" + acctSuffix(), "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized void addSearchHistory(String kw) {
        if (kw == null) return;
        String k = kw.trim();
        if (k.isEmpty()) return;
        List<String> list = searchHistory();
        list.remove(k);
        list.add(0, k);
        while (list.size() > 12) list.remove(list.size() - 1);
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        prefs.edit().putString("search_hist" + acctSuffix(), arr.toString()).apply();
    }

    public synchronized void clearSearchHistory() {
        prefs.edit().remove("search_hist" + acctSuffix()).apply();
    }

    // ---- 手机局域网投送收件箱
    public synchronized List<ShareEntry> shares() {
        List<ShareEntry> out = new ArrayList<>();
        String raw = prefs.getString("lan_shares", "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                ShareEntry e = ShareEntry.fromJson(arr.optJSONObject(i));
                if (e != null) out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized void addShare(ShareEntry entry) {
        if (entry == null || entry.id.isEmpty()) return;
        List<ShareEntry> list = shares();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (entry.id.equals(list.get(i).id)) list.remove(i);
        }
        list.add(0, entry);
        while (list.size() > 40) list.remove(list.size() - 1);
        JSONArray arr = new JSONArray();
        for (ShareEntry e : list) arr.put(e.toJson());
        prefs.edit().putString("lan_shares", arr.toString()).apply();
    }

    public synchronized void clearAccountData(String accountId) {
        if (accountId == null || accountId.isEmpty()) return;
        String s = "_" + accountId;
        prefs.edit()
                .remove("history" + s)
                .remove("seen" + s)
                .remove("search_hist" + s)
                .remove("fresh_idx" + s)
                .remove("region_interest" + s)
                .remove("explore_ratio_idx" + s)
                .apply();
    }
}

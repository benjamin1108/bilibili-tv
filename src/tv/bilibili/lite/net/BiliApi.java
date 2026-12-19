package tv.bilibili.lite.net;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.PlayStream;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.util.PlayRoute;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 直连 B 站 Web 端全量接口客户端（100% 同步网页版内容库，不受 OTT 牌照阉割限制）。
 */
public final class BiliApi {
    public static final int MAX_SEARCH_LENGTH = 100;
    private static final String[] SUGGESTION_FIELDS = {"term", "value", "name"};

    public static final class QrSession {
        public String url = "";
        public String qrcodeKey = "";
    }

    public static final class QrPollResult {
        public int code; // 0=成功, 86101=未扫码, 86090=已扫码未确认, 86038=已过期
        public String message = "";
        public String refreshToken = "";
    }

    private final CookieStore cookies;
    private final WbiSigner wbi;
    private final DanmakuRepository danmakuRepo;
    private final AtomicInteger sessionVersion = new AtomicInteger(1);
    private volatile boolean addingAccount;
    private volatile UserProfile cachedSelf;

    public BiliApi(Context context) {
        this.cookies = new CookieStore(context);
        this.wbi = new WbiSigner(this.cookies);
        this.danmakuRepo = new DanmakuRepository(this.cookies, this.wbi);
    }

    public CookieStore cookies() { return cookies; }
    public WbiSigner wbi() { return wbi; }
    public DanmakuRepository danmaku() { return danmakuRepo; }
    public int sessionVersion() { return sessionVersion.get(); }
    public boolean isAddingAccount() { return addingAccount; }
    public void setAddingAccount(boolean v) { addingAccount = v; }

    public boolean loggedIn() {
        return cookies.has("SESSDATA");
    }

    public long selfUid() {
        try {
            String s = cookies.get("DedeUserID");
            return s.isEmpty() ? 0L : Long.parseLong(s);
        } catch (Exception e) {
            return 0L;
        }
    }

    public String csrf() {
        return cookies.get("bili_jct");
    }

    public UserProfile cachedSelfProfile() {
        return cachedSelf;
    }

    public void prepareForAddAccount() {
        addingAccount = true;
        cookies.clearAuthOnlyKeepDevice();
        cachedSelf = null;
        sessionVersion.incrementAndGet();
    }

    public void restoreAccountSnapshot(JSONObject snapshot) {
        addingAccount = false;
        cookies.importSnapshot(snapshot);
        cachedSelf = null;
        wbi.invalidate();
        sessionVersion.incrementAndGet();
    }

    public void logoutCurrentSessionOnly() {
        addingAccount = false;
        cookies.clearAuthOnlyKeepDevice();
        cachedSelf = null;
        sessionVersion.incrementAndGet();
    }

    // ------------------------------------------------------------------ 1. 登录与当前用户
    public QrSession generateQr() throws Exception {
        wbi.ensureDeviceCookies();
        Http.Resp r = Http.get("https://passport.bilibili.com/x/passport-login/web/qrcode/generate",
                Http.map("Referer", "https://passport.bilibili.com/"), cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject d = root.optJSONObject("data");
        if (root.optInt("code", -1) != 0 || d == null) {
            throw new IllegalStateException(root.optString("message", "生成二维码失败"));
        }
        QrSession s = new QrSession();
        s.url = d.optString("url", "");
        s.qrcodeKey = d.optString("qrcode_key", "");
        return s;
    }

    public QrPollResult pollQr(String qrcodeKey) throws Exception {
        Http.Resp r = Http.get("https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key="
                        + Http.enc(qrcodeKey),
                Http.map("Referer", "https://passport.bilibili.com/"), cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject d = root.optJSONObject("data");
        QrPollResult out = new QrPollResult();
        if (d == null) {
            out.code = root.optInt("code", -1);
            out.message = root.optString("message", "轮询异常");
            return out;
        }
        out.code = d.optInt("code", -1);
        out.message = d.optString("message", "");
        out.refreshToken = d.optString("refresh_token", "");
        if (out.code == 0) {
            if (!out.refreshToken.isEmpty()) cookies.setRefreshToken(out.refreshToken);
            // Parse cross-domain url query fallback if Set-Cookie missed any auth param
            String redirectUrl = d.optString("url", "");
            if (!redirectUrl.isEmpty() && redirectUrl.contains("?")) {
                String qs = redirectUrl.substring(redirectUrl.indexOf('?') + 1);
                for (String pair : qs.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        String k = pair.substring(0, eq);
                        String v = pair.substring(eq + 1);
                        if (("SESSDATA".equals(k) || "bili_jct".equals(k)
                                || "DedeUserID".equals(k) || "DedeUserID__ckMd5".equals(k) || "sid".equals(k))
                                && !cookies.has(k)) {
                            cookies.put(k, v);
                        }
                    }
                }
            }
            wbi.invalidate();
            sessionVersion.incrementAndGet();
        }
        return out;
    }

    public UserProfile fetchSelfProfile() throws Exception {
        wbi.ensureDeviceCookies();
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/nav", null, cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject d = root.optJSONObject("data");
        if (d != null) wbi.updateFromNavData(d);
        if (root.optInt("code", -1) != 0 || d == null || !d.optBoolean("isLogin", false)) {
            cachedSelf = null;
            return null;
        }
        UserProfile u = new UserProfile();
        u.mid = d.optLong("mid", selfUid());
        u.name = d.optString("uname", "");
        u.avatar = VideoItem.normalizeUrl(d.optString("face", ""));
        u.coins = d.optDouble("money", 0.0);
        JSONObject lv = d.optJSONObject("level_info");
        if (lv != null) u.level = lv.optInt("current_level", 0);
        u.vipType = d.optInt("vipType", 0);
        u.vipStatus = d.optInt("vipStatus", 0);
        JSONObject vipLabel = d.optJSONObject("vip_label");
        if (vipLabel != null) u.vipLabel = vipLabel.optString("text", "");
        if (u.vipLabel.isEmpty() && u.isVip()) u.vipLabel = "大会员";

        try {
            Http.Resp st = Http.get("https://api.bilibili.com/x/web-interface/nav/stat", null, cookies);
            JSONObject sd = new JSONObject(st.text).optJSONObject("data");
            if (sd != null) {
                u.following = sd.optLong("following", 0);
                u.follower = sd.optLong("follower", 0);
            }
        } catch (Exception ignored) {}
        cachedSelf = u;
        return u;
    }

    // ------------------------------------------------------------------ 2. 首页推荐与全部分区
    public List<VideoItem> recommendFeed(int freshIdx, Set<String> excludeIds) throws Exception {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("ps", "30");
        p.put("fresh_type", "4");
        p.put("fresh_idx", String.valueOf(Math.max(1, freshIdx)));
        p.put("fresh_idx_1h", String.valueOf(Math.max(1, freshIdx)));
        p.put("feed_version", "V8");
        p.put("brush", String.valueOf(Math.max(1, freshIdx)));
        String url = "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd?" + wbi.signQuery(p);
        JSONObject root = getJsonWithWbiRetry(url, p, "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd");
        JSONObject d = root.optJSONObject("data");
        List<VideoItem> out = new ArrayList<>();
        if (d == null) return out;
        JSONArray items = d.optJSONArray("item");
        if (items == null) return out;
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            String gt = o.optString("goto", "av");
            if (!"av".equals(gt) && !gt.isEmpty()) continue; // Skip ad / live promotion cards
            VideoItem v = parseStandardArchive(o);
            if (v != null && (!v.bvid.isEmpty() || v.aid > 0)) {
                if (excludeIds != null && v.matchesAnyKey(excludeIds)) continue;
                out.add(v);
            }
        }
        return out;
    }

    /**
     * 分区热门与最新活跃投稿流（支持深度翻页与多时间窗自动延展）：
     * - 第 1..4 页拉取近 7 日高热度投稿，第 5..8 页自动延展至近 30 日，第 9 页起延展至近 120 日，确保无限下拉不断流；
     * - 同时交错该分区下 2~3 个主力二级子分区并去重。
     */
    public List<VideoItem> regionFeed(int rid, int page) throws Exception {
        wbi.ensureDeviceCookies();
        int[] subTids = mapRegionSubTids(rid);
        int pn = Math.max(1, page);
        int windowIdx = (pn - 1) / 4;
        int subPage = ((pn - 1) % 4) + 1;
        int lookbackDays = windowIdx == 0 ? 7 : (windowIdx == 1 ? 30 : 120);

        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("GMT+8"));
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+8"));
        if (windowIdx == 1) cal.add(Calendar.DAY_OF_YEAR, -7);
        else if (windowIdx >= 2) cal.add(Calendar.DAY_OF_YEAR, -30 * (windowIdx - 1));
        String timeTo = fmt.format(cal.getTime());
        cal.add(Calendar.DAY_OF_YEAR, -lookbackDays);
        String timeFrom = fmt.format(cal.getTime());

        List<List<VideoItem>> buckets = new ArrayList<>();
        int subLimit = Math.min(3, subTids.length);
        for (int s = 0; s < subLimit; s++) {
            buckets.add(fetchNewlistRank(subTids[s], subPage, 14, timeFrom, timeTo));
        }

        List<VideoItem> merged = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int maxLen = 0;
        for (List<VideoItem> b : buckets) if (b.size() > maxLen) maxLen = b.size();
        for (int i = 0; i < maxLen; i++) {
            for (List<VideoItem> b : buckets) {
                if (i < b.size()) {
                    VideoItem v = b.get(i);
                    if (!v.canonicalId().isEmpty() && !v.matchesAnyKey(seen)) {
                        v.registerKeys(seen);
                        merged.add(v);
                    }
                }
            }
        }
        if (!merged.isEmpty()) return merged;

        if (pn == 1) {
            return rankingFeed(rid);
        }
        return merged;
    }

    private List<VideoItem> fetchNewlistRank(int cateId, int page, int pageSize,
                                             String timeFrom, String timeTo) {
        List<VideoItem> out = new ArrayList<>();
        try {
            String url = "https://api.bilibili.com/x/web-interface/newlist_rank?search_type=video&view_type=hot_rank"
                    + "&cate_id=" + cateId
                    + "&page=" + page
                    + "&pagesize=" + pageSize
                    + "&time_from=" + timeFrom
                    + "&time_to=" + timeTo;
            Http.Resp r = Http.get(url, null, cookies);
            JSONObject root = new JSONObject(r.text);
            JSONObject d = root.optJSONObject("data");
            JSONArray arr = d == null ? null : d.optJSONArray("result");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                VideoItem v = parseStandardArchive(arr.optJSONObject(i));
                if (v != null && (!v.bvid.isEmpty() || v.aid > 0)) out.add(v);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static int[] mapRegionSubTids(int rid) {
        switch (rid) {
            case 1:   return new int[]{24, 27, 25};    // 动画：MAD·AMV + 综合 + MMD
            case 4:   return new int[]{17, 171, 172};  // 游戏：单机游戏 + 电子竞技 + 手机游戏
            case 36:  return new int[]{201, 124, 228}; // 知识：科学科普 + 社科·法律·心理 + 人文历史
            case 188: return new int[]{95, 230, 231};  // 科技：数码 + 软件应用 + 计算机技术
            case 181: return new int[]{182, 183, 85};  // 影视：影视杂谈 + 影视剪辑 + 短片
            case 3:   return new int[]{28, 31, 130};   // 音乐：原创音乐 + 翻唱 + 音乐综合
            case 211: return new int[]{76, 212, 213};  // 美食：美食制作 + 美食侦探 + 美食测评
            case 119: return new int[]{22, 26, 126};   // 鬼畜：鬼畜调教 + 音MAD + 人力VOCALOID
            case 160: return new int[]{138, 21, 161};  // 生活：搞笑 + 日常 + 手工
            case 234: return new int[]{235, 164, 236}; // 运动：篮球·足球 + 健身 + 竞技体育
            case 217: return new int[]{217, 75};       // 动物圈
            case 223: return new int[]{223, 258};      // 汽车
            case 129: return new int[]{20, 198};       // 舞蹈
            default:  return new int[]{rid};
        }
    }

    private volatile List<Integer> cachedWeeklyNumbers;

    // ------------------------------------------------------------------ 3. 热门 / 排行榜 / 每周必看 / 入站必刷
    public List<VideoItem> popularFeed(int page) throws Exception {
        wbi.ensureDeviceCookies();
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/popular?ps=24&pn=" + Math.max(1, page),
                null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        return parseArchiveArray(d == null ? null : d.optJSONArray("list"));
    }

    public List<VideoItem> rankingFeed(int rid) throws Exception {
        Map<String, String> p = Http.map("rid", String.valueOf(rid), "type", "all");
        String base = "https://api.bilibili.com/x/web-interface/ranking/v2";
        JSONObject root = getJsonWithWbiRetry(base + "?" + wbi.signQuery(p), p, base);
        JSONObject d = root.optJSONObject("data");
        List<VideoItem> list = parseArchiveArray(d == null ? null : d.optJSONArray("list"));
        for (int i = 0; i < list.size(); i++) {
            list.get(i).badge = "TOP " + (i + 1);
        }
        return list;
    }

    public List<VideoItem> preciousMustWatch() throws Exception {
        wbi.ensureDeviceCookies();
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/popular/precious?page_size=85&page=1",
                null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        return parseArchiveArray(d == null ? null : d.optJSONArray("list"));
    }

    public List<VideoItem> weeklyMustWatch() throws Exception {
        return weeklyMustWatch(1);
    }

    /** 按期数翻页获取「每周必看」（page=1 为最新期，page=2,3,4... 持续向历史往期无限回溯）。 */
    public List<VideoItem> weeklyMustWatch(int page) throws Exception {
        wbi.ensureDeviceCookies();
        List<Integer> nums = cachedWeeklyNumbers;
        if (nums == null || nums.isEmpty()) {
            Http.Resp s = Http.get("https://api.bilibili.com/x/web-interface/popular/series/list", null, cookies);
            JSONObject sd = new JSONObject(s.text).optJSONObject("data");
            List<Integer> parsed = new ArrayList<>();
            if (sd != null) {
                JSONArray list = sd.optJSONArray("list");
                if (list != null) {
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject item = list.optJSONObject(i);
                        int n = item == null ? 0 : item.optInt("number", 0);
                        if (n > 0) parsed.add(n);
                    }
                }
            }
            if (!parsed.isEmpty()) {
                cachedWeeklyNumbers = parsed;
                nums = parsed;
            }
        }
        int idx = Math.max(0, page - 1);
        if (nums != null && idx >= nums.size()) {
            return new ArrayList<>();
        }
        int targetNumber = (nums != null && !nums.isEmpty()) ? nums.get(idx) : 1;
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/popular/series/one?number=" + targetNumber,
                null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        List<VideoItem> list = parseArchiveArray(d == null ? null : d.optJSONArray("list"));
        for (VideoItem v : list) {
            if (v.badge == null || v.badge.isEmpty()) {
                v.badge = "第" + targetNumber + "期必看";
            }
        }
        return list;
    }

    // ------------------------------------------------------------------ 4. 番剧与影视 (PGC: 1=番剧, 4=国创, 2=电影, 3=纪录片, 5=电视剧, 7=综艺)
    public List<PgcSeason> pgcIndex(int seasonType, int page) throws Exception {
        wbi.ensureDeviceCookies();
        String url = "https://api.bilibili.com/pgc/season/index/result?st=" + seasonType
                + "&season_type=" + seasonType
                + "&type=1&order=3&sort=0&page=" + Math.max(1, page) + "&pagesize=24"
                + "&season_version=-1&spoken_language_type=-1&area=-1&is_finish=-1"
                + "&copyright=-1&season_status=-1&season_month=-1&year=-1&style_id=-1";
        Http.Resp r = Http.get(url, null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        List<PgcSeason> out = new ArrayList<>();
        if (d == null) return out;
        JSONArray arr = d.optJSONArray("list");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            PgcSeason s = new PgcSeason();
            s.seasonId = o.optLong("season_id", 0);
            s.mediaId = o.optLong("media_id", 0);
            s.seasonType = seasonType;
            s.title = VideoItem.stripHtmlTags(o.optString("title", ""));
            s.cover = VideoItem.normalizeUrl(o.optString("cover", ""));
            s.badge = o.optString("badge", "");
            s.score = o.optString("score", "");
            s.indexShow = o.optString("index_show", o.optString("order", ""));
            if (s.seasonId > 0) out.add(s);
        }
        return out;
    }

    public PgcSeason pgcSeasonDetail(long seasonId, long epId) throws Exception {
        wbi.ensureDeviceCookies();
        String param = seasonId > 0 ? ("season_id=" + seasonId) : ("ep_id=" + epId);
        Http.Resp r = Http.get("https://api.bilibili.com/pgc/view/web/season?" + param, null, cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject res = root.optJSONObject("result");
        if (res == null) res = root.optJSONObject("data");
        if (res == null) throw new IllegalStateException(root.optString("message", "番剧详情加载失败"));

        PgcSeason s = new PgcSeason();
        s.seasonId = res.optLong("season_id", seasonId);
        s.mediaId = res.optLong("media_id", 0);
        s.seasonType = res.optInt("type", 1);
        s.title = res.optString("season_title", res.optString("title", ""));
        s.cover = VideoItem.normalizeUrl(res.optString("cover", ""));
        s.horizontalCover = VideoItem.normalizeUrl(res.optString("bkg_cover", ""));
        s.evaluate = res.optString("evaluate", "");
        JSONObject rating = res.optJSONObject("rating");
        if (rating != null) s.score = String.valueOf(rating.optDouble("score", 0.0));
        JSONObject newEp = res.optJSONObject("new_ep");
        if (newEp != null) s.indexShow = newEp.optString("desc", "");
        JSONObject pub = res.optJSONObject("publish");
        if (pub != null) s.publishTime = pub.optString("pub_time_show", "");
        JSONObject stat = res.optJSONObject("stat");
        if (stat != null) {
            s.views = stat.optLong("views", 0);
            s.danmakus = stat.optLong("danmakus", 0);
            s.favorites = stat.optLong("favorites", 0);
        }
        JSONArray styles = res.optJSONArray("styles");
        if (styles != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < styles.length(); i++) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(styles.optString(i, ""));
            }
            s.styles = sb.toString();
        }
        JSONArray eps = res.optJSONArray("episodes");
        if (eps != null) {
            for (int i = 0; i < eps.length(); i++) {
                JSONObject eo = eps.optJSONObject(i);
                if (eo == null) continue;
                PgcSeason.Episode ep = new PgcSeason.Episode();
                ep.epId = eo.optLong("ep_id", eo.optLong("id", 0));
                ep.aid = eo.optLong("aid", 0);
                ep.cid = eo.optLong("cid", 0);
                ep.bvid = eo.optString("bvid", "");
                ep.title = eo.optString("title", "");
                ep.longTitle = eo.optString("long_title", "");
                ep.cover = VideoItem.normalizeUrl(eo.optString("cover", s.cover));
                ep.badge = eo.optString("badge", "");
                int durMs = eo.optInt("duration", 0);
                ep.durationSec = durMs > 10000 ? durMs / 1000 : durMs;
                if (ep.cid > 0) s.episodes.add(ep);
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ 5. 直播分区与多协议直播源
    public List<LiveRoom> liveRooms(int parentAreaId, int page) throws Exception {
        wbi.ensureDeviceCookies();
        Map<String, String> headers = Http.map("Referer", "https://live.bilibili.com/");
        int pn = Math.max(1, page);
        JSONObject root;
        if (parentAreaId <= 0) {
            Map<String, String> p = new LinkedHashMap<>();
            p.put("page", String.valueOf(pn));
            p.put("page_size", "20");
            p.put("platform", "web");
            String base = "https://api.live.bilibili.com/xlive/web-interface/v1/second/getUserRecommend";
            Http.Resp r = Http.get(base + "?" + wbi.signQuery(p), headers, cookies);
            root = new JSONObject(r.text);
            if (root.optInt("code", -1) != 0) {
                wbi.invalidate();
                r = Http.get(base + "?" + wbi.signQuery(p), headers, cookies);
                root = new JSONObject(r.text);
            }
        } else {
            // 直播子分区：room/v3/area/getRoomList 稳定免 -352 风控拦截
            String v3Url = "https://api.live.bilibili.com/room/v3/area/getRoomList?platform=web"
                    + "&parent_area_id=" + parentAreaId
                    + "&cate_id=0&area_id=0&sort_type=online"
                    + "&page=" + pn + "&page_size=20&tag_version=1";
            Http.Resp r = Http.get(v3Url, headers, cookies);
            root = new JSONObject(r.text);
        }
        JSONObject d = root.optJSONObject("data");
        List<LiveRoom> out = new ArrayList<>();
        if (d == null) return out;
        JSONArray list = d.optJSONArray("list");
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            LiveRoom rm = new LiveRoom();
            rm.roomId = o.optLong("roomid", 0);
            rm.uid = o.optLong("uid", 0);
            rm.title = VideoItem.stripHtmlTags(o.optString("title", ""));
            rm.uname = o.optString("uname", "");
            rm.face = VideoItem.normalizeUrl(o.optString("face", ""));
            String cov = o.optString("cover", "");
            if (cov.isEmpty()) cov = o.optString("user_cover", "");
            if (cov.isEmpty()) cov = o.optString("system_cover", "");
            rm.cover = VideoItem.normalizeUrl(cov);
            rm.areaName = o.optString("area_name", o.optString("area_v2_name", ""));
            rm.parentAreaName = o.optString("parent_name", o.optString("area_v2_parent_name", ""));
            rm.online = o.optLong("online", 0);
            JSONObject ws = o.optJSONObject("watched_show");
            if (ws != null) rm.watchedText = ws.optString("text_small", "");
            if (rm.roomId > 0) out.add(rm);
        }
        return out;
    }

    public LiveRoom resolveLivePlayInfo(LiveRoom baseRoom, int targetQn) throws Exception {
        long rid = baseRoom.roomId;
        int qn = targetQn > 0 ? targetQn : 10000;
        String url = "https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo?room_id=" + rid
                + "&protocol=0,1&format=0,1,2&codec=0,1&qn=" + qn + "&platform=web&ptype=8";
        Http.Resp r = Http.get(url, Http.map("Referer", "https://live.bilibili.com/" + rid), cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject d = root.optJSONObject("data");
        if (d == null) throw new IllegalStateException("直播间信息获取失败");
        baseRoom.roomId = d.optLong("room_id", rid);
        baseRoom.uid = d.optLong("uid", baseRoom.uid);
        baseRoom.liveStatus = d.optInt("live_status", 1);

        baseRoom.lines.clear();
        baseRoom.acceptQns.clear();
        JSONObject pinfo = d.optJSONObject("playurl_info");
        JSONObject playurl = pinfo == null ? null : pinfo.optJSONObject("playurl");
        if (playurl == null) return baseRoom;

        Map<Integer, String> qnDescMap = new LinkedHashMap<>();
        JSONArray gQn = playurl.optJSONArray("g_qn_desc");
        if (gQn != null) {
            for (int i = 0; i < gQn.length(); i++) {
                JSONObject qo = gQn.optJSONObject(i);
                if (qo != null) qnDescMap.put(qo.optInt("qn"), qo.optString("desc", ""));
            }
        }

        // Order: HLS (fmp4/ts) first for Media3 stability, then HTTP-FLV fallback!
        List<LiveRoom.StreamLine> hlsLines = new ArrayList<>();
        List<LiveRoom.StreamLine> flvLines = new ArrayList<>();
        JSONArray streams = playurl.optJSONArray("stream");
        if (streams != null) {
            for (int s = 0; s < streams.length(); s++) {
                JSONObject st = streams.optJSONObject(s);
                if (st == null) continue;
                String protoName = st.optString("protocol_name", "");
                JSONArray formats = st.optJSONArray("format");
                if (formats == null) continue;
                for (int f = 0; f < formats.length(); f++) {
                    JSONObject fmt = formats.optJSONObject(f);
                    if (fmt == null) continue;
                    String fmtName = fmt.optString("format_name", "");
                    JSONArray codecs = fmt.optJSONArray("codec");
                    if (codecs == null) continue;
                    for (int c = 0; c < codecs.length(); c++) {
                        JSONObject co = codecs.optJSONObject(c);
                        if (co == null) continue;
                        String codecName = co.optString("codec_name", "avc");
                        int curQn = co.optInt("current_qn", qn);
                        String baseUrl = co.optString("base_url", "");
                        JSONArray accept = co.optJSONArray("accept_qn");
                        if (accept != null) {
                            for (int a = 0; a < accept.length(); a++) {
                                int aq = accept.optInt(a, 0);
                                if (aq > 0 && !baseRoom.acceptQns.contains(aq)) baseRoom.acceptQns.add(aq);
                            }
                        }
                        JSONArray urlInfos = co.optJSONArray("url_info");
                        if (urlInfos == null) continue;
                        for (int u = 0; u < urlInfos.length(); u++) {
                            JSONObject ui = urlInfos.optJSONObject(u);
                            if (ui == null) continue;
                            String full = ui.optString("host", "") + baseUrl + ui.optString("extra", "");
                            if (full.isEmpty()) continue;
                            LiveRoom.StreamLine line = new LiveRoom.StreamLine();
                            line.protocol = protoName;
                            line.format = fmtName;
                            line.codec = codecName;
                            line.qn = curQn;
                            line.qualityDesc = qnDescMap.containsKey(curQn) ? qnDescMap.get(curQn) : LiveRoom.qnName(curQn);
                            line.url = full;
                            if (line.isHls()) hlsLines.add(line);
                            else flvLines.add(line);
                        }
                    }
                }
            }
        }
        baseRoom.lines.addAll(hlsLines);
        baseRoom.lines.addAll(flvLines);
        return baseRoom;
    }

    // ------------------------------------------------------------------ 6. 关注动态（登录态 · 支持 offset 无限翻页）
    public static final class DynamicFeedPage {
        public final List<VideoItem> items = new ArrayList<>();
        public String nextOffset = "";
        public boolean hasMore = false;
    }

    public List<VideoItem> dynamicVideoFeed(String offset) throws Exception {
        return dynamicVideoFeedPage(offset).items;
    }

    public DynamicFeedPage dynamicVideoFeedPage(String offset) throws Exception {
        DynamicFeedPage page = new DynamicFeedPage();
        if (!loggedIn()) return page;
        String url = "https://api.bilibili.com/x/polymer/web-dynamic/v1/feed/all?type=video&timezone_offset=-480";
        if (offset != null && !offset.isEmpty()) url += "&offset=" + Http.enc(offset);
        Http.Resp r = Http.get(url, null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        if (d == null) return page;
        page.nextOffset = d.optString("offset", "");
        page.hasMore = d.optBoolean("has_more", false);
        JSONArray items = d.optJSONArray("items");
        if (items == null) return page;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            JSONObject modules = it.optJSONObject("modules");
            if (modules == null) continue;
            JSONObject author = modules.optJSONObject("module_author");
            JSONObject dyn = modules.optJSONObject("module_dynamic");
            JSONObject major = dyn == null ? null : dyn.optJSONObject("major");
            JSONObject arc = major == null ? null : major.optJSONObject("archive");
            if (arc == null) continue;
            VideoItem v = new VideoItem();
            v.bvid = arc.optString("bvid", "");
            try { v.aid = Long.parseLong(arc.optString("aid", "0")); } catch (Exception ignored) {}
            v.title = VideoItem.stripHtmlTags(arc.optString("title", ""));
            v.cover = VideoItem.normalizeUrl(arc.optString("cover", ""));
            v.desc = arc.optString("desc", "");
            v.durationSec = VideoItem.parseDurationString(arc.optString("duration_text", ""));
            JSONObject stat = arc.optJSONObject("stat");
            if (stat != null) {
                v.viewCount = parseHumanCount(stat.optString("play", "0"));
                v.danmakuCount = parseHumanCount(stat.optString("danmaku", "0"));
            }
            if (author != null) {
                v.authorMid = author.optLong("mid", 0);
                v.authorName = author.optString("name", "");
                v.authorAvatar = VideoItem.normalizeUrl(author.optString("face", ""));
                String pubText = author.optString("pub_time", "");
                if (!pubText.isEmpty()) v.rcmdReason = pubText;
            }
            if (!v.bvid.isEmpty()) page.items.add(v);
        }
        return page;
    }

    // ------------------------------------------------------------------ 7. 全站搜索（联想 / 热搜词 + 视频 / 番剧 / 直播 / UP主）
    /** 仅在后台线程调用。联想不可用时由输入页保留本地候选，仍可提交原词。 */
    public List<String> searchSuggestions(String keyword) {
        String query = keyword == null ? "" : keyword.trim();
        if (query.isEmpty() || query.length() > MAX_SEARCH_LENGTH || query.contains("://")) {
            return Collections.emptyList();
        }
        String url = "https://s.search.bilibili.com/main/suggest?term=" + Http.enc(query)
                + "&main_ver=v1&highlight=0&func=suggest&suggest_type=accurate&sub_type=tag";
        try {
            Http.Resp response = Http.getAnonymous(url, 1500, 1800);
            if (response.status == 200) return parseSuggestions(new JSONObject(response.text), query);
        } catch (Exception ignored) {
            // 联想请求不重试，避免慢请求挤占正式搜索。
        }
        return Collections.emptyList();
    }

    static List<String> parseSuggestions(JSONObject root, String query) {
        if (root.optInt("code", -1) != 0) return Collections.emptyList();
        JSONObject result = root.optJSONObject("result");
        JSONArray tags = result == null ? root.optJSONArray("result") : result.optJSONArray("tag");
        if (tags == null) return Collections.emptyList();

        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        seen.add(query.toLowerCase(Locale.ROOT));
        for (int i = 0; i < tags.length() && out.size() < 10; i++) {
            Object item = tags.opt(i);
            String word = item instanceof String ? (String) item : "";
            if (item instanceof JSONObject) {
                JSONObject tag = (JSONObject) item;
                // name 可能带 <em> 高亮，优先采用真实搜索词。
                for (String key : SUGGESTION_FIELDS) {
                    Object value = tag.opt(key);
                    if (value instanceof String && !((String) value).trim().isEmpty()) {
                        word = (String) value;
                        break;
                    }
                }
            }
            word = VideoItem.stripHtmlTags(word);
            if (!word.isEmpty() && word.length() <= MAX_SEARCH_LENGTH && seen.add(word.toLowerCase(Locale.ROOT))) {
                out.add(word);
            }
        }
        return out;
    }

    public List<String> hotSearchKeywords() {
        List<String> out = new ArrayList<>();
        try {
            String base = "https://api.bilibili.com/x/web-interface/wbi/search/square";
            Map<String, String> p = Http.map("limit", "10");
            JSONObject root = getJsonWithWbiRetry(base + "?" + wbi.signQuery(p), p, base);
            JSONObject d = root.optJSONObject("data");
            JSONObject tr = d == null ? null : d.optJSONObject("trending");
            JSONArray list = tr == null ? null : tr.optJSONArray("list");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o != null) {
                        String kw = o.optString("keyword", o.optString("show_name", "")).trim();
                        if (!kw.isEmpty()) out.add(kw);
                    }
                }
            }
        } catch (Exception ignored) {}
        if (out.isEmpty()) {
            try {
                Http.Resp r = Http.get("https://s.search.bilibili.com/main/hotword", null, cookies);
                JSONArray list = new JSONObject(r.text).optJSONArray("list");
                if (list != null) {
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject o = list.optJSONObject(i);
                        if (o != null) {
                            String kw = o.optString("keyword", o.optString("show_name", "")).trim();
                            if (!kw.isEmpty()) out.add(kw);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    public List<VideoItem> searchVideos(String keyword, int page) throws Exception {
        JSONArray arr = rawSearchType("video", keyword, page);
        List<VideoItem> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            VideoItem v = new VideoItem();
            v.bvid = o.optString("bvid", "");
            v.aid = o.optLong("aid", o.optLong("id", 0));
            v.title = VideoItem.stripHtmlTags(o.optString("title", ""));
            v.cover = VideoItem.normalizeUrl(o.optString("pic", ""));
            v.desc = VideoItem.stripHtmlTags(o.optString("description", ""));
            v.authorMid = o.optLong("mid", 0);
            v.authorName = o.optString("author", "");
            v.authorAvatar = VideoItem.normalizeUrl(o.optString("upic", ""));
            v.viewCount = o.optLong("play", 0);
            v.danmakuCount = o.optLong("video_review", o.optLong("danmaku", 0));
            v.durationSec = VideoItem.parseDurationString(o.optString("duration", ""));
            v.pubDate = o.optLong("pubdate", 0);
            if (!v.bvid.isEmpty() || v.aid > 0) out.add(v);
        }
        return out;
    }

    public List<PgcSeason> searchPgc(String keyword, int page) throws Exception {
        List<PgcSeason> out = new ArrayList<>();
        Exception failure = null;
        for (String st : new String[]{"media_bangumi", "media_ft"}) {
            if (page > 1 && "media_ft".equals(st)) continue;
            JSONArray arr;
            try {
                arr = rawSearchType(st, keyword, page);
            } catch (Exception error) {
                failure = error;
                continue;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                PgcSeason s = new PgcSeason();
                s.seasonId = o.optLong("season_id", 0);
                s.mediaId = o.optLong("media_id", 0);
                s.title = VideoItem.stripHtmlTags(o.optString("title", ""));
                s.cover = VideoItem.normalizeUrl(o.optString("cover", ""));
                s.badge = o.optString("season_type_name", "");
                s.indexShow = o.optString("index_show", "");
                JSONObject ms = o.optJSONObject("media_score");
                if (ms != null && ms.optDouble("score", 0) > 0) {
                    s.score = String.valueOf(ms.optDouble("score"));
                }
                if (s.seasonId > 0) out.add(s);
            }
        }
        // 一个分类出错时仍展示另一个分类已有的结果。
        if (out.isEmpty() && failure != null) throw failure;
        return out;
    }

    public List<LiveRoom> searchLive(String keyword, int page) throws Exception {
        JSONArray arr = rawSearchType("live_room", keyword, page);
        List<LiveRoom> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            LiveRoom rm = new LiveRoom();
            rm.roomId = o.optLong("roomid", 0);
            rm.uid = o.optLong("uid", 0);
            rm.title = VideoItem.stripHtmlTags(o.optString("title", ""));
            rm.uname = VideoItem.stripHtmlTags(o.optString("uname", ""));
            rm.cover = VideoItem.normalizeUrl(o.optString("user_cover", o.optString("cover", "")));
            rm.face = VideoItem.normalizeUrl(o.optString("uface", ""));
            rm.areaName = o.optString("cate_name", "");
            rm.online = o.optLong("online", 0);
            if (rm.roomId > 0) out.add(rm);
        }
        return out;
    }

    public List<UserProfile> searchUsers(String keyword, int page) throws Exception {
        JSONArray arr = rawSearchType("bili_user", keyword, page);
        List<UserProfile> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            UserProfile u = new UserProfile();
            u.mid = o.optLong("mid", 0);
            u.name = VideoItem.stripHtmlTags(o.optString("uname", ""));
            u.avatar = VideoItem.normalizeUrl(o.optString("upic", ""));
            u.sign = o.optString("usign", "");
            u.level = o.optInt("level", 0);
            u.follower = o.optLong("fans", 0);
            u.archiveCount = o.optLong("videos", 0);
            if (u.mid > 0) out.add(u);
        }
        return out;
    }

    private JSONArray rawSearchType(String searchType, String keyword, int page) throws Exception {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("search_type", searchType);
        p.put("keyword", keyword);
        p.put("page", String.valueOf(Math.max(1, page)));
        p.put("page_size", "24");
        String base = "https://api.bilibili.com/x/web-interface/wbi/search/type";
        JSONObject root = getJsonWithWbiRetry(base + "?" + wbi.signQuery(p), p, base);
        return parseSearchResults(root);
    }

    static JSONArray parseSearchResults(JSONObject root) {
        int code = root.optInt("code", -1);
        if (code != 0) throw new IllegalStateException("搜索请求失败（" + code + "）");
        JSONObject data = root.optJSONObject("data");
        if (data == null) throw new IllegalStateException("搜索响应缺少数据");
        JSONArray result = data.optJSONArray("result");
        if (result != null) return result;
        // 部分分类零命中时会省略 result，最后一页之后也可能只有分页信息。
        if (data.isNull("result") && (data.has("result") || data.optInt("numResults", -1) == 0
                || data.optInt("page", 0) > data.optInt("numPages", Integer.MAX_VALUE))) {
            return new JSONArray();
        }
        throw new IllegalStateException("搜索结果格式异常");
    }

    // ------------------------------------------------------------------ 8. 视频详情、选流(DASH)、评论与三连互动
    public VideoItem videoDetail(String bvid, long aid) throws Exception {
        wbi.ensureDeviceCookies();
        String param = (bvid != null && !bvid.isEmpty()) ? ("bvid=" + Http.enc(bvid)) : ("aid=" + aid);
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/view?" + param, null, cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject d = root.optJSONObject("data");
        if (root.optInt("code", -1) != 0 || d == null) {
            throw new IllegalStateException(root.optString("message", "视频详情获取失败"));
        }
        VideoItem v = parseStandardArchive(d);
        if (v == null) throw new IllegalStateException("视频解析失败");

        // Parse multi-P pages
        JSONArray pages = d.optJSONArray("pages");
        if (pages != null) {
            for (int i = 0; i < pages.length(); i++) {
                JSONObject po = pages.optJSONObject(i);
                if (po == null) continue;
                VideoItem.PagePart part = new VideoItem.PagePart();
                part.cid = po.optLong("cid", 0);
                part.page = po.optInt("page", i + 1);
                part.partTitle = po.optString("part", "P" + part.page);
                part.durationSec = po.optInt("duration", 0);
                if (part.cid > 0) v.pages.add(part);
            }
        }
        if (v.cid <= 0 && !v.pages.isEmpty()) v.cid = v.pages.get(0).cid;

        // Parse UGC collection (合集)
        JSONObject season = d.optJSONObject("ugc_season");
        if (season != null) {
            v.seasonTitle = season.optString("title", "");
            JSONArray sections = season.optJSONArray("sections");
            if (sections != null) {
                for (int s = 0; s < sections.length(); s++) {
                    JSONObject sec = sections.optJSONObject(s);
                    JSONArray eps = sec == null ? null : sec.optJSONArray("episodes");
                    if (eps == null) continue;
                    for (int e = 0; e < eps.length(); e++) {
                        JSONObject eo = eps.optJSONObject(e);
                        if (eo == null) continue;
                        VideoItem ep = new VideoItem();
                        ep.bvid = eo.optString("bvid", "");
                        ep.aid = eo.optLong("aid", 0);
                        ep.cid = eo.optLong("cid", 0);
                        ep.title = eo.optString("title", "");
                        ep.authorMid = v.authorMid;
                        ep.authorName = v.authorName;
                        JSONObject arc = eo.optJSONObject("arc");
                        if (arc != null) {
                            ep.cover = VideoItem.normalizeUrl(arc.optString("pic", v.cover));
                            ep.durationSec = arc.optInt("duration", 0);
                        }
                        if (!ep.bvid.isEmpty() || ep.aid > 0) v.ugcEpisodes.add(ep);
                    }
                }
            }
        }

        // Check user like/coin/fav status if logged in
        if (loggedIn() && v.aid > 0) {
            try {
                Http.Resp rel = Http.get("https://api.bilibili.com/x/web-interface/archive/relation?aid=" + v.aid,
                        null, cookies);
                JSONObject rd = new JSONObject(rel.text).optJSONObject("data");
                if (rd != null) {
                    v.liked = rd.optBoolean("like", false);
                    v.favored = rd.optBoolean("favorite", false);
                    v.coinedCount = rd.optInt("coin", 0);
                }
            } catch (Exception ignored) {}
        }
        return v;
    }

    public List<VideoItem> relatedVideos(String bvid, long aid) throws Exception {
        String param = (bvid != null && !bvid.isEmpty()) ? ("bvid=" + Http.enc(bvid)) : ("aid=" + aid);
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/archive/related?" + param, null, cookies);
        return parseArchiveArray(new JSONObject(r.text).optJSONArray("data"));
    }

    public PlayStream resolvePlayStream(VideoItem video, long cid, int targetQn) throws Exception {
        int qn = targetQn > 0 ? targetQn : (loggedIn() ? 116 : 80);
        if (video.isPgc && (video.epId > 0 || cid > 0)) {
            String url = "https://api.bilibili.com/pgc/player/web/playurl?cid=" + cid
                    + (video.epId > 0 ? "&ep_id=" + video.epId : "")
                    + (video.bvid != null && !video.bvid.isEmpty() ? "&bvid=" + Http.enc(video.bvid) : "")
                    + "&qn=" + qn + "&fnval=4048&fnver=0&fourk=1";
            Http.Resp r = Http.get(url, null, cookies);
            JSONObject root = new JSONObject(r.text);
            JSONObject res = root.optJSONObject("result");
            if (res == null) res = root.optJSONObject("data");
            if (res == null) throw new IllegalStateException(root.optString("message", "番剧播放源不可用（可能需大会员）"));
            return parsePlayurlData(res);
        }

        Map<String, String> p = new LinkedHashMap<>();
        if (video.bvid != null && !video.bvid.isEmpty()) p.put("bvid", video.bvid);
        if (video.aid > 0) p.put("avid", String.valueOf(video.aid));
        p.put("cid", String.valueOf(cid));
        p.put("qn", String.valueOf(qn));
        p.put("fnval", "4048");
        p.put("fnver", "0");
        p.put("fourk", "1");
        if (!loggedIn()) p.put("try_look", "1"); // 游客模式下启用 1080P 高清流下发

        String base = "https://api.bilibili.com/x/player/wbi/playurl";
        JSONObject root = getJsonWithWbiRetry(base + "?" + wbi.signQuery(p), p, base);
        JSONObject d = root.optJSONObject("data");
        if (d == null) throw new IllegalStateException(root.optString("message", "获取视频流失败"));
        PlayStream ps = parsePlayurlData(d);

        // 游客模式下 Web DASH 默认限流 480P(32)：若目标 >=720P，自动补充请求 HTML5 high_quality=1 免费解锁 720P 高清直链！
        int maxDashQn = 0;
        for (PlayStream.DashTrack vt : ps.dashVideos) {
            if (vt.id > maxDashQn) maxDashQn = vt.id;
        }
        if (!loggedIn() && qn >= 64 && maxDashQn <= 32) {
            try {
                Map<String, String> hp = new LinkedHashMap<>();
                if (video.bvid != null && !video.bvid.isEmpty()) hp.put("bvid", video.bvid);
                if (video.aid > 0) hp.put("avid", String.valueOf(video.aid));
                hp.put("cid", String.valueOf(cid));
                hp.put("qn", "80");
                hp.put("fnval", "1");
                hp.put("platform", "html5");
                hp.put("high_quality", "1");
                JSONObject hroot = getJsonWithWbiRetry(base + "?" + wbi.signQuery(hp), hp, base);
                JSONObject hd = hroot.optJSONObject("data");
                if (hd != null && hd.optInt("quality", 0) > maxDashQn) {
                    PlayStream hps = parsePlayurlData(hd);
                    if (!hps.progressiveUrls.isEmpty()) {
                        ps.guestHdQn = hps.currentQn;
                        ps.guestHdUrls.addAll(hps.progressiveUrls);
                        if (!ps.acceptQualities.contains(hps.currentQn)) {
                            ps.acceptQualities.add(0, hps.currentQn);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return ps;
    }

    private PlayStream parsePlayurlData(JSONObject d) {
        PlayStream ps = new PlayStream();
        ps.currentQn = d.optInt("quality", 64);
        ps.durationMs = d.optLong("timelength", 0L);

        JSONArray aq = d.optJSONArray("accept_quality");
        if (aq != null) {
            for (int i = 0; i < aq.length(); i++) ps.acceptQualities.add(aq.optInt(i));
        }
        JSONArray ad = d.optJSONArray("accept_description");
        if (ad != null) {
            for (int i = 0; i < ad.length(); i++) ps.acceptDescriptions.add(ad.optString(i, ""));
        }

        JSONObject dash = d.optJSONObject("dash");
        if (dash != null) {
            JSONArray vids = dash.optJSONArray("video");
            if (vids != null) {
                for (int i = 0; i < vids.length(); i++) {
                    PlayStream.DashTrack t = parseDashTrack(vids.optJSONObject(i));
                    if (t != null && !t.urls.isEmpty()) ps.dashVideos.add(t);
                }
            }
            JSONArray auds = dash.optJSONArray("audio");
            if (auds != null) {
                for (int i = 0; i < auds.length(); i++) {
                    PlayStream.DashTrack t = parseDashTrack(auds.optJSONObject(i));
                    if (t != null && !t.urls.isEmpty()) ps.dashAudios.add(t);
                }
            }
            JSONObject flac = dash.optJSONObject("flac");
            if (flac != null && flac.optJSONObject("audio") != null) {
                PlayStream.DashTrack ft = parseDashTrack(flac.optJSONObject("audio"));
                if (ft != null && !ft.urls.isEmpty()) ps.dashAudios.add(ft);
            }
        }

        JSONArray durl = d.optJSONArray("durl");
        if (durl == null) durl = d.optJSONArray("durls");
        if (durl != null) {
            for (int i = 0; i < durl.length(); i++) {
                JSONObject seg = durl.optJSONObject(i);
                if (seg == null) continue;
                String u = seg.optString("url", "");
                if (!u.isEmpty()) ps.progressiveUrls.add(u);
                JSONArray bk = seg.optJSONArray("backup_url");
                if (bk != null) {
                    for (int k = 0; k < bk.length(); k++) {
                        String bu = bk.optString(k, "");
                        if (!bu.isEmpty()) ps.progressiveUrls.add(bu);
                    }
                }
            }
            PlayRoute.sortUrls(ps.progressiveUrls);
        }
        return ps;
    }

    private static PlayStream.DashTrack parseDashTrack(JSONObject o) {
        if (o == null) return null;
        PlayStream.DashTrack t = new PlayStream.DashTrack();
        t.id = o.optInt("id", 0);
        t.codecId = o.optInt("codecid", PlayStream.CODEC_AVC);
        t.codecs = o.optString("codecs", "");
        t.bandwidth = o.optLong("bandwidth", 0);
        t.width = o.optInt("width", 0);
        t.height = o.optInt("height", 0);
        t.frameRate = o.optString("frameRate", o.optString("frame_rate", ""));
        String base = o.optString("baseUrl", o.optString("base_url", ""));
        if (!base.isEmpty()) t.urls.add(base);
        JSONArray backups = o.optJSONArray("backupUrl");
        if (backups == null) backups = o.optJSONArray("backup_url");
        if (backups != null) {
            for (int i = 0; i < backups.length(); i++) {
                String bu = backups.optString(i, "");
                if (!bu.isEmpty() && !t.urls.contains(bu)) t.urls.add(bu);
            }
        }
        PlayRoute.sortUrls(t.urls);
        return t;
    }

    public List<UserProfile.Comment> videoComments(long aid, int page) throws Exception {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("oid", String.valueOf(aid));
        p.put("type", "1");
        p.put("mode", "3"); // 热度排序
        p.put("next", String.valueOf(Math.max(0, page - 1)));
        p.put("ps", "20");
        String base = "https://api.bilibili.com/x/v2/reply/wbi/main";
        JSONObject root = getJsonWithWbiRetry(base + "?" + wbi.signQuery(p), p, base);
        JSONObject d = root.optJSONObject("data");
        List<UserProfile.Comment> out = new ArrayList<>();
        if (d == null) return out;
        long upMid = 0;
        JSONObject upper = d.optJSONObject("upper");
        if (upper != null) upMid = upper.optLong("mid", 0);

        JSONObject top = d.optJSONObject("top");
        if (top != null && page <= 1) {
            UserProfile.Comment pinned = parseComment(top.optJSONObject("upper"), upMid);
            if (pinned != null) {
                pinned.message = "【置顶】" + pinned.message;
                out.add(pinned);
            }
        }
        JSONArray replies = d.optJSONArray("replies");
        if (replies != null) {
            for (int i = 0; i < replies.length(); i++) {
                UserProfile.Comment c = parseComment(replies.optJSONObject(i), upMid);
                if (c != null) out.add(c);
            }
        }
        return out;
    }

    private static UserProfile.Comment parseComment(JSONObject o, long upMid) {
        if (o == null) return null;
        UserProfile.Comment c = new UserProfile.Comment();
        c.rpid = o.optLong("rpid", 0);
        c.mid = o.optLong("mid", 0);
        c.isUp = upMid > 0 && c.mid == upMid;
        c.likeCount = o.optLong("like", 0);
        c.subReplyCount = o.optInt("rcount", 0);
        long ctime = o.optLong("ctime", 0);
        if (ctime > 0) {
            c.timeText = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ctime * 1000L));
        }
        JSONObject member = o.optJSONObject("member");
        if (member != null) {
            c.uname = member.optString("uname", "");
            c.avatar = VideoItem.normalizeUrl(member.optString("avatar", ""));
            JSONObject lv = member.optJSONObject("level_info");
            if (lv != null) c.level = lv.optInt("current_level", 0);
            JSONObject vip = member.optJSONObject("vip");
            if (vip != null) c.vip = vip.optInt("vipStatus", 0) == 1;
        }
        JSONObject content = o.optJSONObject("content");
        if (content != null) {
            c.message = content.optString("message", "").trim();
        }
        JSONObject rc = o.optJSONObject("reply_control");
        if (rc != null) {
            c.location = rc.optString("location", "");
            String td = rc.optString("time_desc", "");
            if (!td.isEmpty()) c.timeText = td;
        }
        JSONArray subs = o.optJSONArray("replies");
        if (subs != null) {
            for (int i = 0; i < subs.length(); i++) {
                UserProfile.Comment sc = parseComment(subs.optJSONObject(i), upMid);
                if (sc != null) c.replies.add(sc);
            }
        }
        return c.message.isEmpty() ? null : c;
    }

    public boolean likeVideo(long aid, boolean like) throws Exception {
        if (!loggedIn()) throw new IllegalStateException("请先扫码登录");
        String body = Http.query(Http.map(
                "aid", String.valueOf(aid),
                "like", like ? "1" : "2",
                "csrf", csrf()));
        Http.Resp r = Http.postForm("https://api.bilibili.com/x/web-interface/archive/like", null, body, cookies);
        JSONObject root = new JSONObject(r.text);
        int code = root.optInt("code", -1);
        return code == 0 || code == 65006;
    }

    public boolean coinVideo(long aid, int count, boolean alsoLike) throws Exception {
        if (!loggedIn()) throw new IllegalStateException("请先扫码登录");
        String body = Http.query(Http.map(
                "aid", String.valueOf(aid),
                "multiply", String.valueOf(Math.max(1, Math.min(2, count))),
                "select_like", alsoLike ? "1" : "0",
                "csrf", csrf()));
        Http.Resp r = Http.postForm("https://api.bilibili.com/x/web-interface/coin/add", null, body, cookies);
        JSONObject root = new JSONObject(r.text);
        int code = root.optInt("code", -1);
        if (code != 0 && code != 34005) {
            throw new IllegalStateException(root.optString("message", "投币失败"));
        }
        return true;
    }

    public boolean tripleCombo(long aid) throws Exception {
        if (!loggedIn()) throw new IllegalStateException("请先扫码登录");
        String body = Http.query(Http.map("aid", String.valueOf(aid), "csrf", csrf()));
        Http.Resp r = Http.postForm("https://api.bilibili.com/x/web-interface/archive/like/triple", null, body, cookies);
        JSONObject root = new JSONObject(r.text);
        return root.optInt("code", -1) == 0;
    }

    public boolean favVideo(long aid, long folderMediaId, boolean add) throws Exception {
        if (!loggedIn()) throw new IllegalStateException("请先扫码登录");
        Map<String, String> p = new LinkedHashMap<>();
        p.put("rid", String.valueOf(aid));
        p.put("type", "2");
        p.put("add_media_ids", add ? String.valueOf(folderMediaId) : "");
        p.put("del_media_ids", add ? "" : String.valueOf(folderMediaId));
        p.put("csrf", csrf());
        Http.Resp r = Http.postForm("https://api.bilibili.com/x/v3/fav/resource/deal", null, Http.query(p), cookies);
        return new JSONObject(r.text).optInt("code", -1) == 0;
    }

    public void reportProgress(long aid, long cid, long progressSec) {
        if (!loggedIn() || aid <= 0 || cid <= 0) return;
        try {
            String body = Http.query(Http.map(
                    "aid", String.valueOf(aid),
                    "cid", String.valueOf(cid),
                    "progress", String.valueOf(Math.max(0L, progressSec)),
                    "platform", "android",
                    "csrf", csrf()));
            Http.postForm("https://api.bilibili.com/x/v2/history/report", null, body, cookies);
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ 9. UP 主空间与关注
    public UserProfile upProfile(long mid) throws Exception {
        wbi.ensureDeviceCookies();
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/card?mid=" + mid + "&photo=true",
                null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        if (d == null) throw new IllegalStateException("获取 UP 主信息失败");
        JSONObject card = d.optJSONObject("card");
        UserProfile u = new UserProfile();
        u.mid = mid;
        u.isFollowed = d.optBoolean("following", false);
        u.archiveCount = d.optLong("archive_count", 0);
        if (card != null) {
            u.name = card.optString("name", "");
            u.avatar = VideoItem.normalizeUrl(card.optString("face", ""));
            u.sign = card.optString("sign", "");
            u.follower = card.optLong("fans", 0);
            u.following = card.optLong("attention", 0);
            JSONObject lv = card.optJSONObject("level_info");
            if (lv != null) u.level = lv.optInt("current_level", 0);
            JSONObject vip = card.optJSONObject("vip");
            if (vip != null) {
                u.vipType = vip.optInt("vipType", 0);
                u.vipStatus = vip.optInt("vipStatus", 0);
            }
        }
        return u;
    }

    public List<VideoItem> upVideos(long mid, int page, String authorName) throws Exception {
        wbi.ensureDeviceCookies();
        // Primary: recArchivesByKeywords avoids unauthenticated WebGL dm_img_list -352 risk controls!
        Http.Resp r = Http.get("https://api.bilibili.com/x/series/recArchivesByKeywords?mid=" + mid
                + "&keywords=&ps=24&pn=" + Math.max(1, page), null, cookies);
        JSONObject root = new JSONObject(r.text);
        JSONObject d = root.optJSONObject("data");
        JSONArray archives = d == null ? null : d.optJSONArray("archives");
        List<VideoItem> out = new ArrayList<>();
        if (archives != null && archives.length() > 0) {
            for (int i = 0; i < archives.length(); i++) {
                JSONObject o = archives.optJSONObject(i);
                VideoItem v = parseStandardArchive(o);
                if (v != null) {
                    if (v.authorMid <= 0) v.authorMid = mid;
                    if (v.authorName.isEmpty() && authorName != null) v.authorName = authorName;
                    out.add(v);
                }
            }
            return out;
        }
        // Fallback: WBI space arc search
        Map<String, String> p = Http.map(
                "mid", String.valueOf(mid),
                "ps", "24",
                "tid", "0",
                "pn", String.valueOf(Math.max(1, page)),
                "order", "pubdate");
        String base = "https://api.bilibili.com/x/space/wbi/arc/search";
        JSONObject wroot = getJsonWithWbiRetry(base + "?" + wbi.signQuery(p), p, base);
        JSONObject wd = wroot.optJSONObject("data");
        JSONObject listObj = wd == null ? null : wd.optJSONObject("list");
        JSONArray vlist = listObj == null ? null : listObj.optJSONArray("vlist");
        if (vlist != null) {
            for (int i = 0; i < vlist.length(); i++) {
                JSONObject o = vlist.optJSONObject(i);
                if (o == null) continue;
                VideoItem v = new VideoItem();
                v.bvid = o.optString("bvid", "");
                v.aid = o.optLong("aid", 0);
                v.title = VideoItem.stripHtmlTags(o.optString("title", ""));
                v.cover = VideoItem.normalizeUrl(o.optString("pic", ""));
                v.desc = o.optString("description", "");
                v.authorMid = mid;
                v.authorName = o.optString("author", authorName == null ? "" : authorName);
                v.viewCount = o.optLong("play", 0);
                v.danmakuCount = o.optLong("video_review", 0);
                v.durationSec = VideoItem.parseDurationString(o.optString("length", ""));
                if (!v.bvid.isEmpty()) out.add(v);
            }
        }
        return out;
    }

    public boolean followUp(long mid, boolean follow) throws Exception {
        if (!loggedIn()) throw new IllegalStateException("请先扫码登录");
        String body = Http.query(Http.map(
                "fid", String.valueOf(mid),
                "act", follow ? "1" : "2",
                "re_src", "11",
                "csrf", csrf()));
        Http.Resp r = Http.postForm("https://api.bilibili.com/x/relation/modify", null, body, cookies);
        return new JSONObject(r.text).optInt("code", -1) == 0;
    }

    // ------------------------------------------------------------------ 10. 云端历史、稍后再看与收藏夹
    public List<VideoItem> cloudHistory() throws Exception {
        if (!loggedIn()) return new ArrayList<>();
        Http.Resp r = Http.get("https://api.bilibili.com/x/web-interface/history/cursor?ps=30&type=archive",
                null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        JSONArray list = d == null ? null : d.optJSONArray("list");
        List<VideoItem> out = new ArrayList<>();
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            JSONObject hist = o.optJSONObject("history");
            String bvid = hist != null ? hist.optString("bvid", "") : o.optString("bvid", "");
            long oid = hist != null ? hist.optLong("oid", 0) : 0;
            String biz = hist != null ? hist.optString("business", "archive") : "archive";
            if (!"archive".equals(biz) && !"pgc".equals(biz)) continue;

            VideoItem v = new VideoItem();
            v.bvid = bvid;
            v.aid = oid;
            v.cid = hist != null ? hist.optLong("cid", 0) : 0;
            if ("pgc".equals(biz)) {
                v.isPgc = true;
                v.epId = hist != null ? hist.optLong("epid", 0) : 0;
            }
            v.title = o.optString("title", "");
            v.cover = VideoItem.normalizeUrl(o.optString("cover", ""));
            if (v.cover.isEmpty()) {
                JSONArray covers = o.optJSONArray("covers");
                if (covers != null && covers.length() > 0) v.cover = VideoItem.normalizeUrl(covers.optString(0));
            }
            v.authorMid = o.optLong("author_mid", 0);
            v.authorName = o.optString("author_name", o.optString("show_title", ""));
            v.authorAvatar = VideoItem.normalizeUrl(o.optString("author_face", ""));
            v.durationSec = o.optInt("duration", 0);
            v.progressSec = Math.max(0L, o.optLong("progress", 0));
            v.viewedAt = o.optLong("view_at", 0);
            if (!v.canonicalId().isEmpty()) out.add(v);
        }
        return out;
    }

    public List<VideoItem> toViewList() throws Exception {
        if (!loggedIn()) return new ArrayList<>();
        Http.Resp r = Http.get("https://api.bilibili.com/x/v2/history/toview/web", null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        return parseArchiveArray(d == null ? null : d.optJSONArray("list"));
    }

    public List<UserProfile.FavFolder> favFolders() throws Exception {
        List<UserProfile.FavFolder> out = new ArrayList<>();
        long uid = selfUid();
        if (!loggedIn() || uid <= 0) return out;
        Http.Resp r = Http.get("https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=" + uid,
                null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        JSONArray list = d == null ? null : d.optJSONArray("list");
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            UserProfile.FavFolder f = new UserProfile.FavFolder();
            f.id = o.optLong("id", 0);
            f.title = o.optString("title", "默认收藏夹");
            f.mediaCount = o.optInt("media_count", 0);
            if (f.id > 0) out.add(f);
        }
        return out;
    }

    public List<VideoItem> favFolderVideos(long mediaId, int page) throws Exception {
        if (!loggedIn() || mediaId <= 0) return new ArrayList<>();
        Http.Resp r = Http.get("https://api.bilibili.com/x/v3/fav/resource/list?media_id=" + mediaId
                + "&pn=" + Math.max(1, page) + "&ps=20&platform=web", null, cookies);
        JSONObject d = new JSONObject(r.text).optJSONObject("data");
        JSONArray medias = d == null ? null : d.optJSONArray("medias");
        List<VideoItem> out = new ArrayList<>();
        if (medias == null) return out;
        for (int i = 0; i < medias.length(); i++) {
            JSONObject o = medias.optJSONObject(i);
            if (o == null) continue;
            if (o.optInt("attr", 0) != 0 && "已失效视频".equals(o.optString("title"))) continue;
            VideoItem v = new VideoItem();
            v.bvid = o.optString("bvid", "");
            v.aid = o.optLong("id", 0);
            v.title = o.optString("title", "");
            v.cover = VideoItem.normalizeUrl(o.optString("cover", ""));
            v.durationSec = o.optInt("duration", 0);
            JSONObject upper = o.optJSONObject("upper");
            if (upper != null) {
                v.authorMid = upper.optLong("mid", 0);
                v.authorName = upper.optString("name", "");
                v.authorAvatar = VideoItem.normalizeUrl(upper.optString("face", ""));
            }
            JSONObject cnt = o.optJSONObject("cnt_info");
            if (cnt != null) {
                v.viewCount = cnt.optLong("play", 0);
                v.danmakuCount = cnt.optLong("danmaku", 0);
            }
            if (!v.bvid.isEmpty()) out.add(v);
        }
        return out;
    }

    // ------------------------------------------------------------------ Helpers
    private JSONObject getJsonWithWbiRetry(String signedUrl, Map<String, String> params, String baseUrl) throws Exception {
        Http.Resp r = Http.get(signedUrl, null, cookies);
        JSONObject root = new JSONObject(r.text);
        int code = root.optInt("code", 0);
        if (code == -352 || code == -403 || r.status == 412) {
            wbi.invalidate();
            Http.Resp r2 = Http.get(baseUrl + "?" + wbi.signQuery(params), null, cookies);
            root = new JSONObject(r2.text);
        }
        return root;
    }

    private static List<VideoItem> parseArchiveArray(JSONArray arr) {
        List<VideoItem> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            VideoItem v = parseStandardArchive(arr.optJSONObject(i));
            if (v != null && (!v.bvid.isEmpty() || v.aid > 0)) out.add(v);
        }
        return out;
    }

    public static VideoItem parseStandardArchive(JSONObject o) {
        if (o == null) return null;
        VideoItem v = new VideoItem();
        v.bvid = o.optString("bvid", "");
        v.aid = o.optLong("aid", o.optLong("id", 0));
        v.cid = o.optLong("cid", 0);
        v.title = VideoItem.stripHtmlTags(o.optString("title", ""));
        v.cover = VideoItem.normalizeUrl(o.optString("pic", o.optString("cover", "")));
        v.desc = o.optString("desc", "");
        v.durationSec = o.optInt("duration", 0);
        v.pubDate = o.optLong("pubdate", o.optLong("ctime", 0));
        v.tid = o.optInt("tid", o.optInt("typeid", 0));
        v.tname = o.optString("tname", o.optString("typename", ""));

        JSONObject owner = o.optJSONObject("owner");
        if (owner != null) {
            v.authorMid = owner.optLong("mid", 0);
            v.authorName = owner.optString("name", "");
            v.authorAvatar = VideoItem.normalizeUrl(owner.optString("face", ""));
        } else {
            v.authorMid = o.optLong("mid", 0);
            v.authorName = o.optString("author", "");
        }

        JSONObject stat = o.optJSONObject("stat");
        if (stat != null) {
            v.viewCount = stat.optLong("view", stat.optLong("play", 0));
            v.danmakuCount = stat.optLong("danmaku", stat.optLong("video_review", 0));
            v.likeCount = stat.optLong("like", 0);
            v.coinCount = stat.optLong("coin", 0);
            v.favCount = stat.optLong("favorite", 0);
            v.shareCount = stat.optLong("share", 0);
            v.replyCount = stat.optLong("reply", 0);
        } else {
            v.viewCount = parseHumanCount(o.optString("play", "0"));
            v.danmakuCount = o.optLong("video_review", o.optLong("danmaku", 0));
            v.favCount = o.optLong("favorites", 0);
            v.replyCount = o.optLong("review", 0);
        }

        JSONObject rcmd = o.optJSONObject("rcmd_reason");
        if (rcmd != null) {
            v.rcmdReason = rcmd.optString("content", "");
        } else {
            v.rcmdReason = o.optString("rcmd_reason", "");
        }
        return v;
    }

    private static long parseHumanCount(String s) {
        if (s == null || s.isEmpty()) return 0;
        String t = s.trim().replace(",", "");
        try {
            if (t.endsWith("亿")) return Math.round(Double.parseDouble(t.substring(0, t.length() - 1)) * 100000000L);
            if (t.endsWith("万")) return Math.round(Double.parseDouble(t.substring(0, t.length() - 1)) * 10000L);
            return Long.parseLong(t);
        } catch (Exception e) {
            return 0;
        }
    }
}

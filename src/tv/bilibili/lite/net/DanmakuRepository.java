package tv.bilibili.lite.net;

import tv.bilibili.lite.model.DanmakuElem;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Diag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 高可靠双源弹幕仓库（彻底解决 TV 端“弹幕时不时不出现”的核心引擎）：
 * 1) 主源：WBI 签名的 Protobuf 6 分钟分片接口（x/v2/dm/wbi/web/seg.so），支持分片状态机、预取与最多 3 次退避重试；
 * 2) 双保险全量源：XML 全时间轴弹幕流（x/v1/dm/list.so + comment.bilibili.com/{cid}.xml 自动无头 deflate 解压），
 *    起播即并行拉取并按 dmid 去重合并，确保哪怕某个 Protobuf 分片遭遇风控或网络抖动，整部视频从头到尾依然有完整弹幕！
 * 3) 按 cid 内存缓存 Timeline，切换清晰度/编码器或快进回退时 0 毫秒保留全部已加载弹幕。
 */
public final class DanmakuRepository {
    public static final long SEGMENT_DURATION_MS = 360_000L; // B 站每分片固定 6 分钟
    private static final int STATE_IDLE = 0;
    private static final int STATE_LOADING = 1;
    private static final int STATE_LOADED = 2;
    private static final int STATE_FAILED = 3;

    public interface UpdateListener {
        void onTimelineUpdated(Timeline timeline, int totalCount, String sourceSummary);
    }

    public static final class Timeline {
        public final long aid;
        public final long cid;
        private final Set<Long> seenIds = new HashSet<>();
        private final List<DanmakuElem> mutableAll = new ArrayList<>();
        private volatile List<DanmakuElem> snapshot = Collections.emptyList();
        private final Map<Integer, Integer> segState = new HashMap<>();
        private final Map<Integer, Integer> segFailures = new HashMap<>();
        private volatile boolean xmlDone;
        private volatile boolean xmlLoading;
        private volatile int pbCount;
        private volatile int xmlCount;
        private volatile int version;

        Timeline(long aid, long cid) {
            this.aid = aid;
            this.cid = cid;
        }

        public List<DanmakuElem> snapshot() {
            return snapshot;
        }

        public int totalCount() {
            return snapshot.size();
        }

        public int version() {
            return version;
        }

        public String statusSummary() {
            int total = snapshot.size();
            if (total > 0) {
                return "弹幕已就绪 " + total + " 条";
            }
            if (xmlLoading || hasLoadingSeg()) {
                return "正在同步弹幕…";
            }
            return "当前视频暂无弹幕";
        }

        private synchronized boolean hasLoadingSeg() {
            for (Integer st : segState.values()) {
                if (st != null && st == STATE_LOADING) return true;
            }
            return false;
        }

        synchronized int merge(List<DanmakuElem> incoming, boolean fromPb) {
            if (incoming == null || incoming.isEmpty()) return 0;
            int added = 0;
            for (DanmakuElem e : incoming) {
                if (e == null || e.content == null || e.content.isEmpty()) continue;
                long key = e.id != 0L ? e.id
                        : (((long) e.progressMs << 24) ^ (e.content.hashCode() & 0xFFFFFFL));
                if (seenIds.add(key)) {
                    mutableAll.add(e);
                    added++;
                }
            }
            if (added > 0) {
                if (fromPb) pbCount += added;
                else xmlCount += added;
                Collections.sort(mutableAll);
                snapshot = Collections.unmodifiableList(new ArrayList<>(mutableAll));
                version++;
            }
            return added;
        }

        public synchronized void insertLocal(DanmakuElem e) {
            if (e == null) return;
            mutableAll.add(e);
            Collections.sort(mutableAll);
            snapshot = Collections.unmodifiableList(new ArrayList<>(mutableAll));
            version++;
        }

        /** 二分查找 >= targetMs 的首条弹幕下标。 */
        public static int lowerBound(List<DanmakuElem> list, long targetMs) {
            int lo = 0, hi = list.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (list.get(mid).progressMs < targetMs) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }
    }

    private final CookieStore cookies;
    private final WbiSigner wbi;
    private final Map<Long, Timeline> cache = new LinkedHashMap<Long, Timeline>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Timeline> eldest) {
            return size() > 12;
        }
    };

    public DanmakuRepository(CookieStore cookies, WbiSigner wbi) {
        this.cookies = cookies;
        this.wbi = wbi;
    }

    public synchronized Timeline getOrCreate(long aid, long cid) {
        Timeline t = cache.get(cid);
        if (t == null) {
            t = new Timeline(aid, cid);
            cache.put(cid, t);
        }
        return t;
    }

    /**
     * 起播立即启动双通道加载：
     * 通道 A 拉取当前分片与下一分片 Protobuf；通道 B 并行拉取 XML 全时间轴兜底弹幕。
     */
    public Timeline bootstrap(final long aid, final long cid, long startPosMs,
                              long durationMs, final UpdateListener listener) {
        final Timeline timeline = getOrCreate(aid, cid);
        if (timeline.totalCount() > 0 && listener != null) {
            Async.ui(() -> listener.onTimelineUpdated(timeline, timeline.totalCount(), timeline.statusSummary()));
        }
        ensureWindowLoaded(timeline, Math.max(0L, startPosMs), durationMs, listener);
        ensureXmlFallbackLoaded(timeline, listener);
        return timeline;
    }

    /**
     * 播放器 500ms 守护协程与 Seek 事件调用：确保当前位置及未来 75 秒内的 6 分钟分片均已加载。
     */
    public void ensureWindowLoaded(final Timeline timeline, long posMs, long durationMs,
                                   final UpdateListener listener) {
        if (timeline == null || timeline.cid <= 0) return;
        int curSeg = (int) (Math.max(0L, posMs) / SEGMENT_DURATION_MS) + 1;
        int aheadSeg = (int) (Math.max(0L, posMs + 75_000L) / SEGMENT_DURATION_MS) + 1;
        int maxSeg = durationMs > 0
                ? Math.max(1, (int) ((durationMs + SEGMENT_DURATION_MS - 1) / SEGMENT_DURATION_MS))
                : Math.max(curSeg + 1, 10);

        requestSegment(timeline, curSeg, listener);
        if (aheadSeg != curSeg && aheadSeg <= maxSeg) {
            requestSegment(timeline, aheadSeg, listener);
        } else if (curSeg == 1 && maxSeg >= 2) {
            requestSegment(timeline, 2, listener);
        }
        if (!timeline.xmlDone && !timeline.xmlLoading) {
            ensureXmlFallbackLoaded(timeline, listener);
        }
    }

    private void requestSegment(final Timeline timeline, final int segIndex, final UpdateListener listener) {
        if (segIndex < 1) return;
        synchronized (timeline) {
            Integer st = timeline.segState.get(segIndex);
            if (st != null && (st == STATE_LOADING || st == STATE_LOADED)) return;
            Integer fails = timeline.segFailures.get(segIndex);
            if (fails != null && fails >= 3) return;
            timeline.segState.put(segIndex, STATE_LOADING);
        }

        Async.runBg(() -> {
            List<DanmakuElem> parsed = fetchProtobufSegment(timeline.aid, timeline.cid, segIndex);
            synchronized (timeline) {
                timeline.segState.put(segIndex, STATE_LOADED);
            }
            int added = timeline.merge(parsed, true);
            Diag.i("danmaku", "pb seg=" + segIndex + " cid=" + timeline.cid
                    + " parsed=" + parsed.size() + " added=" + added + " total=" + timeline.totalCount());
            return added;
        }, (added, err) -> {
            if (err != null) {
                synchronized (timeline) {
                    int fails = (timeline.segFailures.containsKey(segIndex) ? timeline.segFailures.get(segIndex) : 0) + 1;
                    timeline.segFailures.put(segIndex, fails);
                    timeline.segState.put(segIndex, STATE_FAILED);
                }
                Diag.w("danmaku", "pb seg=" + segIndex + " failed: " + err.getMessage());
            }
            if (listener != null) {
                listener.onTimelineUpdated(timeline, timeline.totalCount(), timeline.statusSummary());
            }
        });
    }

    private void ensureXmlFallbackLoaded(final Timeline timeline, final UpdateListener listener) {
        synchronized (timeline) {
            if (timeline.xmlDone || timeline.xmlLoading) return;
            timeline.xmlLoading = true;
        }
        Async.runBg(() -> {
            List<DanmakuElem> xmlList = fetchXmlAll(timeline.cid);
            int added = timeline.merge(xmlList, false);
            synchronized (timeline) {
                timeline.xmlDone = true;
                timeline.xmlLoading = false;
            }
            Diag.i("danmaku", "xml cid=" + timeline.cid + " parsed=" + xmlList.size()
                    + " added=" + added + " total=" + timeline.totalCount());
            return added;
        }, (added, err) -> {
            synchronized (timeline) {
                timeline.xmlLoading = false;
                if (err == null) timeline.xmlDone = true;
            }
            if (listener != null) {
                listener.onTimelineUpdated(timeline, timeline.totalCount(), timeline.statusSummary());
            }
        });
    }

    public List<DanmakuElem> fetchProtobufSegment(long aid, long cid, int segIndex) throws Exception {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("type", "1");
        p.put("oid", String.valueOf(cid));
        if (aid > 0) p.put("pid", String.valueOf(aid));
        p.put("segment_index", String.valueOf(segIndex));

        String url = "https://api.bilibili.com/x/v2/dm/wbi/web/seg.so?" + wbi.signQuery(p);
        Http.Resp r = Http.getBytes(url, null, cookies);
        if (r.status == 412 || r.status == 403 || (r.bytes != null && r.bytes.length < 32 && looksJsonError(r.bytes))) {
            wbi.invalidate();
            String retryUrl = "https://api.bilibili.com/x/v2/dm/wbi/web/seg.so?" + wbi.signQuery(p);
            r = Http.getBytes(retryUrl, null, cookies);
        }
        if (r.status != 200 || r.bytes == null || r.bytes.length == 0) {
            throw new IllegalStateException("HTTP " + r.status);
        }
        if (looksJsonError(r.bytes)) {
            throw new IllegalStateException("API JSON error instead of protobuf");
        }
        return ProtoWire.parseDmSegMobileReply(r.bytes);
    }

    public List<DanmakuElem> fetchXmlAll(long cid) throws Exception {
        Http.Resp r = Http.getBytes("https://api.bilibili.com/x/v1/dm/list.so?oid=" + cid, null, cookies);
        if (r.status == 200 && r.bytes != null && r.bytes.length > 32) {
            List<DanmakuElem> list = ProtoWire.parseXmlDanmaku(r.bytes);
            if (!list.isEmpty()) return list;
        }
        Http.Resp r2 = Http.getBytes("https://comment.bilibili.com/" + cid + ".xml", null, cookies);
        if (r2.status == 200 && r2.bytes != null && r2.bytes.length > 32) {
            return ProtoWire.parseXmlDanmaku(r2.bytes);
        }
        return Collections.emptyList();
    }

    private static boolean looksJsonError(byte[] b) {
        if (b == null || b.length == 0) return false;
        int first = b[0] & 0xff;
        return first == '{';
    }
}

package tv.bilibili.lite.util;

import tv.bilibili.lite.model.VideoItem;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全链路毫秒级播放记忆中枢：
 * 1) 索引多维主键（BV号 / av号 / ep番剧单集 / ss番剧整季 / 分P cid），彻底解决列表态与详情态字段不一致导致记忆丢失的问题；
 * 2) 精准记忆多P分集位置、番剧上次观看到第几话及毫秒进度；
 * 3) 记录本次冷启动会话内最近播放条目（供顶栏「继续播放」一键秒回），并支持所有卡片实时渲染底部观看进度条。
 */
public final class PlaybackMemory {
    public static final class Record {
        public String canonicalId = "";
        public String bvid = "";
        public long aid;
        public long cid;
        public long epId;
        public long seasonId;
        public boolean isPgc;
        public String title = "";
        public String cover = "";
        public String authorName = "";
        public int partIndex;
        public int partCount;
        public String partTitle = "";
        public long positionMs;
        public long durationMs;
        public boolean finished;
        public long updatedAtMs;

        public VideoItem toVideoItem() {
            VideoItem v = new VideoItem();
            v.bvid = bvid;
            v.aid = aid;
            v.cid = cid;
            v.epId = epId;
            v.seasonId = seasonId;
            v.isPgc = isPgc;
            v.title = title;
            v.cover = cover;
            v.authorName = authorName;
            v.durationSec = (int) (durationMs / 1000L);
            v.progressSec = finished ? 0L : (positionMs / 1000L);
            v.lastPartIndex = partIndex;
            v.partCount = partCount;
            return v;
        }
    }

    private static final int MAX_ENTRIES = 512;

    private static final Map<String, Record> BY_KEY = new LinkedHashMap<String, Record>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Record> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private static final Map<Long, Long> BY_CID_POS = new LinkedHashMap<Long, Long>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Long> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private static final Map<Long, Record> BY_SEASON = new LinkedHashMap<Long, Record>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Record> eldest) {
            return size() > 128;
        }
    };

    private static Record sessionLast;

    private PlaybackMemory() {}

    public static synchronized void hydrateFromHistory(List<VideoItem> history) {
        if (history == null || history.isEmpty()) return;
        Record newestUnfinished = null;
        // Traverse oldest -> newest so newest overwrites
        for (int i = history.size() - 1; i >= 0; i--) {
            VideoItem v = history.get(i);
            if (v == null || v.progressSec <= 1) continue;
            Record prev = findVideo(v);
            long itemTsMs = v.viewedAt > 0 ? (v.viewedAt * 1000L) : 0L;
            if (prev != null && prev.updatedAtMs > 0 && itemTsMs > 0 && prev.updatedAtMs > itemTsMs + 2000L) {
                if (!prev.finished && prev.positionMs >= 1000L) newestUnfinished = prev;
                continue;
            }
            long posMs = v.progressSec * 1000L;
            long durMs = v.durationSec > 0 ? v.durationSec * 1000L : 0L;
            boolean fin = durMs > 12_000L && posMs >= durMs - 2500L;
            Record r = buildRecord(v, v.cid, v.lastPartIndex, "", posMs, durMs, fin);
            if (itemTsMs > 0) r.updatedAtMs = itemTsMs;
            indexRecord(r, false);
            if (!r.finished && r.positionMs >= 1000L) {
                newestUnfinished = r;
            }
        }
        if (sessionLast == null && newestUnfinished != null) {
            sessionLast = newestUnfinished;
        }
    }

    /** 从 B 站云端历史补充跨端/升级前的观看进度（本地已有更新记录时绝不覆盖）。 */
    public static synchronized void hydrateFromCloudHistory(List<VideoItem> cloud) {
        if (cloud == null || cloud.isEmpty()) return;
        Record newestCandidate = null;
        for (int i = cloud.size() - 1; i >= 0; i--) {
            VideoItem v = cloud.get(i);
            if (v == null || v.progressSec <= 1) continue;
            Record prev = findVideo(v);
            long cloudTsMs = v.viewedAt > 0 ? (v.viewedAt * 1000L) : 0L;
            if (prev != null && prev.positionMs >= 1000L) {
                if (cloudTsMs <= 0L || prev.updatedAtMs >= cloudTsMs - 5000L) {
                    continue;
                }
            }
            long posMs = v.progressSec * 1000L;
            long durMs = v.durationSec > 0 ? v.durationSec * 1000L : 0L;
            boolean fin = durMs > 12_000L && posMs >= durMs - 2500L;
            if (fin) continue;
            Record r = buildRecord(v, v.cid, v.lastPartIndex, "", posMs, durMs, false);
            if (cloudTsMs > 0) r.updatedAtMs = cloudTsMs;
            indexRecord(r, false);
            newestCandidate = r;
        }
        if (sessionLast == null && newestCandidate != null) {
            sessionLast = newestCandidate;
        }
    }

    public static synchronized void save(VideoItem video, long cid, int partIndex, String partTitle,
                                         long posMs, long durationMs) {
        if (video == null) return;
        long effDur = durationMs > 0 ? durationMs : (video.durationSec > 0 ? video.durationSec * 1000L : 0L);
        boolean finished = effDur > 12_000L && posMs >= effDur - 2500L;
        if (!finished && posMs < 1000L) return;

        Record r = buildRecord(video, cid, partIndex, partTitle, finished ? effDur : posMs, effDur, finished);
        indexRecord(r, true);
    }

    public static synchronized void save(String videoKey, long cid, long posMs, long durationMs) {
        if (videoKey == null || videoKey.isEmpty()) return;
        boolean finished = durationMs > 12_000L && posMs >= durationMs - 2500L;
        if (!finished && posMs < 1000L) return;
        Record r = BY_KEY.get(videoKey);
        if (r == null) r = new Record();
        r.canonicalId = videoKey;
        if (videoKey.startsWith("BV")) r.bvid = videoKey;
        r.cid = cid;
        r.positionMs = finished ? 0L : posMs;
        r.durationMs = Math.max(r.durationMs, durationMs);
        r.finished = finished;
        r.updatedAtMs = System.currentTimeMillis();
        BY_KEY.put(videoKey, r);
        if (cid > 0) {
            if (finished) BY_CID_POS.remove(cid);
            else BY_CID_POS.put(cid, posMs);
        }
    }

    private static Record buildRecord(VideoItem v, long cid, int partIndex, String partTitle,
                                      long posMs, long durMs, boolean finished) {
        Record prev = findVideo(v);
        Record r = prev != null ? prev : new Record();
        r.canonicalId = v.canonicalId();
        if (v.bvid != null && !v.bvid.isEmpty()) r.bvid = v.bvid;
        if (v.aid > 0) r.aid = v.aid;
        if (cid > 0) r.cid = cid;
        else if (v.cid > 0) r.cid = v.cid;
        if (v.epId > 0) r.epId = v.epId;
        if (v.seasonId > 0) r.seasonId = v.seasonId;
        r.isPgc = v.isPgc || r.isPgc;
        if (v.title != null && !v.title.isEmpty()) r.title = v.title;
        if (v.cover != null && !v.cover.isEmpty()) r.cover = v.fixCover();
        if (v.authorName != null && !v.authorName.isEmpty()) r.authorName = v.authorName;
        r.partIndex = Math.max(0, partIndex);
        r.partCount = Math.max(v.partCount, v.pages.size());
        r.partTitle = partTitle == null ? "" : partTitle;
        r.positionMs = finished ? 0L : Math.max(0L, posMs);
        if (durMs > 0) r.durationMs = durMs;
        r.finished = finished;
        r.updatedAtMs = System.currentTimeMillis();
        return r;
    }

    private static void indexRecord(Record r, boolean markSessionActive) {
        if (r.canonicalId != null && !r.canonicalId.isEmpty()) BY_KEY.put(r.canonicalId, r);
        if (r.bvid != null && !r.bvid.isEmpty()) BY_KEY.put(r.bvid, r);
        if (r.aid > 0) BY_KEY.put("av" + r.aid, r);
        if (r.epId > 0) BY_KEY.put("ep" + r.epId, r);
        if (r.cid > 0) {
            if (r.finished) BY_CID_POS.remove(r.cid);
            else if (r.positionMs >= 1000L) BY_CID_POS.put(r.cid, r.positionMs);
        }
        if (r.seasonId > 0) {
            BY_SEASON.put(r.seasonId, r);
        }
        if (markSessionActive) {
            sessionLast = r;
        }
    }

    public static synchronized Record findVideo(VideoItem v) {
        if (v == null) return null;
        if (v.isPgc && v.epId > 0) {
            Record r = BY_KEY.get("ep" + v.epId);
            if (r != null) return r;
        }
        if (v.bvid != null && !v.bvid.isEmpty()) {
            Record r = BY_KEY.get(v.bvid);
            if (r != null) return r;
        }
        if (v.aid > 0) {
            Record r = BY_KEY.get("av" + v.aid);
            if (r != null) return r;
        }
        String cidKey = v.canonicalId();
        return cidKey.isEmpty() ? null : BY_KEY.get(cidKey);
    }

    public static synchronized Record findSeason(long seasonId) {
        return seasonId > 0 ? BY_SEASON.get(seasonId) : null;
    }

    public static synchronized long getResumeMs(VideoItem v, long cid) {
        if (cid > 0) {
            Long exact = BY_CID_POS.get(cid);
            if (exact != null && exact >= 1000L) return exact;
        }
        Record r = findVideo(v);
        if (r != null && !r.finished && r.positionMs >= 1000L) {
            if (cid <= 0 || r.cid <= 0 || r.cid == cid) {
                return r.positionMs;
            }
        }
        if (v != null && v.progressSec > 1) {
            if (v.durationSec <= 0 || v.progressSec < v.durationSec - 2) {
                return v.progressSec * 1000L;
            }
        }
        return 0L;
    }

    public static synchronized long get(String videoKey, long cid) {
        if (cid > 0) {
            Long exact = BY_CID_POS.get(cid);
            if (exact != null && exact >= 1000L) return exact;
        }
        if (videoKey == null || videoKey.isEmpty()) return 0L;
        Record r = BY_KEY.get(videoKey);
        return (r != null && !r.finished && r.positionMs >= 1000L) ? r.positionMs : 0L;
    }

    public static synchronized Record sessionLast() {
        return sessionLast;
    }

    public static synchronized float progressRatio(VideoItem v) {
        if (v == null) return 0f;
        Record r = findVideo(v);
        if (r != null) {
            if (r.finished) return 1f;
            long dur = r.durationMs > 0 ? r.durationMs : (v.durationSec > 0 ? v.durationSec * 1000L : 0L);
            if (r.positionMs >= 1000L && dur > 0) {
                return Math.max(0.04f, Math.min(0.98f, (float) r.positionMs / (float) dur));
            }
            if (r.positionMs >= 1000L) return 0.15f;
        }
        if (v.progressSec > 1 && v.durationSec > 0) {
            if (v.progressSec >= v.durationSec - 2) return 1f;
            return Math.max(0.04f, Math.min(0.98f, (float) v.progressSec / (float) v.durationSec));
        }
        return 0f;
    }

    public static synchronized String badgeText(VideoItem v) {
        if (v == null) return "";
        Record r = findVideo(v);
        if (r != null) {
            if (r.finished) {
                return r.partCount > 1 ? ("P" + (r.partIndex + 1) + " 已看完") : "已看完";
            }
            if (r.positionMs >= 1000L) {
                String pfx = r.partCount > 1 ? ("P" + (r.partIndex + 1) + " ") : "续播 ";
                String pos = VideoItem.formatSeconds(Math.max(1L, r.positionMs / 1000L));
                long durSec = r.durationMs > 0 ? (r.durationMs / 1000L) : v.durationSec;
                return durSec > 0 ? (pfx + pos + "/" + VideoItem.formatSeconds(durSec)) : (pfx + pos);
            }
        }
        return v.bottomRightBadge();
    }

    public static synchronized void clearAll() {
        BY_KEY.clear();
        BY_CID_POS.clear();
        BY_SEASON.clear();
        sessionLast = null;
    }
}

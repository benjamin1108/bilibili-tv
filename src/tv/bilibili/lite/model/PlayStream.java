package tv.bilibili.lite.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * B 站 DASH 音视频分离流与渐进式 MP4/FLV 流选流模型。
 * 支持清晰度优先级、H.264(AVC)/H.265(HEVC) 编码偏好切换及多 CDN 备用线路自动轮换。
 */
public final class PlayStream {
    public static final int CODEC_AVC = 7;
    public static final int CODEC_HEVC = 12;
    public static final int CODEC_AV1 = 13;

    public static final int[] QUALITY_CODES = {127, 126, 125, 120, 116, 112, 80, 64, 32, 16};

    public static final class DashTrack {
        public int id;
        public int codecId;
        public String codecs = "";
        public long bandwidth;
        public int width;
        public int height;
        public String frameRate = "";
        public final List<String> urls = new ArrayList<>();

        public String primaryUrl() {
            return urls.isEmpty() ? "" : urls.get(0);
        }
    }

    public static final class ResolvedPair {
        public final String videoUrl;
        public final String audioUrl;
        public final int qualityQn;
        public final String qualityLabel;
        public final int codecId;
        public final boolean dash;

        public ResolvedPair(String videoUrl, String audioUrl, int qualityQn,
                            String qualityLabel, int codecId, boolean dash) {
            this.videoUrl = videoUrl == null ? "" : videoUrl;
            this.audioUrl = audioUrl == null ? "" : audioUrl;
            this.qualityQn = qualityQn;
            this.qualityLabel = qualityLabel == null ? "" : qualityLabel;
            this.codecId = codecId;
            this.dash = dash;
        }
    }

    public int currentQn;
    public long durationMs;
    public int guestHdQn;
    public final List<String> guestHdUrls = new ArrayList<>();
    public final List<Integer> acceptQualities = new ArrayList<>();
    public final List<String> acceptDescriptions = new ArrayList<>();
    public final List<DashTrack> dashVideos = new ArrayList<>();
    public final List<DashTrack> dashAudios = new ArrayList<>();
    public final List<String> progressiveUrls = new ArrayList<>();

    public static String qualityName(int qn) {
        switch (qn) {
            case 127: return "8K 超高清";
            case 126: return "杜比视界";
            case 125: return "HDR 真彩";
            case 120: return "4K 超清";
            case 116: return "1080P 60帧";
            case 112: return "1080P 高码率";
            case 80:  return "1080P 高清";
            case 74:  return "720P 60帧";
            case 64:  return "720P 高清";
            case 32:  return "480P 清晰";
            case 16:  return "360P 流畅";
            default:  return qn + "P";
        }
    }

    public String describeQn(int qn) {
        for (int i = 0; i < acceptQualities.size() && i < acceptDescriptions.size(); i++) {
            if (acceptQualities.get(i) == qn) {
                String d = acceptDescriptions.get(i);
                if (d != null && !d.isEmpty()) return d;
            }
        }
        return qualityName(qn);
    }

    /**
     * 生成按清晰度目标、编码偏好与备用 CDN 镜像排序的候选播放源序列，
     * 首条源失败或超时时播放器可立即顺延切到下一条（如 HEVC -> AVC -> 备用 CDN -> MP4 直链）。
     */
    public List<ResolvedPair> buildCandidates(int targetQn, boolean preferHevc) {
        List<ResolvedPair> out = new ArrayList<>();
        int maxDashQn = 0;
        for (DashTrack v : dashVideos) {
            if (v.id > maxDashQn) maxDashQn = v.id;
        }
        if (guestHdQn > maxDashQn && targetQn >= guestHdQn && !guestHdUrls.isEmpty()) {
            String label = describeQn(guestHdQn);
            for (String u : guestHdUrls) {
                out.add(new ResolvedPair(u, "", guestHdQn, label, CODEC_AVC, false));
            }
        }

        if (!dashVideos.isEmpty()) {
            // Find best matching quality <= targetQn; if none <= targetQn, pick lowest available
            int bestQn = -1;
            for (DashTrack v : dashVideos) {
                if (v.id <= targetQn && v.id > bestQn) bestQn = v.id;
            }
            if (bestQn < 0) {
                int lowest = Integer.MAX_VALUE;
                for (DashTrack v : dashVideos) {
                    if (v.id < lowest) lowest = v.id;
                }
                if (lowest != Integer.MAX_VALUE) bestQn = lowest;
            }

            List<DashTrack> matching = new ArrayList<>();
            List<DashTrack> fallbackTracks = new ArrayList<>();
            for (DashTrack v : dashVideos) {
                if (v.codecId == CODEC_AV1) continue; // Many older TV boxes lack AV1 hardware decode
                if (v.id == bestQn) matching.add(v);
                else if (v.id < bestQn) fallbackTracks.add(v);
            }
            if (matching.isEmpty()) matching.addAll(dashVideos);

            final int wantedCodec = preferHevc ? CODEC_HEVC : CODEC_AVC;
            Comparator<DashTrack> cmp = (a, b) -> {
                if (a.id != b.id) return Integer.compare(b.id, a.id);
                int ca = a.codecId == wantedCodec ? 0 : (a.codecId == CODEC_AVC ? 1 : 2);
                int cb = b.codecId == wantedCodec ? 0 : (b.codecId == CODEC_AVC ? 1 : 2);
                if (ca != cb) return Integer.compare(ca, cb);
                return Long.compare(b.bandwidth, a.bandwidth);
            };
            Collections.sort(matching, cmp);
            Collections.sort(fallbackTracks, cmp);

            List<String> audioUrls = bestAudioUrls();
            String primaryAudio = audioUrls.isEmpty() ? "" : audioUrls.get(0);
            String backupAudio = audioUrls.size() > 1 ? audioUrls.get(1) : primaryAudio;

            for (DashTrack v : matching) {
                String label = describeQn(v.id);
                for (int u = 0; u < v.urls.size() && u < 3; u++) {
                    String au = (u == 0) ? primaryAudio : backupAudio;
                    out.add(new ResolvedPair(v.urls.get(u), au, v.id, label, v.codecId, true));
                }
            }
            // Add one safe lower-tier AVC fallback in case the TV decoder rejects high-profile 4K/60fps
            for (DashTrack v : fallbackTracks) {
                if (v.codecId == CODEC_AVC && !v.urls.isEmpty()) {
                    out.add(new ResolvedPair(v.urls.get(0), primaryAudio, v.id,
                            describeQn(v.id), v.codecId, true));
                    break;
                }
            }
        }

        for (String url : progressiveUrls) {
            if (url != null && !url.isEmpty()) {
                int qn = currentQn > 0 ? currentQn : 64;
                out.add(new ResolvedPair(url, "", qn, describeQn(qn), CODEC_AVC, false));
            }
        }
        return out;
    }

    public List<Integer> selectableQualities(boolean loggedIn, boolean isVip) {
        List<Integer> list = new ArrayList<>();
        if (!dashVideos.isEmpty()) {
            for (DashTrack v : dashVideos) {
                if (!list.contains(v.id)) list.add(v.id);
            }
        }
        for (Integer q : acceptQualities) {
            if (q == null) continue;
            if (!loggedIn && q > 80) continue;
            if (!isVip && (q == 127 || q == 126 || q == 125 || q == 120 || q == 116 || q == 112)) {
                // Keep in list if dashVideos actually returned it (e.g. free 1080P60 trial), else skip
                boolean present = false;
                for (DashTrack v : dashVideos) {
                    if (v.id == q) { present = true; break; }
                }
                if (!present) continue;
            }
            if (!list.contains(q)) list.add(q);
        }
        Collections.sort(list, Collections.reverseOrder());
        return list;
    }

    private List<String> bestAudioUrls() {
        if (dashAudios.isEmpty()) return Collections.emptyList();
        List<DashTrack> sorted = new ArrayList<>(dashAudios);
        Collections.sort(sorted, (a, b) -> Long.compare(b.bandwidth, a.bandwidth));
        List<String> urls = new ArrayList<>();
        for (DashTrack a : sorted) {
            for (String u : a.urls) {
                if (u != null && !u.isEmpty() && !urls.contains(u)) urls.add(u);
            }
        }
        return urls;
    }
}

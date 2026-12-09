package tv.bilibili.lite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * B 站直播间与多协议直播线路（HLS fMP4/TS + HTTP-FLV 自动容灾）模型。
 */
public final class LiveRoom {
    public static final class StreamLine {
        public String protocol = ""; // http_hls or http_stream
        public String format = "";   // fmp4, ts, flv
        public String codec = "";    // avc, hevc
        public int qn;
        public String qualityDesc = "";
        public String url = "";

        public boolean isHls() {
            return "http_hls".equalsIgnoreCase(protocol) || url.contains(".m3u8");
        }

        public String label() {
            String proto = isHls() ? "HLS" : "FLV";
            String q = (qualityDesc != null && !qualityDesc.isEmpty()) ? qualityDesc : qnName(qn);
            return q + " (" + proto + ")";
        }
    }

    public long roomId;
    public long uid;
    public String title = "";
    public String uname = "";
    public String face = "";
    public String cover = "";
    public String areaName = "";
    public String parentAreaName = "";
    public long online;
    public String watchedText = "";
    public int liveStatus = 1;
    public final List<StreamLine> lines = new ArrayList<>();
    public final List<Integer> acceptQns = new ArrayList<>();

    public String fixCover() {
        return VideoItem.normalizeUrl(cover);
    }

    public String fixFace() {
        return VideoItem.normalizeUrl(face);
    }

    public String onlineBadge() {
        if (watchedText != null && !watchedText.isEmpty()) return watchedText;
        if (online > 0) return VideoItem.formatCount(online) + "人气";
        return "直播中";
    }

    public String areaBadge() {
        if (areaName != null && !areaName.isEmpty()) return areaName;
        if (parentAreaName != null && !parentAreaName.isEmpty()) return parentAreaName;
        return "直播";
    }

    public static String qnName(int qn) {
        switch (qn) {
            case 30000: return "杜比";
            case 20000: return "4K";
            case 10000: return "原画";
            case 400:   return "蓝光";
            case 250:   return "超清";
            case 150:   return "高清";
            case 80:    return "流畅";
            default:    return "原画";
        }
    }
}

package tv.bilibili.lite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * B 站番剧 / 国创 / 电影 / 纪录片 / 电视剧 / 综艺剧集详情模型。
 */
public final class PgcSeason {
    public static final class Episode {
        public long epId;
        public long aid;
        public long cid;
        public String bvid = "";
        public String title = "";
        public String longTitle = "";
        public String cover = "";
        public String badge = "";
        public int durationSec;

        public String displayTitle() {
            String t = title == null ? "" : title.trim();
            String lt = longTitle == null ? "" : longTitle.trim();
            if (!t.isEmpty() && !lt.isEmpty()) {
                try {
                    Integer.parseInt(t);
                    return "第" + t + "话 " + lt;
                } catch (NumberFormatException ignored) {
                    return t + " " + lt;
                }
            }
            if (!lt.isEmpty()) return lt;
            try {
                Integer.parseInt(t);
                return "第" + t + "话";
            } catch (NumberFormatException ignored) {
                return t.isEmpty() ? "正片" : t;
            }
        }

        public String shortLabel() {
            String t = title == null ? "" : title.trim();
            if (t.isEmpty()) return "正片";
            try {
                Integer.parseInt(t);
                return "第" + t + "话";
            } catch (NumberFormatException ignored) {
                return t;
            }
        }
    }

    public long seasonId;
    public long mediaId;
    public int seasonType = 1;
    public String title = "";
    public String cover = "";
    public String horizontalCover = "";
    public String badge = "";
    public String score = "";
    public String indexShow = "";
    public String evaluate = "";
    public String styles = "";
    public String publishTime = "";
    public long views;
    public long danmakus;
    public long favorites;
    public final List<Episode> episodes = new ArrayList<>();

    public String fixCover() {
        return VideoItem.normalizeUrl(cover);
    }

    public String fixHorizontalCover() {
        String h = VideoItem.normalizeUrl(horizontalCover);
        return h.isEmpty() ? fixCover() : h;
    }
}

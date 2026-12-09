package tv.bilibili.lite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户资料 / UP 主主页、评论树与收藏夹模型。
 */
public final class UserProfile {
    public long mid;
    public String name = "";
    public String avatar = "";
    public String sign = "";
    public int level;
    public int vipType;
    public int vipStatus;
    public String vipLabel = "";
    public double coins;
    public long following;
    public long follower;
    public long archiveCount;
    public boolean isFollowed;

    public boolean isVip() {
        return vipStatus == 1 && vipType > 0;
    }

    public String fixAvatar() {
        return VideoItem.normalizeUrl(avatar);
    }

    public static final class Comment {
        public long rpid;
        public long mid;
        public String uname = "";
        public String avatar = "";
        public int level;
        public boolean vip;
        public boolean isUp;
        public String message = "";
        public long likeCount;
        public String timeText = "";
        public String location = "";
        public int subReplyCount;
        public final List<Comment> replies = new ArrayList<>();
    }

    public static final class FavFolder {
        public long id;
        public String title = "";
        public int mediaCount;
    }
}

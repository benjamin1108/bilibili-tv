package tv.bilibili.lite.model;

/**
 * B 站标准弹幕数据模型（兼容 Protobuf DmSegMobileReply、XML list.so 与直播实时弹幕）。
 * mode: 1/2/3 普通滚动弹幕, 4 底部固定弹幕, 5 顶部固定弹幕。
 */
public final class DanmakuElem implements Comparable<DanmakuElem> {
    public long id;
    public int progressMs;
    public int mode = 1;
    public int fontSize = 25;
    public int colorRgb = 0xFFFFFF;
    public String content = "";
    public int weight = 5;
    public boolean mine;
    public boolean live;

    @Override
    public int compareTo(DanmakuElem o) {
        if (o == null) return 1;
        int c = Integer.compare(this.progressMs, o.progressMs);
        if (c != 0) return c;
        return Long.compare(this.id, o.id);
    }

    public boolean isTop() {
        return mode == 5;
    }

    public boolean isBottom() {
        return mode == 4;
    }

    public boolean isScroll() {
        return !isTop() && !isBottom();
    }

    public int argbColor() {
        int rgb = colorRgb & 0x00FFFFFF;
        if (rgb == 0) {
            // Avoid pure invisible black unless stroked; keep dark charcoal readable
            return 0xFF222222;
        }
        return 0xFF000000 | rgb;
    }

    public boolean isColored() {
        int rgb = colorRgb & 0x00FFFFFF;
        return rgb != 0xFFFFFF && rgb != 0xFEFEFE && rgb != 0;
    }
}

package tv.bilibili.lite.net;

import tv.bilibili.lite.model.DanmakuElem;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 零外部依赖的 B 站双协议弹幕解析器：
 * 1) Protobuf 二进制解析（x/v2/dm/wbi/web/seg.so -> DmSegMobileReply.elems）；
 * 2) XML 高速流式解析（x/v1/dm/list.so -> <d p="sec,mode,size,color,ts,pool,hash,dmid">text</d>）。
 */
public final class ProtoWire {
    private ProtoWire() {}

    public static List<DanmakuElem> parseDmSegMobileReply(byte[] data) {
        List<DanmakuElem> out = new ArrayList<>();
        if (data == null || data.length == 0) return out;
        int i = 0;
        int n = data.length;
        try {
            while (i < n) {
                long tag = 0;
                int shift = 0;
                while (i < n) {
                    int b = data[i++] & 0xff;
                    tag |= (long) (b & 0x7f) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                    if (shift > 63) return out;
                }
                int field = (int) (tag >>> 3);
                int wire = (int) (tag & 7);
                if (wire == 2) {
                    int len = 0;
                    shift = 0;
                    while (i < n) {
                        int b = data[i++] & 0xff;
                        len |= (b & 0x7f) << shift;
                        if ((b & 0x80) == 0) break;
                        shift += 7;
                        if (shift > 28) return out;
                    }
                    if (len < 0 || i + len > n) return out;
                    if (field == 1 && len > 0) {
                        DanmakuElem elem = parseSingleElem(data, i, i + len);
                        if (elem != null && !elem.content.isEmpty()) {
                            out.add(elem);
                        }
                    }
                    i += len;
                } else if (wire == 0) {
                    while (i < n && (data[i++] & 0x80) != 0) { /* skip varint */ }
                } else if (wire == 1) {
                    i += 8;
                } else if (wire == 5) {
                    i += 4;
                } else {
                    break;
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static DanmakuElem parseSingleElem(byte[] data, int start, int end) {
        DanmakuElem e = new DanmakuElem();
        int i = start;
        int pool = 0;
        while (i < end) {
            long tag = 0;
            int shift = 0;
            while (i < end) {
                int b = data[i++] & 0xff;
                tag |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
                if (shift > 63) return null;
            }
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (wire == 0) {
                long v = 0;
                shift = 0;
                while (i < end) {
                    int b = data[i++] & 0xff;
                    v |= (long) (b & 0x7f) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                    if (shift > 63) return null;
                }
                switch (field) {
                    case 1: e.id = v; break;
                    case 2: e.progressMs = (int) Math.max(0L, v); break;
                    case 3: e.mode = (int) v; break;
                    case 4: e.fontSize = (int) v; break;
                    case 5: e.colorRgb = (int) (v & 0x00FFFFFFL); break;
                    case 9: e.weight = (int) v; break;
                    case 11: pool = (int) v; break;
                    default: break;
                }
            } else if (wire == 2) {
                int len = 0;
                shift = 0;
                while (i < end) {
                    int b = data[i++] & 0xff;
                    len |= (b & 0x7f) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                    if (shift > 28) return null;
                }
                if (len < 0 || i + len > end) return null;
                if (field == 7 && len > 0) {
                    e.content = sanitizeText(new String(data, i, len, StandardCharsets.UTF_8));
                }
                i += len;
            } else if (wire == 1) {
                i += 8;
            } else if (wire == 5) {
                i += 4;
            } else {
                return null;
            }
        }
        // Skip BAS / advanced scripted code danmaku (mode >= 7 or pool == 2) that contain JSON/code
        if (e.mode >= 7 || pool == 2) return null;
        if (e.weight <= 0) e.weight = 6;
        return e;
    }

    /**
     * 高速解析 XML 弹幕文件（x/v1/dm/list.so 或 comment.bilibili.com/{cid}.xml），无需 DOM/SAX 开销。
     */
    public static List<DanmakuElem> parseXmlDanmaku(byte[] xmlBytes) {
        List<DanmakuElem> out = new ArrayList<>();
        if (xmlBytes == null || xmlBytes.length == 0) return out;
        String xml = new String(xmlBytes, StandardCharsets.UTF_8);
        int idx = 0;
        final int len = xml.length();
        while (idx < len) {
            int dStart = xml.indexOf("<d p=\"", idx);
            if (dStart < 0) break;
            int pStart = dStart + 6;
            int pEnd = xml.indexOf("\"", pStart);
            if (pEnd < 0) break;
            int tagClose = xml.indexOf(">", pEnd + 1);
            if (tagClose < 0) break;
            int dClose = xml.indexOf("</d>", tagClose + 1);
            if (dClose < 0) break;

            String pAttr = xml.substring(pStart, pEnd);
            String rawText = unescapeXml(xml.substring(tagClose + 1, dClose));
            idx = dClose + 4;

            String[] parts = pAttr.split(",");
            if (parts.length < 4) continue;
            try {
                double sec = Double.parseDouble(parts[0]);
                int mode = Integer.parseInt(parts[1]);
                int size = Integer.parseInt(parts[2]);
                int color = (int) (Long.parseLong(parts[3]) & 0x00FFFFFFL);
                int pool = parts.length > 5 ? Integer.parseInt(parts[5]) : 0;
                if (mode >= 7 || pool == 2) continue;
                String clean = sanitizeText(rawText);
                if (clean.isEmpty()) continue;

                DanmakuElem e = new DanmakuElem();
                e.progressMs = Math.max(0, (int) Math.round(sec * 1000.0));
                e.mode = mode;
                e.fontSize = size;
                e.colorRgb = color;
                e.content = clean;
                e.weight = 6;
                if (parts.length > 7) {
                    try { e.id = Long.parseLong(parts[7].trim()); } catch (Exception ignored) {}
                }
                if (e.id == 0L) {
                    e.id = ((long) e.progressMs << 20) ^ (clean.hashCode() & 0xFFFFFL);
                }
                out.add(e);
            } catch (Exception ignored) {}
        }
        return out;
    }

    public static String sanitizeText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String t = raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        if (t.length() > 64) t = t.substring(0, 63) + "…";
        return t;
    }

    private static String unescapeXml(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'");
    }
}

package tv.bilibili.lite.util;

import android.os.Build;

import java.nio.charset.Charset;
import java.text.Collator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 本地候选的拼音前缀匹配。首次初始化系统转写器较慢，请在后台线程调用。 */
public final class SearchPinyin {
    private SearchPinyin() {}

    // 仅缓存单字读音，不保留用户搜索内容。转写器和缓存均由 reading 串行访问。
    private static final Map<Character, String> READINGS =
            new LinkedHashMap<Character, String>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<Character, String> eldest) {
                    return size() > 512;
                }
            };

    public static boolean matches(String keyword, String candidate) {
        if (keyword == null || candidate == null) return false;
        String query = keyword.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        if (query.isEmpty()) return false;
        for (int i = 0; i < query.length(); i++) if (!ascii(query.charAt(i))) return false;

        int initials = 0, full = 0;
        for (int i = 0; i < candidate.length(); i++) {
            char c = Character.toLowerCase(candidate.charAt(i));
            String sound;
            if (ascii(c)) sound = String.valueOf(c);
            else if (c >= '\u3400' && c <= '\u9fff') sound = reading(c);
            else continue; // 忽略标题中的空格、标点和装饰符号
            if (sound.isEmpty()) return false;

            // “传”在作品名中既可读 chuán，也可读 zhuàn。系统通常只返回前者。
            if (initials >= 0) {
                char letter = query.charAt(initials);
                initials = letter == sound.charAt(0) || (c == '传' && letter == 'z') ? initials + 1 : -1;
            }
            if (full >= 0) {
                if (c == '传' && query.charAt(full) == 'z') sound = "zhuan";
                int count = Math.min(sound.length(), query.length() - full);
                full = query.regionMatches(full, sound, 0, count) ? full + count : -1;
            }
            if (initials == query.length() || full == query.length()) return true;
            if (initials < 0 && full < 0) return false;
        }
        return false;
    }

    private static boolean ascii(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    private static synchronized String reading(char c) {
        String sound = READINGS.get(c);
        if (sound != null) return sound;
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                sound = Modern.read(c);
            } catch (RuntimeException | LinkageError ignored) {
                // 部分电视精简了 ICU 数据。
            }
        }
        if (sound == null || sound.isEmpty() || !ascii(sound.charAt(0))) sound = Legacy.initial(c);
        READINGS.put(c, sound);
        return sound;
    }

    // 独立类避免旧系统加载 API 29 才有的 Transliterator。
    private static final class Modern {
        private static final android.icu.text.Transliterator PINYIN =
                android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower");

        static String read(char c) {
            return PINYIN.transliterate(String.valueOf(c));
        }
    }

    private static final class Legacy {
        private static final Charset GB = Charset.isSupported("GB2312") ? Charset.forName("GB2312") : null;
        private static final String LETTERS = "abcdefghjklmnopqrstwxyz";
        // GB 2312 一级汉字按拼音排列，每个首字母的起始区位码。
        private static final int[] STARTS = {1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594,
                2787, 3106, 3212, 3472, 3635, 3722, 3730, 3858, 4027, 4086, 4390, 4558,
                4684, 4925, 5249};
        private static final Collator ORDER = Collator.getInstance(Locale.CHINA);

        static String initial(char c) {
            String word = String.valueOf(c);
            byte[] bytes = GB == null ? null : word.getBytes(GB);
            int code = bytes != null && bytes.length == 2
                    ? ((bytes[0] & 255) - 160) * 100 + (bytes[1] & 255) - 160 : -1;
            if (code >= STARTS[0] && code < 5590) {
                for (int i = STARTS.length - 1; i >= 0; i--) {
                    if (code >= STARTS[i]) return String.valueOf(LETTERS.charAt(i));
                }
            }
            // 二级汉字按部首排列，改用系统中文排序规则估算首字母。
            if (ORDER.compare(word, "座") > 0) return "";
            String anchors = "啊芭擦搭蛾发噶哈击喀垃妈拿哦啪期然撒塌挖昔压匝";
            for (int i = anchors.length() - 1; i >= 0; i--) {
                if (ORDER.compare(word, String.valueOf(anchors.charAt(i))) >= 0) {
                    return String.valueOf(LETTERS.charAt(i));
                }
            }
            return "";
        }
    }
}

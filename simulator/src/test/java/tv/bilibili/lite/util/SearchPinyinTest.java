package tv.bilibili.lite.util;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class SearchPinyinTest {
    @Test public void initialsIgnoreCaseAndFormatting() {
        assertTrue(SearchPinyin.matches("ST", "三体"));
        assertTrue(SearchPinyin.matches("zjl", "【周杰伦】演唱会"));
        assertTrue(SearchPinyin.matches("FRXXZ", "凡人修仙传"));
        assertTrue(SearchPinyin.matches("YSJF", "影视飓风"));
        assertTrue(SearchPinyin.matches("B Z 2", "B站 2026"));
    }

    @Test public void fullSpellingCanStopMidSyllable() {
        assertTrue(SearchPinyin.matches("san ti", "三体"));
        assertTrue(SearchPinyin.matches("ZHOUJIEL", "周杰伦"));
        assertTrue(SearchPinyin.matches("fanrenxiuxianzhuan", "凡人修仙传"));
        assertTrue(SearchPinyin.matches("yingshijufeng", "影视飓风"));
    }

    @Test public void invalidOrUnrelatedInputDoesNotMatch() {
        assertFalse(SearchPinyin.matches(null, "三体"));
        assertFalse(SearchPinyin.matches("  ", "三体"));
        assertFalse(SearchPinyin.matches("st", null));
        assertFalse(SearchPinyin.matches("SJ", "三体"));
        assertFalse(SearchPinyin.matches("STX", "三体"));
        assertFalse(SearchPinyin.matches("zhoujie", "周六"));
    }

    @Test @Config(sdk = 23) public void oldTvSupportsInitialsWithoutTransliterator() {
        assertTrue(SearchPinyin.matches("ST", "三体"));
        assertTrue(SearchPinyin.matches("ZJL", "周杰伦"));
        assertTrue(SearchPinyin.matches("FRXXZ", "凡人修仙传"));
        assertFalse(SearchPinyin.matches("SJT", "三体"));
    }
}

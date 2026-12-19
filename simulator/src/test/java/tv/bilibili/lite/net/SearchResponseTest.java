package tv.bilibili.lite.net;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Offline fixtures. Use the Android implementation of org.json in the simulator. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class SearchResponseTest {
    @Test public void pinyinKeepsRankAndFiltersDuplicatesAndCurrentInput() throws Exception {
        JSONObject reply = new JSONObject("{\"code\":0,\"result\":{\"tag\":["
                + "{\"term\":\"三体\",\"value\":\"三体\",\"name\":\"<em>三体</em>\"},"
                + "{\"term\":\" 三体 \"},{\"term\":\"santi\"},"
                + "{\"term\":null,\"value\":\"三体解说\"},{\"name\":\"<em>三体</em>电视剧\"},"
                + "{\"term\":\"AI\"},{\"term\":\"ai\"},null,{},42]}}");
        assertEquals(Arrays.asList("三体", "三体解说", "三体电视剧", "AI"),
                BiliApi.parseSuggestions(reply, "SANTI"));
    }

    @Test public void suggestionsAreBoundedAndErrorsAllowManualSearch() throws Exception {
        JSONArray tags = new JSONArray();
        for (int i = 0; i < 15; i++) tags.put("视频 " + i);
        JSONObject reply = new JSONObject().put("code", 0).put("result", tags);
        List<String> words = BiliApi.parseSuggestions(reply, "视频");
        assertEquals(10, words.size());
        assertEquals("视频 9", words.get(9));
        assertTrue(BiliApi.parseSuggestions(reply.put("code", -1), "视频").isEmpty());
        assertTrue(BiliApi.parseSuggestions(new JSONObject("{\"code\":0}"), "视频").isEmpty());
    }

    @Test public void successfulSearchMayOmitResultsWhenEmptyOrPastEnd() throws Exception {
        assertEquals(1, results("{\"result\":[{}]}").length());
        assertEquals(0, results("{\"result\":[]}").length());
        assertEquals(0, results("{\"result\":null}").length());
        assertEquals(0, results("{\"numResults\":0}").length());
        assertEquals(0, results("{\"numResults\":3,\"page\":2,\"numPages\":1}").length());
    }

    @Test public void failedOrMalformedSearchCannotMasqueradeAsEmpty() {
        assertThrows(IllegalStateException.class, () -> BiliApi.parseSearchResults(
                new JSONObject("{\"code\":-352,\"data\":{\"result\":[]}}")));
        assertThrows(IllegalStateException.class, () -> results("{}"));
        assertThrows(IllegalStateException.class, () -> results("{\"result\":\"error\"}"));
    }

    private JSONArray results(String data) throws Exception {
        return BiliApi.parseSearchResults(new JSONObject("{\"code\":0,\"data\":" + data + "}"));
    }
}

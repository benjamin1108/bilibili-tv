package tv.bilibili.lite.ui.page;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.SearchPinyin;
import tv.bilibili.lite.util.ShareHub;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** The first row always submits the literal input. Other rows can also complete it. */
final class SearchSuggestions extends LinearLayout {
    // 网络慢时只排队保留最新一次联想，不占用正式搜索的线程。
    private static final ThreadPoolExecutor LOOKUPS = new ThreadPoolExecutor(
            2, 2, 15L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    static { LOOKUPS.allowCoreThreadTimeOut(true); }

    interface Actions {
        void search(String keyword);
        void complete(String keyword);
    }

    private final Actions actions;
    private final TextView status;
    private final TextView hint;
    private final TextView[] rows = new TextView[8];
    private final List<String> words = new ArrayList<>();
    private String query = "";
    private volatile int generation;
    private View returnTo;
    private final Runnable fetch = this::fetchSuggestions;

    SearchSuggestions(Context c, Actions actions) {
        super(c);
        this.actions = actions;
        setOrientation(VERTICAL);
        setVisibility(GONE);
        LinearLayout header = Ui.row(c);
        header.addView(Ui.bold(c, "搜索联想", 15f, Ui.TEXT));
        hint = Ui.text(c, "", 12f, Ui.TEXT_2, false);
        showInputHint(false);
        header.addView(hint, Ui.margin(-2, -2, Ui.dp(c, 16), 0, 0, 0));
        status = Ui.ellipsis(c, "", 12f, Ui.TEXT_3, 1);
        status.setGravity(Gravity.END);
        header.addView(status, Ui.lp(0, -2, 1f));
        addView(header, Ui.margin(-1, Ui.dp(c, 28), 0, 0, 0, Ui.dp(c, 6)));
        for (int i = 0; i < rows.length; i++) {
            final int index = i;
            TextView row = Ui.action(c, "", IconView.SEARCH, false);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setTextSize(14f);
            row.setMinHeight(Ui.dp(c, 38));
            row.setBackground(Ui.round(c, Ui.SURFACE, 11));
            row.setOnFocusChangeListener((v, focused) -> {
                Ui.buttonState(row, focused, false);
                row.setBackground(Ui.round(c, focused ? Ui.FOCUS_FILL : Ui.SURFACE, 11));
            });
            row.setOnClickListener(v -> {
                if (index < words.size()) actions.search(words.get(index));
            });
            row.setOnKeyListener((v, code, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if ((code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)
                        && event.getRepeatCount() > 0) return true;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) return returnToEditor();
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && index < words.size()) {
                    actions.complete(words.get(index));
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN && index == words.size() - 1) return true;
                return false;
            });
            rows[i] = row;
            addView(row, Ui.margin(-1, Ui.dp(c, 41), 0, i == 0 ? 0 : Ui.dp(c, 7), 0, 0));
        }
        addView(Ui.text(c, "← 返回键盘     确认 搜索     → 补全后继续输入", 12.5f, Ui.TEXT_2, false),
                Ui.margin(-1, -2, 0, Ui.dp(c, 12), 0, 0));
    }

    void showInputHint(boolean editing) {
        hint.setText(editing ? "收起输入法后，按 ↓ 选词" : "长按确定，或从键盘右侧进入");
    }

    boolean isTopFocused() {
        return rows[0].hasFocus();
    }

    boolean enterFrom(View origin) {
        if (!isShown() || words.isEmpty()) return false;
        returnTo = origin;
        return Ui.forceFocus(rows[words.size() > 1 ? 1 : 0]);
    }

    boolean returnToEditor() {
        return returnTo != null && returnTo.isShown() && Ui.forceFocus(returnTo);
    }

    void cancel() {
        Async.cancelUi(fetch);
        generation++;
        query = "";
        returnTo = null;
    }

    void update(String keyword, List<String> history, List<String> hot) {
        if (keyword.equals(query) && !keyword.isEmpty()) return;
        cancel();
        query = keyword;
        setVisibility(query.isEmpty() ? GONE : VISIBLE);
        words.clear();
        if (query.isEmpty()) return;
        words.add(query);
        String match = query.toLowerCase(Locale.ROOT);
        boolean latin = match.matches("[a-z0-9]+");
        for (String word : history) {
            if (words.size() >= 3) break;
            String lower = word.toLowerCase(Locale.ROOT);
            if (latin ? lower.startsWith(match) : lower.contains(match)) addWord(word);
        }
        for (String word : hot) {
            if (words.size() >= 4) break;
            String lower = word.toLowerCase(Locale.ROOT);
            if (latin ? lower.startsWith(match) : lower.contains(match)) addWord(word);
        }
        render(true);
        if (keyword.length() >= 2 && latin) {
            matchPinyin(keyword, history, hot);
        }
        Async.uiDelayed(fetch, 180L);
    }

    private void matchPinyin(String keyword, List<String> history, List<String> hot) {
        final int seq = generation;
        List<String> candidates = new ArrayList<>(history);
        candidates.addAll(hot);
        Async.runBg(() -> {
            List<String> matches = new ArrayList<>();
            for (String candidate : candidates) {
                if (seq != generation || matches.size() >= 3) break;
                if (SearchPinyin.matches(keyword, candidate)) matches.add(candidate);
            }
            return matches;
        }, (matches, error) -> {
            if (seq != generation || matches == null || matches.isEmpty() || !isShown()) return;
            // 网络联想可能先到。仅在用户还未进入词条时优先显示本地拼音命中。
            List<String> existing = new ArrayList<>(words);
            if (!hasFocus()) words.subList(1, words.size()).clear();
            for (String word : matches) addWord(word);
            for (String word : existing) addWord(word);
            render(false);
        });
    }

    private void addWord(String candidate) {
        if (candidate == null || words.size() >= rows.length) return;
        String word = candidate.trim();
        if (word.isEmpty() || word.length() > ShareHub.MAX_SEARCH_LENGTH) return;
        for (String existing : words) if (existing.equalsIgnoreCase(word)) return;
        words.add(word);
    }

    private void fetchSuggestions() {
        final int seq = generation;
        final String keyword = query;
        LOOKUPS.execute(() -> {
            if (seq != generation) return;
            List<String> remote = App.get().api().searchSuggestions(keyword);
            Async.ui(() -> {
                if (seq != generation || !isShown()) return;
                // 只在末尾追加，避免异步返回时改变焦点所在的词条。
                for (String word : remote) addWord(word);
                render(false);
            });
        });
    }

    private void render(boolean loading) {
        status.setText(loading ? "正在联想…" : words.size() == 1
                ? "暂无联想，可直接搜索" : (words.size() - 1) + " 个相关词");
        for (int i = 0; i < rows.length; i++) {
            TextView row = rows[i];
            row.setVisibility(i < words.size() ? VISIBLE : GONE);
            if (i >= words.size()) continue;
            row.setText(i == 0 ? "直接搜「" + query + "」" : words.get(i));
        }
    }
}

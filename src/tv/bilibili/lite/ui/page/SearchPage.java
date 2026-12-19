package tv.bilibili.lite.ui.page;

import android.app.Activity;
import android.content.Context;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.LivePlayerActivity;
import tv.bilibili.lite.PgcDetailActivity;
import tv.bilibili.lite.UpSpaceActivity;
import tv.bilibili.lite.VideoPlayerActivity;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.ShareHub;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 零堆叠双态「搜索」工作台：
 * - 状态一（输入与发现台，一屏双栏零滚动）：左栏集成输入框 + 6×6 极速遥控键盘 + 手机扫码/链接投屏弹窗按钮；
 *   右栏展示最近搜索胶囊 + 2×5 全站实时热搜榜；
 * - 状态二（纯净结果舞台）：顶部显示「← 修改搜索词」与四大分类切换，下方全屏 4×2 虚拟化结果网格；按返回键一键退回输入台。
 */
public final class SearchPage extends ShellPage {
    private static final String[] RESULT_TABS = {"视频", "番剧影视", "直播间", "UP主"};
    private static final String[] MATRIX_KEYS = {
            "A", "B", "C", "D", "E", "F",
            "G", "H", "I", "J", "K", "L",
            "M", "N", "O", "P", "Q", "R",
            "S", "T", "U", "V", "W", "X",
            "Y", "Z", "1", "2", "3", "4",
            "5", "6", "7", "8", "9", "0"
    };

    // 状态一：输入与发现双栏舞台
    private final LinearLayout discoveryStage;
    private final EditText input;
    private final LinearLayout leftDock;
    private final TextView backspaceBtn;
    private final TextView clearBtn;
    private final TextView searchBtn;
    private final TextView firstKeyBtn;
    private final TextView keyboardTip;
    private final Set<View> matrix = new HashSet<>();
    private View heldKey;
    private boolean enteredSuggestions;
    private final Runnable holdToPick = () -> {
        if (heldKey != null && heldKey.hasFocus() && !enteredSuggestions) {
            enteredSuggestions = pickSuggestion(heldKey);
        }
    };
    private boolean replaceOnType;
    private final LinearLayout rightStage;
    private final SearchSuggestions suggestions;
    private final List<String> hotWords = new ArrayList<>();
    private List<String> history;
    private final LinearLayout historyBox;
    private final TextView clearHistBtn;
    private final LinearLayout historyRow;
    private final LinearLayout hotGridCol;

    // 状态二：纯净搜索结果舞台
    private final LinearLayout resultsStage;
    private final TextView backToInputBtn;
    private final TextView[] typeBtns = new TextView[RESULT_TABS.length];
    private final ProgressBar spinner;
    private final TextView pageInfoText;
    private final CardGrid grid;
    private final FrameLayout emptyHost;
    private TextView emptyAction;

    private final List<VideoItem> videoResults = new ArrayList<>();
    private final List<PgcSeason> pgcResults = new ArrayList<>();
    private final List<LiveRoom> liveResults = new ArrayList<>();
    private final List<UserProfile> userResults = new ArrayList<>();

    private String activeKeyword = "";
    private int typeIdx = 0;
    private int searchPage = 1;
    private boolean searchLoading = false;
    private boolean searchHasMore = true;
    private boolean inResultsMode = false;
    private boolean hotLoaded = false;
    private boolean hotLoading = false;
    private int searchSeq = 0;

    public SearchPage(Context c, ShellHost host) {
        super(c, host);
        setBackgroundColor(Ui.BG);

        // ==================== 状态一：双栏输入与热搜发现台（零整页滚动） ====================
        discoveryStage = Ui.row(c);
        discoveryStage.setGravity(Gravity.TOP);
        Ui.padding(discoveryStage, 38, 12, 38, 18);
        addView(discoveryStage, new LayoutParams(-1, -1));

        // 左栏：紧凑搜索输入 + 6×6 键盘舱
        leftDock = Ui.column(c);
        leftDock.setBackground(Ui.roundStroke(c, Ui.SURFACE, 16, Ui.SEPARATOR, 1f));
        Ui.padding(leftDock, 16, 14, 16, 14);
        discoveryStage.addView(leftDock, Ui.margin(Ui.dp(c, 364), -1, 0, 0, Ui.dp(c, 22), 0));

        LinearLayout inputRow = Ui.row(c);
        input = new EditText(c);
        input.setHint("输入首字母或全拼");
        input.setHintTextColor(Ui.TEXT_3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(14f);
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(ShareHub.MAX_SEARCH_LENGTH)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setShowSoftInputOnFocus(false);
        input.setOnClickListener(v -> showIme());
        input.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 12), 0);
        input.setBackground(Ui.round(c, Ui.SURFACE_2, 10));
        input.setOnFocusChangeListener((v, has) -> {
            input.setBackground(has ? Ui.roundStroke(c, Ui.SURFACE_2, 10, Ui.FOCUS_RING, 2f)
                    : Ui.round(c, Ui.SURFACE_2, 10));
            onInputFocus(has);
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER);
            if (enter || actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO) {
                if (event != null && (event.getAction() != KeyEvent.ACTION_DOWN
                        || event.getRepeatCount() > 0 || BaseInputConnection.getComposingSpanStart(input.getText()) >= 0))
                    return true;
                if (input.getText().toString().trim().isEmpty()) {
                    showIme();
                    return true;
                }
                performSearch(input.getText().toString());
                return true;
            }
            return false;
        });
        input.setOnKeyListener(this::inputKey);
        inputRow.addView(input, Ui.lp(0, Ui.dp(c, 42), 1f));

        backspaceBtn = makeKeyBtn(c, "退格");
        Ui.icon(backspaceBtn, IconView.BACKSPACE, Ui.TEXT_2, 18);
        backspaceBtn.setOnClickListener(v -> backspaceChar());
        backspaceBtn.setOnKeyListener(this::upToNavKey);
        inputRow.addView(backspaceBtn, Ui.margin(Ui.dp(c, 70), Ui.dp(c, 42), Ui.dp(c, 6), 0, 0, 0));

        searchBtn = makeKeyBtn(c, "搜索");
        Ui.icon(searchBtn, IconView.SEARCH, Ui.TEXT_2, 17);
        searchBtn.setOnClickListener(v -> performSearch(input.getText().toString()));
        searchBtn.setOnKeyListener(this::keyboardEdgeKey);
        inputRow.addView(searchBtn, Ui.margin(Ui.dp(c, 70), Ui.dp(c, 42), Ui.dp(c, 6), 0, 0, 0));
        leftDock.addView(inputRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        // 6×6 字母数字矩阵
        TextView firstKey = null;
        for (int r = 0; r < 6; r++) {
            LinearLayout kr = Ui.row(c);
            for (int col = 0; col < 6; col++) {
                final String ch = MATRIX_KEYS[r * 6 + col];
                TextView kb = makeKeyBtn(c, ch);
                kb.setTextSize(16f);
                kb.setOnClickListener(v -> appendChar(ch));
                matrix.add(kb);
                if (col == 5) kb.setOnKeyListener(this::keyboardEdgeKey);
                LinearLayout.LayoutParams klp = Ui.lp(0, Ui.dp(c, 39), 1f);
                if (col > 0) klp.leftMargin = Ui.dp(c, 6);
                kr.addView(kb, klp);
                if (firstKey == null) firstKey = kb;
            }
            leftDock.addView(kr, Ui.margin(-1, -2, 0, r == 0 ? 0 : Ui.dp(c, 6), 0, 0));
        }
        firstKeyBtn = firstKey;

        // 低频操作单独成行，清空与退格分开，避免误删。
        LinearLayout utilRow = Ui.row(c);
        TextView spBtn = makeKeyBtn(c, "空格");
        spBtn.setOnClickListener(v -> appendChar(" "));
        utilRow.addView(spBtn, Ui.lp(Ui.dp(c, 83), Ui.dp(c, 40)));
        TextView qrModalBtn = makeKeyBtn(c, "手机扫码");
        Ui.icon(qrModalBtn, IconView.SHARE, Ui.TEXT_2, 17);
        qrModalBtn.setOnClickListener(v -> openPhoneQrDialog());
        LinearLayout.LayoutParams qrLp = Ui.lp(0, Ui.dp(c, 40), 1f);
        qrLp.leftMargin = Ui.dp(c, 6);
        utilRow.addView(qrModalBtn, qrLp);
        clearBtn = makeKeyBtn(c, "清空词");
        clearBtn.setOnClickListener(v -> {
            Ui.forceFocus(firstKeyBtn);
            setReplaceOnType(false);
            input.setText("");
        });
        clearBtn.setOnKeyListener(this::keyboardEdgeKey);
        utilRow.addView(clearBtn, Ui.margin(Ui.dp(c, 83), Ui.dp(c, 40), Ui.dp(c, 6), 0, 0, 0));
        leftDock.addView(utilRow, Ui.margin(-1, -2, 0, Ui.dp(c, 9), 0, 0));
        keyboardTip = Ui.text(c, "", 13f, Ui.TEXT_2, false);
        keyboardTip.setGravity(Gravity.CENTER);
        leftDock.addView(keyboardTip, Ui.lp(-1, 0, 1f));
        setReplaceOnType(false);

        // 右栏：最近搜索 + 2×5 全站实时热搜一屏矩阵
        rightStage = Ui.column(c);
        discoveryStage.addView(rightStage, Ui.lp(0, -1, 1f));
        suggestions = new SearchSuggestions(c, new SearchSuggestions.Actions() {
            @Override public void search(String word) { performSearch(word); }
            @Override public void complete(String word) {
                returnToKeyboard();
                setReplaceOnType(false);
                input.setText(word);
                input.setSelection(input.length());
            }
        });
        discoveryStage.addView(suggestions, Ui.lp(0, -1, 1f));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (!inResultsMode) {
                    setReplaceOnType(false);
                    updateSuggestions();
                }
            }
        });

        historyBox = Ui.column(c);
        historyBox.setVisibility(GONE);
        LinearLayout histHead = Ui.row(c);
        histHead.addView(Ui.bold(c, "最近搜索", 14f, Ui.TEXT_2), Ui.lp(0, -2, 1f));
        clearHistBtn = Ui.action(c, "清空历史", IconView.TRASH, false);
        clearHistBtn.setMinHeight(Ui.dp(c, 30));
        clearHistBtn.setTextSize(11.5f);
        Ui.padding(clearHistBtn, 11, 0, 11, 0);
        clearHistBtn.setOnKeyListener((v, key, event) -> {
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && event.getAction() == KeyEvent.ACTION_DOWN)
                return focusHistory(true);
            return upToNavKey(v, key, event);
        });
        clearHistBtn.setOnClickListener(v -> TvDialog.confirm((Activity) c, "清空搜索历史？",
                "将移除当前账号在这台电视上的所有搜索记录。", "清空历史", () -> {
                    Ui.forceFocus(firstKeyBtn);
                    App.get().store().clearSearchHistory();
                    refreshHistoryChips();
                }));
        histHead.addView(clearHistBtn, Ui.lp(-2, Ui.dp(c, 30)));
        historyBox.addView(histHead, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 7)));

        historyRow = Ui.row(c);
        historyBox.addView(historyRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));
        rightStage.addView(historyBox);

        rightStage.addView(Ui.bold(c, "全站实时热搜", 15f, Ui.TEXT),
                Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));

        hotGridCol = Ui.column(c);
        rightStage.addView(hotGridCol, Ui.lp(-1, 0, 1f));

        // ==================== 状态二：纯净搜索结果舞台 ====================
        resultsStage = Ui.column(c);
        resultsStage.setClipChildren(false);
        resultsStage.setClipToPadding(false);
        Ui.padding(resultsStage, 38, 10, 38, 16);
        resultsStage.setVisibility(GONE);
        addView(resultsStage, new LayoutParams(-1, -1));

        LinearLayout resBar = Ui.row(c);
        backToInputBtn = Ui.action(c, "修改搜索词", IconView.BACK, true);
        backToInputBtn.setMinHeight(Ui.dp(c, 36));
        backToInputBtn.setTextSize(13f);
        Ui.padding(backToInputBtn, 14, 0, 15, 0);
        backToInputBtn.setMaxWidth(Ui.dp(c, 210));
        backToInputBtn.setOnClickListener(v -> switchToDiscoveryMode());
        backToInputBtn.setOnKeyListener(this::resBarKey);
        resBar.addView(backToInputBtn, Ui.margin(-2, Ui.dp(c, 36), 0, 0, Ui.dp(c, 14), 0));

        for (int i = 0; i < RESULT_TABS.length; i++) {
            final int idx = i;
            TextView tb = Ui.action(c, RESULT_TABS[i], -1, i == 0);
            tb.setMinHeight(Ui.dp(c, 36));
            tb.setTextSize(13f);
            Ui.padding(tb, 15, 0, 15, 0);
            tb.setOnClickListener(v -> {
                if (typeIdx == idx && searchLoading) return;
                selectType(idx);
                loadSearchPage(true);
            });
            tb.setOnKeyListener(this::resBarKey);
            typeBtns[i] = tb;
            resBar.addView(tb, Ui.margin(-2, Ui.dp(c, 36), i == 0 ? 0 : Ui.dp(c, 7), 0, 0, 0));
        }

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        spinner.setVisibility(GONE);
        resBar.addView(spinner, Ui.margin(Ui.dp(c, 18), Ui.dp(c, 18), 0, 0, Ui.dp(c, 8), 0));

        pageInfoText = Ui.ellipsis(c, "", 12f, Ui.TEXT_3, 1);
        pageInfoText.setGravity(Gravity.CENTER);
        resBar.addView(pageInfoText, Ui.lp(0, -2, 1f));

        TextView resQrBtn = Ui.action(c, "手机扫码", IconView.SHARE, false);
        resQrBtn.setMinHeight(Ui.dp(c, 36));
        resQrBtn.setTextSize(12.5f);
        Ui.padding(resQrBtn, 13, 0, 13, 0);
        resQrBtn.setOnClickListener(v -> openPhoneQrDialog());
        resQrBtn.setOnKeyListener(this::resBarKey);
        resBar.addView(resQrBtn, Ui.lp(-2, Ui.dp(c, 36)));

        resultsStage.addView(resBar, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        grid = new CardGrid(c, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (card.payload instanceof VideoItem) {
                VideoPlayerActivity.openFeed(getContext(), videoResults, index,
                        VideoPlayerActivity.FeedContext.search(activeKeyword, searchPage));
            } else if (card.payload instanceof PgcSeason) {
                PgcSeason s = (PgcSeason) card.payload;
                PgcDetailActivity.open(getContext(), s.seasonId, 0L, s.title);
            } else if (card.payload instanceof LiveRoom) {
                LivePlayerActivity.openList(getContext(), liveResults, index);
            } else if (card.payload instanceof UserProfile) {
                UserProfile u = (UserProfile) card.payload;
                UpSpaceActivity.open(getContext(), u.mid, u.name, u.avatar);
            }
        });
        grid.setOnNearEnd(() -> {
            if (isShown() && inResultsMode && !searchLoading && searchHasMore && grid.size() > 0) {
                loadSearchPage(false);
            }
        });
        grid.setOnExitTop(() -> Ui.forceFocus(typeBtns[typeIdx]));
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (totalItems > 0) {
                pageInfoText.setText(curPage + " / " + totalPages + (searchHasMore ? "+" : "") + " 页 · 已载 " + totalItems + " 条");
            }
        });
        FrameLayout body = new FrameLayout(c);
        body.addView(grid, new LayoutParams(-1, -1));
        emptyHost = new FrameLayout(c);
        emptyHost.setVisibility(GONE);
        body.addView(emptyHost, new LayoutParams(-1, -1));
        resultsStage.addView(body, Ui.lp(-1, 0, 1f));

        refreshHistoryChips();
    }

    private static TextView makeKeyBtn(Context c, String label) {
        TextView b = Ui.action(c, label, -1, false);
        b.setMinHeight(Ui.dp(c, 34));
        b.setTextSize(13.5f);
        b.setGravity(Gravity.CENTER);
        Ui.padding(b, 0, 0, 0, 0);
        b.setBackground(Ui.round(c, Ui.FILL, 9));
        b.setTextColor(Ui.TEXT);
        b.setOnFocusChangeListener((v, focused) -> {
            b.setBackground(Ui.round(c, focused ? Ui.FOCUS_FILL : Ui.FILL, 9));
            b.setTextColor(focused ? Ui.ON_FOCUS : Ui.TEXT);
            b.getPaint().setFakeBoldText(focused);
            b.invalidate();
        });
        return b;
    }

    private void onInputFocus(boolean focused) {
        suggestions.showInputHint(focused);
        if (!focused) hideIme();
    }

    private void setReplaceOnType(boolean replace) {
        replaceOnType = replace;
        boolean hasText = input.length() > 0;
        if (!hasText && clearBtn.hasFocus()) Ui.forceFocus(firstKeyBtn);
        clearBtn.setEnabled(hasText);
        clearBtn.setAlpha(hasText ? 1f : 0.42f);
        keyboardTip.setText(replace ? "按字母换词，选「退格」修改原词\n按返回回到顶部"
                : hasText ? "按返回删除一字，长按返回回到顶部\n长按确定选词"
                : "首字母 ZJL  ·  全拼 SANTI\n选中输入框按确定，可用系统输入法");
    }

    private boolean pickSuggestion(View key) {
        return suggestions.enterFrom(key);
    }

    // 不同遥控器会发送持续按下或单次 FLAG_LONG_PRESS。用同一条按键序列处理两种情况，
    // 长按移交焦点后消费松键，避免多输入一个字母或误点第一条结果。
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN
                && suggestions.isTopFocused()) {
            host.focusTopNav();
            return true;
        }
        if (!inResultsMode && !input.hasFocus() && code == KeyEvent.KEYCODE_DEL && leftDock.hasFocus()) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) backspaceChar();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    cancelHeldKey();
                    View current = findFocus();
                    if (matrix.contains(current)) {
                        heldKey = current;
                        postDelayed(holdToPick, ViewConfiguration.getLongPressTimeout());
                    }
                }
                if (heldKey != null) {
                    if (event.isLongPress()) holdToPick.run();
                    return true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP && heldKey != null) {
                View key = heldKey;
                if (!event.isCanceled() && event.getEventTime() - event.getDownTime()
                        >= ViewConfiguration.getLongPressTimeout()) holdToPick.run();
                boolean type = !enteredSuggestions && key.hasFocus() && !event.isCanceled();
                cancelHeldKey();
                if (type) key.performClick();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void cancelHeldKey() {
        removeCallbacks(holdToPick);
        heldKey = null;
        enteredSuggestions = false;
    }

    private void returnToKeyboard() {
        if (!suggestions.returnToEditor()) Ui.forceFocus(firstKeyBtn);
    }

    private void appendChar(String s) {
        int start = replaceOnType ? 0 : Math.max(0, input.getSelectionStart());
        int end = replaceOnType ? input.length() : Math.max(0, input.getSelectionEnd());
        if (replaceOnType) setReplaceOnType(false);
        int from = Math.min(start, end);
        int tailLength = input.length() - Math.max(start, end);
        input.getText().replace(from, Math.max(start, end), s);
        // 输入框未持有焦点时，部分系统会保留替换范围，导致下一个字母覆盖上一个。
        input.setSelection(input.length() - tailLength);
    }

    private void backspaceChar() {
        int start = input.getSelectionStart();
        int end = input.getSelectionEnd();
        if (start != end) appendChar("");
        else if (start > 0) {
            int left = Character.offsetByCodePoints(input.getText(), start, -1);
            input.getText().delete(left, start);
            input.setSelection(left);
        }
    }

    private void openPhoneQrDialog() {
        hideIme();
        host.openPhoneHelper(true);
    }

    private void updateSuggestions() {
        String keyword = input.getText().toString().trim();
        rightStage.setVisibility(keyword.isEmpty() ? VISIBLE : GONE);
        suggestions.update(keyword, history, hotWords);
    }

    private boolean inputKey(View v, int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) showIme();
            return true;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (!suggestions.enterFrom(v)) Ui.forceFocus(firstKeyBtn);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && input.getSelectionEnd() == input.length()) {
            return Ui.forceFocus(backspaceBtn);
        }
        return upToNavKey(v, keyCode, event);
    }

    private boolean keyboardEdgeKey(View v, int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.getAction() == KeyEvent.ACTION_DOWN) {
            return event.getRepeatCount() > 0 || suggestions.enterFrom(v);
        }
        return v == searchBtn && upToNavKey(v, keyCode, event);
    }

    private boolean upToNavKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        return false;
    }

    private boolean resBarKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (host != null) host.focusTopNav();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (emptyAction != null) Ui.forceFocus(emptyAction);
            else if (grid.size() > 0) grid.focusFirst();
            return true;
        }
        return false;
    }

    public boolean handleBack(boolean allowDelete) {
        if (inResultsMode) {
            switchToDiscoveryMode();
            return true;
        }
        if (suggestions.hasFocus()) {
            returnToKeyboard();
            return true;
        }
        if (allowDelete && !replaceOnType && input.length() > 0 && leftDock.hasFocus()
                && !input.hasFocus() && input.getSelectionEnd() > 0) {
            backspaceChar();
            return true;
        }
        return false;
    }

    private void switchToDiscoveryMode() {
        searchSeq++;
        searchLoading = false;
        inResultsMode = false;
        discoveryStage.setVisibility(VISIBLE);
        Ui.forceFocus(firstKeyBtn);
        setReplaceOnType(true);
        input.setSelection(input.length());
        resultsStage.setVisibility(GONE);
        refreshHistoryChips();
        updateSuggestions();
    }

    private void selectType(int index) {
        typeIdx = index;
        for (int i = 0; i < typeBtns.length; i++) Ui.setSelectedState(typeBtns[i], i == typeIdx);
    }

    private boolean focusHistory(boolean last) {
        if (historyBox.getVisibility() == VISIBLE && historyRow.getChildCount() > 0) {
            return Ui.forceFocus(historyRow.getChildAt(last ? historyRow.getChildCount() - 1 : 0));
        }
        host.focusTopNav();
        return true;
    }

    private void refreshHistoryChips() {
        Context c = getContext();
        List<String> hist = App.get().store().searchHistory();
        if (hist.equals(history)) return;
        history = hist;
        historyRow.removeAllViews();
        if (hist.isEmpty()) {
            historyBox.setVisibility(GONE);
            return;
        }
        historyBox.setVisibility(VISIBLE);
        int lim = Math.min(5, hist.size());
        for (int i = 0; i < lim; i++) {
            final String kw = hist.get(i);
            TextView chip = Ui.action(c, kw, -1, false);
            chip.setMinHeight(Ui.dp(c, 34));
            chip.setTextSize(12.5f);
            chip.setMaxWidth(Ui.dp(c, 90));
            Ui.padding(chip, 13, 0, 13, 0);
            boolean last = i == lim - 1;
            chip.setOnKeyListener((v, key, event) -> {
                if (last && event.getAction() == KeyEvent.ACTION_DOWN
                        && (key == KeyEvent.KEYCODE_DPAD_RIGHT || key == KeyEvent.KEYCODE_DPAD_UP))
                    return Ui.forceFocus(clearHistBtn);
                return upToNavKey(v, key, event);
            });
            chip.setOnClickListener(v -> performSearch(kw));
            historyRow.addView(chip, Ui.margin(-2, Ui.dp(c, 34), i == 0 ? 0 : Ui.dp(c, 7), 0, 0, 0));
        }
    }

    private void ensureHotKeywords() {
        if (hotLoaded || hotLoading) return;
        hotLoading = true;
        Context ctx = getContext();
        if (hotGridCol.getChildCount() == 0) {
            hotGridCol.addView(Ui.text(ctx, "正在同步全站实时热搜…", 13f, Ui.TEXT_3, false),
                    Ui.margin(-2, -2, 0, Ui.dp(ctx, 8), 0, 0));
        }
        Async.run(() -> App.get().api().hotSearchKeywords(), (kws, err) -> {
            hotLoading = false;
            Context c = getContext();
            hotGridCol.removeAllViews();
            if (kws == null || kws.isEmpty()) {
                TextView retry = Ui.action(c, "刷新实时热搜", IconView.REFRESH, false);
                retry.setMinHeight(Ui.dp(c, 36));
                retry.setTextSize(12.5f);
                Ui.padding(retry, 14, 0, 14, 0);
                retry.setOnClickListener(v -> ensureHotKeywords());
                retry.setOnKeyListener((v, key, event) -> event.getAction() == KeyEvent.ACTION_DOWN
                        && key == KeyEvent.KEYCODE_DPAD_UP && focusHistory(false));
                hotGridCol.addView(retry, Ui.margin(-2, Ui.dp(c, 36), 0, Ui.dp(c, 8), 0, 0));
                return;
            }
            hotLoaded = true;
            hotWords.clear();
            hotWords.addAll(kws);
            int lim = Math.min(10, kws.size());
            LinearLayout row = null;
            for (int i = 0; i < lim; i++) {
                if (i % 2 == 0) {
                    row = Ui.row(c);
                    hotGridCol.addView(row, Ui.margin(-1, -2, 0, i == 0 ? 0 : Ui.dp(c, 8), 0, 0));
                }
                final String kw = kws.get(i);
                final int rank = i + 1;
                View card = makeHotRankItem(c, rank, kw);
                if (i < 2) {
                    card.setOnKeyListener((v, key, event) -> event.getAction() == KeyEvent.ACTION_DOWN
                            && key == KeyEvent.KEYCODE_DPAD_UP && focusHistory(rank == 2));
                }
                LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(c, 42), 1f);
                if (i % 2 == 1) lp.leftMargin = Ui.dp(c, 10);
                row.addView(card, lp);
            }
        });
    }

    private View makeHotRankItem(Context c, final int rank, final String kw) {
        LinearLayout item = Ui.row(c);
        item.setFocusable(true);
        item.setClickable(true);
        Ui.disableDefaultHighlight(item);
        Ui.padding(item, 14, 0, 14, 0);
        item.setBackground(Ui.round(c, Ui.SURFACE, 11));

        final int rankColor = rank == 1 ? Ui.BILI_PINK : (rank == 2 ? Ui.GOLD : (rank == 3 ? Ui.CYAN : Ui.TEXT_4));
        final TextView num = Ui.bold(c, String.valueOf(rank), 14f, rankColor);
        num.setMinWidth(Ui.dp(c, 22));
        item.addView(num);

        final TextView label = Ui.ellipsis(c, kw, 13.5f, Ui.TEXT, 1);
        item.addView(label, Ui.lp(0, -2, 1f));

        item.setOnFocusChangeListener((v, has) -> {
            item.setBackground(has ? Ui.round(c, Ui.FOCUS_FILL, 11) : Ui.round(c, Ui.SURFACE, 11));
            num.setTextColor(has ? Ui.ON_FOCUS : rankColor);
            label.setTextColor(has ? Ui.ON_FOCUS : Ui.TEXT);
            label.getPaint().setFakeBoldText(has);
            label.invalidate();
        });
        item.setOnClickListener(v -> performSearch(kw));
        return item;
    }

    public void triggerExternalSearch(String kw) {
        selectType(0);
        performSearch(kw);
    }

    public void performSearch(String rawKeyword) {
        if (rawKeyword == null) return;
        final String kw = rawKeyword.trim();
        if (kw.isEmpty()) {
            host.notice("请先输入搜索词");
            Ui.forceFocus(firstKeyBtn);
            return;
        }
        if (kw.length() > ShareHub.MAX_SEARCH_LENGTH) {
            host.notice("搜索词太长，请缩短后重试");
            return;
        }
        // 关键词和投送分开处理，即使输入 BV 号也等用户确认结果后再播放。
        hideIme();
        suggestions.cancel();
        inResultsMode = true;
        if (!kw.equals(activeKeyword)) selectType(0);
        activeKeyword = kw;
        input.setText(kw);
        input.setSelection(kw.length());
        App.get().store().addSearchHistory(kw);
        resultsStage.setVisibility(VISIBLE);
        backToInputBtn.setText("修改「" + kw + "」");
        Ui.forceFocus(typeBtns[typeIdx]);
        discoveryStage.setVisibility(GONE);
        loadSearchPage(true);
    }

    private void showEmpty(boolean failed) {
        Context c = getContext();
        pageInfoText.setText("");
        TextView[] action = new TextView[1];
        LinearLayout card = Ui.emptyStateCard(c, failed ? IconView.REFRESH : IconView.SEARCH,
                failed ? "暂时无法搜索" : "没有找到相关" + RESULT_TABS[typeIdx],
                failed ? "请检查网络连接，或稍后再试。" : "试试其他分类，或换个更简短的关键词。",
                failed ? "重新搜索" : "修改搜索词", failed ? IconView.REFRESH : IconView.BACK,
                failed ? () -> loadSearchPage(true) : this::switchToDiscoveryMode, action);
        emptyAction = action[0];
        emptyAction.setOnKeyListener((v, key, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && key == KeyEvent.KEYCODE_DPAD_UP) {
                return Ui.forceFocus(typeBtns[typeIdx]);
            }
            return false;
        });
        emptyHost.addView(card, new LayoutParams(Ui.dp(c, 420), -2, Gravity.CENTER));
        emptyHost.setVisibility(VISIBLE);
        if (isShown() && typeBtns[typeIdx].hasFocus()) Ui.forceFocus(emptyAction);
    }

    private void loadSearchPage(final boolean reset) {
        if (searchLoading && !reset) return;
        final String kw = activeKeyword;
        if (kw == null || kw.isEmpty()) return;

        searchLoading = true;
        final int seq = ++searchSeq;
        final int mode = typeIdx;
        if (reset) {
            if (emptyHost.hasFocus() || grid.hasFocus()) Ui.forceFocus(typeBtns[mode]);
            emptyHost.setVisibility(GONE);
            emptyHost.removeAllViews();
            emptyAction = null;
            searchPage = 1;
            searchHasMore = true;
            videoResults.clear();
            liveResults.clear();
            pgcResults.clear();
            userResults.clear();
            grid.clear();
            pageInfoText.setText("搜索中…");
            grid.setMode(mode == 1 ? CardGrid.MODE_POSTER_3_4 : CardGrid.MODE_LANDSCAPE_16_9);
        }
        final int page = searchPage;
        spinner.setVisibility(VISIBLE);

        Async.run(() -> {
            if (mode == 0) return App.get().api().searchVideos(kw, page);
            if (mode == 1) return App.get().api().searchPgc(kw, page);
            if (mode == 2) return App.get().api().searchLive(kw, page);
            return App.get().api().searchUsers(kw, page);
        }, (res, err) -> {
            if (seq != searchSeq || !inResultsMode) return;
            searchLoading = false;
            spinner.setVisibility(GONE);
            if (err != null || res == null) {
                if (reset) showEmpty(true);
                else pageInfoText.setText("加载失败 · 到底后按 ↓ 重试");
                return;
            }
            List<CardGrid.Card> cards = new ArrayList<>();
            if (mode == 0) {
                Set<String> seen = new HashSet<>();
                for (VideoItem ev : videoResults) ev.registerKeys(seen);
                for (Object o : (List<?>) res) {
                    VideoItem v = (VideoItem) o;
                    if (v != null && !v.canonicalId().isEmpty() && !v.matchesAnyKey(seen)) {
                        v.registerKeys(seen);
                        videoResults.add(v);
                        cards.add(CardGrid.Card.fromVideo(v));
                    }
                }
            } else if (mode == 1) {
                Set<Long> seen = new HashSet<>();
                for (PgcSeason es : pgcResults) seen.add(es.seasonId);
                for (Object o : (List<?>) res) {
                    PgcSeason s = (PgcSeason) o;
                    if (s != null && s.seasonId > 0 && seen.add(s.seasonId)) {
                        pgcResults.add(s);
                        cards.add(CardGrid.Card.fromPgc(s));
                    }
                }
            } else if (mode == 2) {
                Set<Long> seen = new HashSet<>();
                for (LiveRoom er : liveResults) seen.add(er.roomId);
                for (Object o : (List<?>) res) {
                    LiveRoom r = (LiveRoom) o;
                    if (r != null && r.roomId > 0 && seen.add(r.roomId)) {
                        liveResults.add(r);
                        cards.add(CardGrid.Card.fromLive(r));
                    }
                }
            } else {
                Set<Long> seen = new HashSet<>();
                for (UserProfile eu : userResults) seen.add(eu.mid);
                for (Object o : (List<?>) res) {
                    UserProfile u = (UserProfile) o;
                    if (u == null || u.mid <= 0 || !seen.add(u.mid)) continue;
                    userResults.add(u);
                    CardGrid.Card c = new CardGrid.Card();
                    c.id = "up" + u.mid;
                    c.cover = u.fixAvatar();
                    c.title = u.name + (u.level > 0 ? (" · Lv." + u.level) : "");
                    c.topBadge = "UP主";
                    c.bottomBadge = VideoItem.formatCount(u.follower) + "粉丝";
                    c.subtitle = u.archiveCount + "个投稿";
                    c.payload = u;
                    cards.add(c);
                }
            }
            if (cards.isEmpty()) {
                searchHasMore = false;
                if (reset) showEmpty(false);
                else pageInfoText.setText("共 " + grid.size() + " 条");
                return;
            }
            searchPage = page + 1;
            if (reset) {
                grid.setData(cards);
                if (isShown() && typeBtns[mode].hasFocus()) grid.focusFirst();
            } else {
                grid.append(cards);
            }
        });
    }

    private void showIme() {
        setReplaceOnType(false);
        Ui.forceFocus(input);
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideIme() {
        try {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onShow() {
        refreshHistoryChips();
        ensureHotKeywords();
        if (inResultsMode) {
            grid.refreshProgress();
        } else updateSuggestions();
    }

    @Override
    public void onHide() {
        cancelHeldKey();
        suggestions.cancel();
        hideIme();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelHeldKey();
        searchSeq++;
        suggestions.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    public void refresh() {
        if (inResultsMode) loadSearchPage(true);
        else if (input.length() > 0) {
            suggestions.cancel();
            updateSuggestions();
        } else {
            hotLoaded = false;
            ensureHotKeywords();
        }
    }

    @Override
    public boolean focusFirst() {
        if (inResultsMode) {
            if (emptyAction != null) return Ui.forceFocus(emptyAction);
            if (grid.size() > 0 && grid.focusFirst()) return true;
            return Ui.forceFocus(backToInputBtn);
        }
        return Ui.forceFocus(firstKeyBtn);
    }
}

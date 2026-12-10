package tv.bilibili.lite;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.TvDialog;
import tv.bilibili.lite.util.AccountVault;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.Theme;

import java.util.List;

/**
 * YouTube TV 风格多账号免密秒切界面（「谁在观看？」+ 添加新账号 + 游客浏览模式 + 按 ↓ 移除账号）。
 */
public final class AccountPickerActivity extends Activity {
    public static final String EXTRA_COLD_START = "cold_start";

    private FrameLayout root;
    private LinearLayout cardsRow;
    private TextView removeBtn;
    private AccountVault.AccountRecord focusedRecord;
    private boolean coldStart;
    private boolean backDown;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        coldStart = getIntent().getBooleanExtra(EXTRA_COLD_START, false);
        Theme.applyWindow(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        populateCards();
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        LinearLayout center = Ui.column(this);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.padding(center, 48, 36, 48, 36);

        LinearLayout brand = Ui.row(this);
        brand.addView(Ui.brandIcon(this, 42), Ui.lp(Ui.dp(this, 42), Ui.dp(this, 42)));
        brand.addView(Ui.wordmark(this, 21), Ui.margin(-2, -2, Ui.dp(this, 12), 0, 0, 0));
        center.addView(brand, Ui.lp(-2, -2));

        TextView whoTitle = Ui.bold(this, "谁在观看？", 28f, Ui.TEXT);
        whoTitle.setGravity(Gravity.CENTER);
        center.addView(whoTitle, Ui.margin(-2, -2, 0, Ui.dp(this, 18), 0, Ui.dp(this, 6)));
        TextView whoSub = Ui.text(this, "已保存账号免扫码 0 秒直切 · 观看历史与推荐去重严格按账号隔离",
                13.5f, Ui.TEXT_3, false);
        whoSub.setGravity(Gravity.CENTER);
        center.addView(whoSub, Ui.margin(-2, -2, 0, 0, 0, Ui.dp(this, 28)));

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        cardsRow = Ui.row(this);
        cardsRow.setGravity(Gravity.CENTER);
        hs.addView(cardsRow);
        center.addView(hs, Ui.lp(-2, -2));

        removeBtn = Ui.action(this, "移除账号", IconView.TRASH, false);
        removeBtn.setVisibility(View.INVISIBLE);
        removeBtn.setOnClickListener(v -> {
            final AccountVault.AccountRecord target = focusedRecord;
            if (target == null) return;
            TvDialog.confirm(this, "从此电视移除账号？",
                    "将清除「" + target.displayName() + "」在本机的免密登录凭证与本地观看历史。",
                    "确认移除", () -> {
                        App.get().accounts().removeAccount(target.id);
                        focusedRecord = null;
                        populateCards();
                    });
        });
        center.addView(removeBtn, Ui.margin(-2, Ui.dp(this, 42), 0, Ui.dp(this, 26), 0, 0));

        root.addView(center, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(root);
    }

    private void populateCards() {
        cardsRow.removeAllViews();
        List<AccountVault.AccountRecord> list = App.get().accounts().list();
        String activeId = App.get().accounts().activeAccountId();
        int prefIdx = App.get().accounts().preferredFocusIndex();
        View defaultFocus = null;

        for (int i = 0; i < list.size(); i++) {
            final AccountVault.AccountRecord rec = list.get(i);
            boolean isCurrent = rec.id.equals(activeId) && App.get().api().loggedIn();
            LinearLayout card = makeTile(rec.displayName(),
                    rec.isVip() ? "大会员" : (rec.level > 0 ? ("Lv." + rec.level) : "B站用户"),
                    isCurrent ? "当前使用" : "", rec.avatar, -1);
            card.setOnFocusChangeListener((v, has) -> {
                styleTile(card, has);
                if (has) {
                    focusedRecord = rec;
                    removeBtn.setText("按 ↓ 移除「" + rec.displayName() + "」");
                    removeBtn.setVisibility(View.VISIBLE);
                }
            });
            card.setOnClickListener(v -> {
                if (App.get().accounts().activateAccount(rec.id)) {
                    enterHome();
                } else {
                    startActivity(new Intent(this, LoginActivity.class));
                }
            });
            cardsRow.addView(card, Ui.margin(Ui.dp(this, 162), Ui.dp(this, 206),
                    i == 0 ? 0 : Ui.dp(this, 18), 0, 0, 0));
            if (i == prefIdx) defaultFocus = card;
        }

        // 添加账号卡
        LinearLayout addCard = makeTile("添加账号", "手机 B 站扫码", "", "", IconView.PLUS);
        addCard.setOnFocusChangeListener((v, has) -> {
            styleTile(addCard, has);
            if (has) removeBtn.setVisibility(View.INVISIBLE);
        });
        addCard.setOnClickListener(v -> startActivity(
                new Intent(this, LoginActivity.class).putExtra(LoginActivity.EXTRA_ADD_ACCOUNT, true)));
        cardsRow.addView(addCard, Ui.margin(Ui.dp(this, 162), Ui.dp(this, 206),
                cardsRow.getChildCount() == 0 ? 0 : Ui.dp(this, 18), 0, 0, 0));
        if (defaultFocus == null) defaultFocus = addCard;

        // 游客模式卡
        LinearLayout guestCard = makeTile("游客浏览", "免登录直接看", "", "", IconView.BANGUMI);
        guestCard.setOnFocusChangeListener((v, has) -> {
            styleTile(guestCard, has);
            if (has) removeBtn.setVisibility(View.INVISIBLE);
        });
        guestCard.setOnClickListener(v -> {
            App.get().accounts().switchToGuestMode();
            enterHome();
        });
        cardsRow.addView(guestCard, Ui.margin(Ui.dp(this, 162), Ui.dp(this, 206), Ui.dp(this, 18), 0, 0, 0));

        final View toFocus = defaultFocus;
        toFocus.post(toFocus::requestFocus);
    }

    private LinearLayout makeTile(String name, String sub, String tag, String avatarUrl, int iconType) {
        LinearLayout box = Ui.column(this);
        box.setGravity(Gravity.CENTER);
        box.setFocusable(true);
        box.setClickable(true);
        Ui.disableDefaultHighlight(box);
        Ui.padding(box, 16, 18, 16, 16);
        styleTile(box, false);

        int avPx = Ui.dp(this, 76);
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(Ui.pill(this, Ui.SURFACE_3));
        if (iconType >= 0) {
            IconView iv = new IconView(this, iconType, 30);
            iv.setColor(Ui.BILI_PINK);
            circle.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30), Gravity.CENTER));
        } else {
            ImageView iv = new ImageView(this);
            if (avatarUrl != null && !avatarUrl.isEmpty()) {
                Images.load(avatarUrl, iv, avPx, -1);
            }
            circle.addView(iv, new FrameLayout.LayoutParams(avPx, avPx));
        }
        box.addView(circle, Ui.lp(avPx, avPx));

        TextView title = Ui.ellipsis(this, name, 15.5f, Ui.TEXT, 1);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        box.addView(title, Ui.margin(-1, -2, 0, Ui.dp(this, 14), 0, 0));

        TextView subtitle = Ui.ellipsis(this, sub, 12f, Ui.ACCENT_TEXT, 1);
        subtitle.setGravity(Gravity.CENTER);
        box.addView(subtitle, Ui.margin(-1, -2, 0, Ui.dp(this, 4), 0, 0));

        if (tag != null && !tag.isEmpty()) {
            TextView pill = Ui.text(this, tag, 10.5f, 0xFF18060D, true);
            pill.setBackground(Ui.pill(this, Ui.BILI_PINK));
            Ui.padding(pill, 8, 2, 8, 2);
            box.addView(pill, Ui.margin(-2, -2, 0, Ui.dp(this, 6), 0, 0));
        }
        return box;
    }

    private void styleTile(LinearLayout tile, boolean focused) {
        tile.setBackground(focused
                ? Ui.roundStroke(this, Ui.SURFACE_2, 18, Ui.BILI_PINK, 3f)
                : Ui.roundStroke(this, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        float s = focused ? 1.05f : 1f;
        tile.animate().cancel();
        tile.animate().scaleX(s).scaleY(s).setDuration(120).setInterpolator(Ui.ease()).start();
    }

    private void enterHome() {
        App.markColdStartPicked();
        setResult(RESULT_OK);
        if (coldStart || (isTaskRoot() && getCallingActivity() == null)) {
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        finish();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) backDown = true;
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean fire = backDown && !event.isCanceled();
                backDown = false;
                if (fire) {
                    if (coldStart) enterHome();
                    else finish();
                }
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}

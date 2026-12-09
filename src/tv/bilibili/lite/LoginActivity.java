package tv.bilibili.lite;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.net.BiliApi;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.Theme;

/**
 * 手机哔哩哔哩 App 扫码登录页（支持二维码倒计时自动续期、已扫码即时反馈与免登录游客跳过）。
 */
public final class LoginActivity extends Activity {
    public static final String EXTRA_ADD_ACCOUNT = "add_account";

    private FrameLayout root;
    private ImageView qrView;
    private LinearLayout scannedMask;
    private TextView statusText;
    private TextView refreshBtn;
    private TextView guestBtn;

    private boolean addAccountMode;
    private String qrcodeKey = "";
    private long expireAtMs;
    private boolean polling;
    private boolean scanned;
    private boolean completing;
    private int qrSeq;
    private boolean backDown;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable pollTask = this::pollOnce;
    private final Runnable tickTask = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || !polling) return;
            long leftSec = (expireAtMs - System.currentTimeMillis()) / 1000L;
            if (leftSec <= 0) {
                loadQr();
                return;
            }
            if (!scanned && !completing) {
                statusText.setText("请使用手机哔哩哔哩扫码（" + leftSec + " 秒后自动刷新）");
            }
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        addAccountMode = getIntent().getBooleanExtra(EXTRA_ADD_ACCOUNT, false);
        if (addAccountMode && !App.get().api().isAddingAccount()) {
            App.get().accounts().beginAddAccount();
        }
        Theme.applyWindow(this);
        buildUi();
        loadQr();
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        LinearLayout container = Ui.row(this);
        container.setGravity(Gravity.CENTER);
        Ui.padding(container, 56, 36, 56, 36);

        // 左侧步骤说明
        LinearLayout left = Ui.column(this);
        LinearLayout brandRow = Ui.row(this);
        brandRow.addView(Ui.brandIcon(this, 48), Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        brandRow.addView(Ui.wordmark(this, 24), Ui.margin(-2, -2, Ui.dp(this, 14), 0, 0, 0));
        left.addView(brandRow);

        left.addView(Ui.bold(this, addAccountMode ? "添加新的 B 站账号" : "手机扫码登录哔哩哔哩",
                26f, Ui.TEXT), Ui.margin(-2, -2, 0, Ui.dp(this, 18), 0, Ui.dp(this, 10)));
        left.addView(Ui.text(this, "登录后自动同步大会员 4K / 1080P60 超清画质、关注动态、历史记录与全部收藏夹。",
                14.5f, Ui.TEXT_2, false), Ui.margin(Ui.dp(this, 420), -2, 0, 0, 0, Ui.dp(this, 22)));

        String[] steps = {
                "1. 打开手机上的「哔哩哔哩」App",
                "2. 点击首页右上角或「我的」页面右上角「扫一扫」图标",
                "3. 扫描右侧二维码并在手机上点击「确认登录」"
        };
        for (String step : steps) {
            left.addView(Ui.text(this, step, 15f, Ui.TEXT, true),
                    Ui.margin(-2, -2, 0, 0, 0, Ui.dp(this, 12)));
        }

        LinearLayout btnRow = Ui.row(this);
        refreshBtn = Ui.action(this, "刷新二维码", IconView.REFRESH, true);
        refreshBtn.setOnClickListener(v -> loadQr());
        btnRow.addView(refreshBtn, Ui.lp(-2, Ui.dp(this, 44)));

        guestBtn = Ui.action(this, addAccountMode ? "取消并返回原账号" : "暂不登录，直接看视频", -1, false);
        guestBtn.setOnClickListener(v -> cancelAndExit());
        btnRow.addView(guestBtn, Ui.margin(-2, Ui.dp(this, 44), Ui.dp(this, 12), 0, 0, 0));
        left.addView(btnRow, Ui.margin(-2, -2, 0, Ui.dp(this, 18), 0, 0));
        container.addView(left, Ui.margin(-2, -2, 0, 0, Ui.dp(this, 56), 0));

        // 右侧白色圆角二维码卡片
        LinearLayout right = Ui.column(this);
        right.setGravity(Gravity.CENTER_HORIZONTAL);
        right.setBackground(Ui.roundStroke(this, Ui.SURFACE, 22, Ui.SEPARATOR, 1f));
        Ui.padding(right, 28, 26, 28, 24);

        int qrPx = Ui.dp(this, 210);
        FrameLayout qrFrame = new FrameLayout(this);
        qrFrame.setBackground(Ui.round(this, Color.WHITE, 16));
        Ui.padding(qrFrame, 12, 12, 12, 12);

        qrView = new ImageView(this);
        qrFrame.addView(qrView, new FrameLayout.LayoutParams(qrPx, qrPx));

        scannedMask = Ui.column(this);
        scannedMask.setGravity(Gravity.CENTER);
        scannedMask.setBackground(Ui.round(this, 0xEB141822, 12));
        scannedMask.addView(Ui.bold(this, "已扫码", 20f, Ui.BILI_PINK));
        scannedMask.addView(Ui.text(this, "请在手机上点击确认", 13f, 0xFFFFFFFF, false),
                Ui.margin(-2, -2, 0, Ui.dp(this, 6), 0, 0));
        scannedMask.setVisibility(android.view.View.GONE);
        qrFrame.addView(scannedMask, new FrameLayout.LayoutParams(qrPx, qrPx));

        right.addView(qrFrame);
        statusText = Ui.text(this, "正在获取登录二维码…", 13.5f, Ui.TEXT_2, true);
        statusText.setGravity(Gravity.CENTER);
        right.addView(statusText, Ui.margin(Ui.dp(this, 236), -2, 0, Ui.dp(this, 14), 0, 0));
        container.addView(right);

        root.addView(container, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);
        Ui.forceFocus(refreshBtn);
    }

    private void loadQr() {
        polling = false;
        scanned = false;
        completing = false;
        handler.removeCallbacks(pollTask);
        handler.removeCallbacks(tickTask);
        scannedMask.setVisibility(android.view.View.GONE);
        statusText.setText("正在获取登录二维码…");

        final int seq = ++qrSeq;
        Async.runLogin(() -> App.get().api().generateQr(), (qr, err) -> {
            if (isFinishing() || seq != qrSeq) return;
            if (qr == null || qr.url.isEmpty() || qr.qrcodeKey.isEmpty()) {
                statusText.setText("二维码获取失败，请点击左侧刷新重试");
                return;
            }
            qrcodeKey = qr.qrcodeKey;
            Bitmap bmp = Images.qr(qr.url, Ui.dp(this, 210));
            if (bmp != null) qrView.setImageBitmap(bmp);
            expireAtMs = System.currentTimeMillis() + 170_000L;
            polling = true;
            handler.post(tickTask);
            handler.postDelayed(pollTask, 2000L);
        });
    }

    private void pollOnce() {
        if (isFinishing() || !polling || completing || qrcodeKey.isEmpty()) return;
        final int seq = qrSeq;
        final String key = qrcodeKey;
        Async.runLogin(() -> App.get().api().pollQr(key), (res, err) -> {
            if (isFinishing() || seq != qrSeq || !polling) return;
            if (res == null) {
                handler.postDelayed(pollTask, 2600L);
                return;
            }
            if (res.code == 86101) {
                // 未扫码
                handler.postDelayed(pollTask, 2200L);
            } else if (res.code == 86090) {
                // 已扫码待确认
                scanned = true;
                scannedMask.setVisibility(android.view.View.VISIBLE);
                statusText.setText("已扫码，等待手机确认登录…");
                handler.postDelayed(pollTask, 1500L);
            } else if (res.code == 86038) {
                // 已过期自动换新
                loadQr();
            } else if (res.code == 0) {
                completing = true;
                polling = false;
                statusText.setText("登录成功，正在同步账号信息…");
                completeLogin();
            } else {
                handler.postDelayed(pollTask, 2500L);
            }
        });
    }

    private void completeLogin() {
        Async.runLogin(() -> App.get().api().fetchSelfProfile(), (UserProfile profile, Exception err) -> {
            if (isFinishing()) return;
            App.get().accounts().commitNewlyLoggedInAccount(profile);
            App.markColdStartPicked();
            setResult(RESULT_OK);
            if (isTaskRoot() && getCallingActivity() == null) {
                startActivity(new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            finish();
        });
    }

    private void cancelAndExit() {
        polling = false;
        handler.removeCallbacks(pollTask);
        handler.removeCallbacks(tickTask);
        if (addAccountMode) {
            App.get().accounts().cancelAddAccount();
        }
        App.markColdStartPicked();
        setResult(RESULT_CANCELED);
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
                if (fire) cancelAndExit();
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        polling = false;
        handler.removeCallbacks(pollTask);
        handler.removeCallbacks(tickTask);
        super.onDestroy();
    }
}

package tv.bilibili.lite;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.CardGrid;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * UP 主个人空间页（展示 UP 主头像、签名、粉丝量、关注/取消关注按钮与全部投稿视频连播网格）。
 */
public final class UpSpaceActivity extends Activity {
    private static final String EXTRA_MID = "mid";
    private static final String EXTRA_NAME = "name";
    private static final String EXTRA_AVATAR = "avatar";

    private FrameLayout root;
    private ImageView avatarView;
    private TextView nameText;
    private TextView statsText;
    private TextView signText;
    private TextView followBtn;
    private ProgressBar spinner;
    private CardGrid grid;

    private long mid;
    private String upName = "";
    private boolean followed;
    private int nextPage = 1;
    private boolean loading;
    private boolean hasMore = true;
    private final List<VideoItem> videos = new ArrayList<>();
    private boolean backDown;

    public static void open(Context c, long mid, String name, String avatar) {
        if (mid <= 0) return;
        c.startActivity(new Intent(c, UpSpaceActivity.class)
                .putExtra(EXTRA_MID, mid)
                .putExtra(EXTRA_NAME, name == null ? "" : name)
                .putExtra(EXTRA_AVATAR, avatar == null ? "" : avatar));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Theme.applyWindow(this);
        mid = getIntent().getLongExtra(EXTRA_MID, 0L);
        upName = getIntent().getStringExtra(EXTRA_NAME);
        String initAvatar = getIntent().getStringExtra(EXTRA_AVATAR);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        FocusScrollView scroll = new FocusScrollView(this);
        LinearLayout col = Ui.column(this);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 44, 24, 44, 42);
        scroll.addView(col, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = Ui.row(this);
        header.setBackground(Ui.roundStroke(this, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        Ui.padding(header, 22, 18, 22, 18);

        int avPx = Ui.dp(this, 64);
        avatarView = new ImageView(this);
        avatarView.setBackground(Ui.pill(this, Ui.SURFACE_2));
        if (initAvatar != null && !initAvatar.isEmpty()) Images.load(initAvatar, avatarView, avPx, -1);
        header.addView(avatarView, Ui.margin(avPx, avPx, 0, 0, Ui.dp(this, 18), 0));

        LinearLayout meta = Ui.column(this);
        nameText = Ui.bold(this, upName == null || upName.isEmpty() ? ("UP主 " + mid) : upName, 20f, Ui.TEXT);
        meta.addView(nameText);
        statsText = Ui.text(this, "UID " + mid, 12.5f, Ui.ACCENT_TEXT, true);
        meta.addView(statsText, Ui.margin(-1, -2, 0, Ui.dp(this, 4), 0, Ui.dp(this, 4)));
        signText = Ui.ellipsis(this, "", 12.5f, Ui.TEXT_3, 2);
        meta.addView(signText);
        header.addView(meta, Ui.lp(0, -2, 1f));

        followBtn = Ui.action(this, "+ 关注 UP 主", IconView.PLUS, true);
        followBtn.setOnClickListener(v -> toggleFollow());
        header.addView(followBtn, Ui.margin(-2, Ui.dp(this, 42), Ui.dp(this, 14), 0, 0, 0));

        TextView backBtn = Ui.action(this, "返回", IconView.BACK, false);
        backBtn.setOnClickListener(v -> finish());
        header.addView(backBtn, Ui.margin(-2, Ui.dp(this, 42), Ui.dp(this, 10), 0, 0, 0));

        col.addView(header, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 18)));

        LinearLayout subHead = Ui.row(this);
        subHead.addView(Ui.bold(this, "全部投稿视频", 17f, Ui.TEXT), Ui.lp(0, -2, 1f));
        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        subHead.addView(spinner, Ui.lp(Ui.dp(this, 22), Ui.dp(this, 22)));
        col.addView(subHead, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 12)));

        grid = new CardGrid(this, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                VideoPlayerActivity.openPlaylist(this, videos, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && hasMore && nextPage <= 6) loadVideos();
        });
        col.addView(grid, Ui.lp(-1, -2));

        setContentView(root);
        loadProfile();
        loadVideos();
    }

    private void loadProfile() {
        Async.run(() -> App.get().api().upProfile(mid), (UserProfile u, Exception err) -> {
            if (isFinishing() || u == null) return;
            upName = u.name;
            followed = u.isFollowed;
            nameText.setText(u.name + (u.level > 0 ? ("  Lv." + u.level) : ""));
            Images.load(u.fixAvatar(), avatarView, Ui.dp(this, 64), -1);
            statsText.setText("粉丝 " + VideoItem.formatCount(u.follower)
                    + "  ·  关注 " + VideoItem.formatCount(u.following)
                    + "  ·  投稿 " + u.archiveCount);
            signText.setText(u.sign);
            paintFollowBtn();
        });
    }

    private void paintFollowBtn() {
        followBtn.setText(followed ? "已关注" : "+ 关注 UP 主");
        Ui.setSelectedState(followBtn, !followed);
    }

    private void toggleFollow() {
        if (!App.get().api().loggedIn()) {
            Ui.notice(root, "请先扫码登录 B 站账号");
            startActivity(new Intent(this, LoginActivity.class));
            return;
        }
        final boolean want = !followed;
        Async.run(() -> App.get().api().followUp(mid, want), (ok, err) -> {
            if (isFinishing()) return;
            if (Boolean.TRUE.equals(ok)) {
                followed = want;
                paintFollowBtn();
                Ui.notice(root, followed ? ("已关注 " + upName) : "已取消关注");
            } else {
                Ui.notice(root, err != null ? err.getMessage() : "操作失败");
            }
        });
    }

    private void loadVideos() {
        if (loading || !hasMore) return;
        loading = true;
        spinner.setVisibility(android.view.View.VISIBLE);
        final int p = nextPage;
        Async.run(() -> App.get().api().upVideos(mid, p, upName), (list, err) -> {
            if (isFinishing()) return;
            loading = false;
            spinner.setVisibility(android.view.View.GONE);
            if (list == null || list.isEmpty()) {
                hasMore = false;
                return;
            }
            nextPage++;
            List<CardGrid.Card> cards = new ArrayList<>(list.size());
            for (VideoItem v : list) cards.add(CardGrid.Card.fromVideo(v));
            if (p == 1) {
                videos.clear();
                videos.addAll(list);
                grid.setData(cards);
                grid.post(grid::focusFirst);
            } else {
                videos.addAll(list);
                grid.append(cards);
            }
        });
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
                if (fire) finish();
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}

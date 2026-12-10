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
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * UP 主个人空间固定视口舞台（顶部紧凑 UP 名片栏 + 下方 4×2 虚拟化投稿舞台，支持上下键连播与观看记忆回显）。
 */
public final class UpSpaceActivity extends Activity {
    private static final String EXTRA_MID = "mid";
    private static final String EXTRA_NAME = "name";
    private static final String EXTRA_AVATAR = "avatar";

    private FrameLayout root;
    private ImageView avatarView;
    private TextView nameText;
    private TextView statsText;
    private TextView followBtn;
    private TextView pageInfoText;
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

        LinearLayout col = Ui.column(this);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 38, 18, 38, 18);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = Ui.row(this);
        header.setBackground(Ui.roundStroke(this, Ui.SURFACE, 16, Ui.SEPARATOR, 1f));
        Ui.padding(header, 18, 12, 18, 12);

        int avPx = Ui.dp(this, 48);
        avatarView = new ImageView(this);
        avatarView.setBackground(Ui.pill(this, Ui.SURFACE_2));
        if (initAvatar != null && !initAvatar.isEmpty()) Images.load(initAvatar, avatarView, avPx, -1);
        header.addView(avatarView, Ui.margin(avPx, avPx, 0, 0, Ui.dp(this, 14), 0));

        LinearLayout meta = Ui.column(this);
        nameText = Ui.bold(this, upName == null || upName.isEmpty() ? ("UP主 " + mid) : upName, 17.5f, Ui.TEXT);
        nameText.setSingleLine(true);
        meta.addView(nameText);
        statsText = Ui.ellipsis(this, "UID " + mid, 12f, Ui.TEXT_3, 1);
        meta.addView(statsText, Ui.margin(-1, -2, 0, Ui.dp(this, 3), 0, 0));
        header.addView(meta, Ui.lp(0, -2, 1f));

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        header.addView(spinner, Ui.margin(Ui.dp(this, 18), Ui.dp(this, 18), 0, 0, Ui.dp(this, 10), 0));

        pageInfoText = Ui.text(this, "", 12f, Ui.TEXT_3, true);
        header.addView(pageInfoText, Ui.margin(-2, -2, 0, 0, Ui.dp(this, 12), 0));

        followBtn = Ui.action(this, "+ 关注", IconView.PLUS, true);
        followBtn.setMinHeight(Ui.dp(this, 38));
        followBtn.setOnClickListener(v -> toggleFollow());
        followBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && grid.size() > 0) {
                grid.focusFirst();
                return true;
            }
            return false;
        });
        header.addView(followBtn, Ui.margin(-2, Ui.dp(this, 38), 0, 0, Ui.dp(this, 8), 0));

        TextView backBtn = Ui.action(this, "返回", IconView.BACK, false);
        backBtn.setMinHeight(Ui.dp(this, 38));
        backBtn.setOnClickListener(v -> finish());
        backBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && grid.size() > 0) {
                grid.focusFirst();
                return true;
            }
            return false;
        });
        header.addView(backBtn, Ui.lp(-2, Ui.dp(this, 38)));

        col.addView(header, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 14)));

        grid = new CardGrid(this, CardGrid.MODE_LANDSCAPE_16_9);
        grid.setOnPick((card, index) -> {
            if (index >= 0 && index < videos.size()) {
                VideoPlayerActivity.openPlaylist(this, videos, index);
            }
        });
        grid.setOnNearEnd(() -> {
            if (!loading && hasMore && nextPage <= 6) loadVideos();
        });
        grid.setOnExitTop(() -> Ui.forceFocus(followBtn));
        grid.setOnViewportChange((curPage, totalPages, totalItems) -> {
            if (totalItems > 0) pageInfoText.setText("投稿 · " + curPage + "/" + totalPages + " 页");
        });
        col.addView(grid, Ui.lp(-1, 0, 1f));

        setContentView(root);
        loadProfile();
        loadVideos();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (grid != null) grid.refreshProgress();
    }

    private void loadProfile() {
        Async.run(() -> App.get().api().upProfile(mid), (UserProfile u, Exception err) -> {
            if (isFinishing() || u == null) return;
            upName = u.name;
            followed = u.isFollowed;
            nameText.setText(u.name + (u.level > 0 ? ("  Lv." + u.level) : ""));
            Images.load(u.fixAvatar(), avatarView, Ui.dp(this, 48), -1);
            String sign = (u.sign == null || u.sign.isEmpty()) ? "" : ("  ·  " + u.sign);
            statsText.setText("粉丝 " + VideoItem.formatCount(u.follower)
                    + "  ·  投稿 " + u.archiveCount + sign);
            paintFollowBtn();
        });
    }

    private void paintFollowBtn() {
        followBtn.setText(followed ? "已关注" : "+ 关注");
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

package tv.bilibili.lite.ui;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.App;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;

import java.util.List;

/**
 * 播放页右侧大屏高赞评论抽屉（含置顶评论、UP主标识、点赞数与楼中楼热门回复预览）。
 */
public final class CommentDrawerView extends FrameLayout {
    private final LinearLayout panel;
    private final TextView headerTitle;
    private final ProgressBar spinner;
    private final TextView emptyText;
    private final LinearLayout listCol;
    private final FocusScrollView scroll;

    private long currentAid;
    private int nextPage = 1;
    private boolean loading;
    private boolean hasMore = true;
    private Runnable onClose;

    public CommentDrawerView(Context c) {
        super(c);
        setBackgroundColor(0x88000000);
        setVisibility(GONE);
        setClickable(true);

        panel = Ui.column(c);
        panel.setBackground(Ui.roundStroke(c, 0xF5151923, 0, Ui.SEPARATOR, 1f));
        Ui.padding(panel, 24, 22, 24, 22);
        LayoutParams plp = new LayoutParams(Ui.dp(c, 390), -1, Gravity.RIGHT);
        addView(panel, plp);

        LinearLayout head = Ui.row(c);
        headerTitle = Ui.bold(c, "热门评论", 18.5f, Ui.TEXT);
        head.addView(headerTitle, Ui.lp(0, -2, 1f));
        TextView closeBtn = Ui.action(c, "收起", -1, false);
        closeBtn.setOnClickListener(v -> close());
        head.addView(closeBtn, Ui.lp(-2, Ui.dp(c, 38)));
        panel.addView(head, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        spinner = new ProgressBar(c);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        panel.addView(spinner, Ui.margin(Ui.dp(c, 28), Ui.dp(c, 28), 0, Ui.dp(c, 16), 0, 0));

        emptyText = Ui.text(c, "", 14f, Ui.TEXT_3, false);
        emptyText.setVisibility(GONE);
        panel.addView(emptyText, Ui.margin(-1, -2, 0, Ui.dp(c, 16), 0, 0));

        scroll = new FocusScrollView(c);
        scroll.setOnNearBottom(this::loadMore);
        listCol = Ui.column(c);
        scroll.addView(listCol, new LayoutParams(-1, -2));
        panel.addView(scroll, Ui.lp(-1, 0, 1f));
    }

    public void setOnClose(Runnable onClose) {
        this.onClose = onClose;
    }

    public boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    public void open(long aid, long replyCount) {
        if (aid <= 0) return;
        headerTitle.setText(replyCount > 0 ? ("热门评论 (" + VideoItem.formatCount(replyCount) + ")") : "热门评论");
        setVisibility(VISIBLE);
        panel.setTranslationX(Ui.dp(getContext(), 60));
        panel.setAlpha(0f);
        panel.animate().translationX(0f).alpha(1f).setDuration(180).setInterpolator(Ui.ease()).start();

        if (aid != currentAid || listCol.getChildCount() == 0) {
            currentAid = aid;
            nextPage = 1;
            hasMore = true;
            listCol.removeAllViews();
            loadMore();
        } else if (listCol.getChildCount() > 0) {
            listCol.getChildAt(0).requestFocus();
        }
    }

    public void close() {
        if (!isOpen()) return;
        setVisibility(GONE);
        if (onClose != null) onClose.run();
    }

    private void loadMore() {
        if (loading || !hasMore || currentAid <= 0) return;
        loading = true;
        if (listCol.getChildCount() == 0) {
            spinner.setVisibility(VISIBLE);
            emptyText.setVisibility(GONE);
        }
        final long targetAid = currentAid;
        final int page = nextPage;
        Async.run(() -> App.get().api().videoComments(targetAid, page), (comments, err) -> {
            if (targetAid != currentAid) return;
            loading = false;
            spinner.setVisibility(GONE);
            if (comments == null || comments.isEmpty()) {
                hasMore = false;
                if (listCol.getChildCount() == 0) {
                    emptyText.setText(err != null ? "评论加载失败，请稍后重试" : "暂无评论");
                    emptyText.setVisibility(VISIBLE);
                }
                return;
            }
            nextPage++;
            appendComments(comments, page == 1);
        });
    }

    private void appendComments(List<UserProfile.Comment> list, boolean focusFirst) {
        Context c = getContext();
        View firstAdded = null;
        for (UserProfile.Comment cm : list) {
            LinearLayout card = Ui.column(c);
            card.setFocusable(true);
            card.setClickable(true);
            Ui.disableDefaultHighlight(card);
            Ui.padding(card, 14, 12, 14, 12);
            card.setBackground(Ui.round(c, Ui.SURFACE_2, 12));
            card.setOnFocusChangeListener((v, has) -> card.setBackground(has
                    ? Ui.roundStroke(c, Ui.SURFACE_3, 12, Ui.BILI_PINK, 2f)
                    : Ui.round(c, Ui.SURFACE_2, 12)));

            LinearLayout userRow = Ui.row(c);
            ImageView av = new ImageView(c);
            int avPx = Ui.dp(c, 26);
            Images.load(cm.avatar, av, avPx, -1);
            userRow.addView(av, Ui.margin(avPx, avPx, 0, 0, Ui.dp(c, 8), 0));

            String nameBadge = cm.uname + (cm.isUp ? " [UP]" : "") + (cm.level > 0 ? (" Lv." + cm.level) : "");
            TextView uname = Ui.bold(c, nameBadge, 12.5f, cm.isUp || cm.vip ? Ui.BILI_PINK : Ui.TEXT_2);
            userRow.addView(uname, Ui.lp(0, -2, 1f));

            TextView likes = Ui.text(c, "赞 " + VideoItem.formatCount(cm.likeCount), 11.5f, Ui.TEXT_3, false);
            userRow.addView(likes);
            card.addView(userRow);

            TextView body = Ui.text(c, cm.message, 13.5f, Ui.TEXT, false);
            card.addView(body, Ui.margin(-1, -2, 0, Ui.dp(c, 7), 0, 0));

            String meta = (cm.timeText == null ? "" : cm.timeText)
                    + (cm.location != null && !cm.location.isEmpty() ? (" · " + cm.location) : "");
            if (!meta.isEmpty()) {
                card.addView(Ui.text(c, meta, 11f, Ui.TEXT_4, false),
                        Ui.margin(-1, -2, 0, Ui.dp(c, 5), 0, 0));
            }

            if (!cm.replies.isEmpty()) {
                LinearLayout subBox = Ui.column(c);
                subBox.setBackground(Ui.round(c, 0x33000000, 8));
                Ui.padding(subBox, 10, 7, 10, 7);
                int lim = Math.min(2, cm.replies.size());
                for (int i = 0; i < lim; i++) {
                    UserProfile.Comment sr = cm.replies.get(i);
                    TextView st = Ui.ellipsis(c, sr.uname + "：" + sr.message, 12f, Ui.TEXT_2, 2);
                    subBox.addView(st, Ui.margin(-1, -2, 0, i == 0 ? 0 : Ui.dp(c, 4), 0, 0));
                }
                card.addView(subBox, Ui.margin(-1, -2, 0, Ui.dp(c, 7), 0, 0));
            }

            listCol.addView(card, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));
            if (firstAdded == null) firstAdded = card;
        }
        if (focusFirst && firstAdded != null && isOpen()) {
            firstAdded.requestFocus();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP) close();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}

package tv.bilibili.lite;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.ui.IconView;
import tv.bilibili.lite.ui.Ui;
import tv.bilibili.lite.ui.widget.FocusScrollView;
import tv.bilibili.lite.ui.widget.RoundFrame;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * 番剧 / 国创 / 电影 / 纪录片 / 电视剧详情与全剧集选集页。
 */
public final class PgcDetailActivity extends Activity {
    private static final String EXTRA_SEASON_ID = "season_id";
    private static final String EXTRA_EP_ID = "ep_id";
    private static final String EXTRA_TITLE = "title";

    private FrameLayout root;
    private ImageView posterView;
    private TextView titleText;
    private TextView scoreBadge;
    private TextView metaText;
    private TextView descText;
    private TextView playFirstBtn;
    private ProgressBar spinner;
    private LinearLayout epGrid;

    private PgcSeason season;
    private final List<VideoItem> playlist = new ArrayList<>();
    private boolean backDown;

    public static void open(Context c, long seasonId, long epId, String title) {
        c.startActivity(new Intent(c, PgcDetailActivity.class)
                .putExtra(EXTRA_SEASON_ID, seasonId)
                .putExtra(EXTRA_EP_ID, epId)
                .putExtra(EXTRA_TITLE, title == null ? "" : title));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Theme.applyWindow(this);
        long sid = getIntent().getLongExtra(EXTRA_SEASON_ID, 0L);
        long epid = getIntent().getLongExtra(EXTRA_EP_ID, 0L);
        String initTitle = getIntent().getStringExtra(EXTRA_TITLE);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        FocusScrollView scroll = new FocusScrollView(this);
        LinearLayout col = Ui.column(this);
        Ui.padding(col, 48, 32, 48, 44);
        scroll.addView(col, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        // 顶部海报 + 元信息横栏
        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.TOP);

        int pw = Ui.dp(this, 152), ph = Ui.dp(this, 204);
        RoundFrame posterBox = new RoundFrame(this, 14);
        posterBox.setBackgroundColor(Ui.SKELETON);
        posterView = new ImageView(this);
        posterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterBox.addView(posterView, new FrameLayout.LayoutParams(-1, -1));
        top.addView(posterBox, Ui.margin(pw, ph, 0, 0, Ui.dp(this, 28), 0));

        LinearLayout info = Ui.column(this);
        LinearLayout titleRow = Ui.row(this);
        titleText = Ui.bold(this, initTitle == null || initTitle.isEmpty() ? "加载剧集中…" : initTitle, 24f, Ui.TEXT);
        titleRow.addView(titleText, Ui.lp(0, -2, 1f));
        scoreBadge = Ui.bold(this, "", 16f, Ui.GOLD);
        scoreBadge.setVisibility(View.GONE);
        titleRow.addView(scoreBadge, Ui.margin(-2, -2, Ui.dp(this, 14), 0, 0, 0));
        info.addView(titleRow);

        metaText = Ui.text(this, "", 13.5f, Ui.ACCENT_TEXT, true);
        info.addView(metaText, Ui.margin(-1, -2, 0, Ui.dp(this, 8), 0, Ui.dp(this, 10)));

        descText = Ui.ellipsis(this, "", 13.5f, Ui.TEXT_2, 4);
        info.addView(descText, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 18)));

        LinearLayout actions = Ui.row(this);
        playFirstBtn = Ui.action(this, "立即播放第 1 话", IconView.PLAY, true);
        playFirstBtn.setOnClickListener(v -> {
            if (!playlist.isEmpty()) VideoPlayerActivity.openPlaylist(this, playlist, 0);
        });
        actions.addView(playFirstBtn, Ui.lp(-2, Ui.dp(this, 44)));

        TextView backBtn = Ui.action(this, "返回", IconView.BACK, false);
        backBtn.setOnClickListener(v -> finish());
        actions.addView(backBtn, Ui.margin(-2, Ui.dp(this, 44), Ui.dp(this, 12), 0, 0, 0));
        info.addView(actions);

        top.addView(info, Ui.lp(0, -2, 1f));
        col.addView(top, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 26)));

        col.addView(Ui.bold(this, "正片选集", 18f, Ui.TEXT), Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 12)));

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        col.addView(spinner, Ui.lp(Ui.dp(this, 30), Ui.dp(this, 30)));

        epGrid = Ui.column(this);
        col.addView(epGrid, Ui.lp(-1, -2));

        setContentView(root);
        loadSeason(sid, epid);
    }

    private void loadSeason(final long sid, final long epid) {
        Async.run(() -> App.get().api().pgcSeasonDetail(sid, epid), (s, err) -> {
            if (isFinishing() || isDestroyed()) return;
            spinner.setVisibility(View.GONE);
            if (s == null) {
                Ui.notice(root, err != null ? err.getMessage() : "番剧详情加载失败");
                return;
            }
            season = s;
            titleText.setText(s.title);
            Images.load(s.fixCover(), posterView, Ui.dp(this, 160), 0);
            if (!s.score.isEmpty() && !"0.0".equals(s.score)) {
                scoreBadge.setText(s.score + " 分");
                scoreBadge.setVisibility(View.VISIBLE);
            }
            String meta = (s.indexShow.isEmpty() ? "" : s.indexShow)
                    + (s.styles.isEmpty() ? "" : ("  ·  " + s.styles))
                    + (s.views > 0 ? ("  ·  " + VideoItem.formatCount(s.views) + "播放") : "");
            metaText.setText(meta);
            descText.setText(s.evaluate);

            playlist.clear();
            int startEpIdx = 0;
            for (int i = 0; i < s.episodes.size(); i++) {
                PgcSeason.Episode ep = s.episodes.get(i);
                if (epid > 0 && ep.epId == epid) startEpIdx = i;
                VideoItem v = new VideoItem();
                v.isPgc = true;
                v.seasonId = s.seasonId;
                v.epId = ep.epId;
                v.aid = ep.aid;
                v.cid = ep.cid;
                v.bvid = ep.bvid;
                v.title = s.title + " · " + ep.displayTitle();
                v.cover = ep.cover.isEmpty() ? s.fixCover() : ep.cover;
                v.durationSec = ep.durationSec;
                v.authorName = s.title;
                v.badge = ep.badge;
                playlist.add(v);
            }
            if (!s.episodes.isEmpty()) {
                final int targetIdx = startEpIdx;
                playFirstBtn.setText("立即播放 " + s.episodes.get(targetIdx).shortLabel());
                playFirstBtn.setOnClickListener(v -> VideoPlayerActivity.openPlaylist(this, playlist, targetIdx));
            }
            buildEpisodeButtons(s.episodes);
            Ui.forceFocus(playFirstBtn);
        });
    }

    private void buildEpisodeButtons(List<PgcSeason.Episode> eps) {
        epGrid.removeAllViews();
        if (eps.isEmpty()) {
            epGrid.addView(Ui.text(this, "暂无可播放正片选集", 14f, Ui.TEXT_3, false));
            return;
        }
        int cols = 4;
        LinearLayout row = null;
        for (int i = 0; i < eps.size(); i++) {
            if (i % cols == 0) {
                row = Ui.row(this);
                epGrid.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 10)));
            }
            final int idx = i;
            PgcSeason.Episode ep = eps.get(i);
            String label = ep.displayTitle() + (ep.badge.isEmpty() ? "" : (" [" + ep.badge + "]"));
            TextView btn = Ui.action(this, label, -1, false);
            btn.setOnClickListener(v -> VideoPlayerActivity.openPlaylist(this, playlist, idx));
            LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(this, 44), 1f);
            if (i % cols > 0) lp.leftMargin = Ui.dp(this, 10);
            row.addView(btn, lp);
        }
        int rem = eps.size() % cols;
        if (rem != 0 && row != null) {
            for (int k = rem; k < cols; k++) {
                View filler = new View(this);
                LinearLayout.LayoutParams lp = Ui.lp(0, 1, 1f);
                lp.leftMargin = Ui.dp(this, 10);
                row.addView(filler, lp);
            }
        }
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

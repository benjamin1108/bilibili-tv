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
import tv.bilibili.lite.ui.widget.RoundFrame;
import tv.bilibili.lite.util.Async;
import tv.bilibili.lite.util.Images;
import tv.bilibili.lite.util.PlaybackMemory;
import tv.bilibili.lite.util.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * 零滚动双栏番剧影视详情页：
 * - 左栏：剧集竖版封面 + 评分/简介 + 智能续播主按钮（自动定位上次观看到第几话及分秒进度）；
 * - 右栏：分段选集标签（1-16 / 17-32 / ...）+ 一屏 4×4 剧集网格，百集长番也无需长距离滚动。
 */
public final class PgcDetailActivity extends Activity {
    private static final String EXTRA_SEASON_ID = "season_id";
    private static final String EXTRA_EP_ID = "ep_id";
    private static final String EXTRA_TITLE = "title";
    private static final int PAGE_SIZE = 16;

    private FrameLayout root;
    private ImageView posterView;
    private TextView titleText;
    private TextView scoreBadge;
    private TextView metaText;
    private TextView descText;
    private TextView playPrimaryBtn;
    private ProgressBar spinner;
    private LinearLayout rangeTabRow;
    private LinearLayout epPageGrid;

    private PgcSeason season;
    private final List<VideoItem> playlist = new ArrayList<>();
    private long requestedEpId;
    private int activeEpIndex = 0;
    private int activeRangePage = 0;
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
        requestedEpId = getIntent().getLongExtra(EXTRA_EP_ID, 0L);
        String initTitle = getIntent().getStringExtra(EXTRA_TITLE);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        LinearLayout split = Ui.row(this);
        split.setGravity(Gravity.TOP);
        Ui.padding(split, 40, 24, 40, 24);
        root.addView(split, new FrameLayout.LayoutParams(-1, -1));

        // 左栏：海报 + 剧集档案 + 续播动作
        LinearLayout leftCard = Ui.column(this);
        leftCard.setBackground(Ui.roundStroke(this, Ui.SURFACE, 18, Ui.SEPARATOR, 1f));
        Ui.padding(leftCard, 20, 20, 20, 20);
        split.addView(leftCard, Ui.margin(Ui.dp(this, 316), -1, 0, 0, Ui.dp(this, 24), 0));

        LinearLayout posterMeta = Ui.row(this);
        posterMeta.setGravity(Gravity.TOP);
        int pw = Ui.dp(this, 108), ph = Ui.dp(this, 144);
        RoundFrame posterBox = new RoundFrame(this, 11);
        posterBox.setBackgroundColor(Ui.SKELETON);
        posterView = new ImageView(this);
        posterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterBox.addView(posterView, new FrameLayout.LayoutParams(-1, -1));
        posterMeta.addView(posterBox, Ui.margin(pw, ph, 0, 0, Ui.dp(this, 14), 0));

        LinearLayout headInfo = Ui.column(this);
        titleText = Ui.ellipsis(this, initTitle == null || initTitle.isEmpty() ? "加载中…" : initTitle, 18.5f, Ui.TEXT, 2);
        titleText.getPaint().setFakeBoldText(true);
        headInfo.addView(titleText);

        scoreBadge = Ui.bold(this, "", 14.5f, Ui.GOLD);
        scoreBadge.setVisibility(View.GONE);
        headInfo.addView(scoreBadge, Ui.margin(-2, -2, 0, Ui.dp(this, 6), 0, 0));

        metaText = Ui.ellipsis(this, "", 12f, Ui.ACCENT_TEXT, 3);
        headInfo.addView(metaText, Ui.margin(-1, -2, 0, Ui.dp(this, 6), 0, 0));
        posterMeta.addView(headInfo, Ui.lp(0, -2, 1f));
        leftCard.addView(posterMeta);

        descText = Ui.ellipsis(this, "", 12.5f, Ui.TEXT_2, 6);
        leftCard.addView(descText, Ui.lp(-1, 0, 1f));
        ((LinearLayout.LayoutParams) descText.getLayoutParams()).topMargin = Ui.dp(this, 14);
        ((LinearLayout.LayoutParams) descText.getLayoutParams()).bottomMargin = Ui.dp(this, 14);

        playPrimaryBtn = Ui.action(this, "立即播放", IconView.PLAY, true);
        playPrimaryBtn.setMinHeight(Ui.dp(this, 42));
        playPrimaryBtn.setGravity(Gravity.CENTER);
        playPrimaryBtn.setOnClickListener(v -> {
            if (!playlist.isEmpty()) VideoPlayerActivity.openPlaylist(this, playlist, activeEpIndex);
        });
        leftCard.addView(playPrimaryBtn, Ui.margin(-1, Ui.dp(this, 42), 0, 0, 0, Ui.dp(this, 8)));

        TextView backBtn = Ui.action(this, "返回上一页", IconView.BACK, false);
        backBtn.setMinHeight(Ui.dp(this, 38));
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setOnClickListener(v -> finish());
        leftCard.addView(backBtn, Ui.lp(-1, Ui.dp(this, 38)));

        // 右栏：分段选集工作台（零长滚动）
        LinearLayout rightCol = Ui.column(this);
        split.addView(rightCol, Ui.lp(0, -1, 1f));

        LinearLayout rightHead = Ui.row(this);
        rightHead.addView(Ui.bold(this, "正片选集", 17.5f, Ui.TEXT), Ui.lp(0, -2, 1f));
        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.PRIMARY));
        rightHead.addView(spinner, Ui.lp(Ui.dp(this, 22), Ui.dp(this, 22)));
        rightCol.addView(rightHead, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 12)));

        rangeTabRow = Ui.row(this);
        rangeTabRow.setVisibility(View.GONE);
        rightCol.addView(rangeTabRow, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 12)));

        epPageGrid = Ui.column(this);
        rightCol.addView(epPageGrid, Ui.lp(-1, 0, 1f));

        setContentView(root);
        loadSeason(sid, requestedEpId);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (season != null && !season.episodes.isEmpty()) {
            syncRememberedEpisode();
            renderRangeTabs();
            renderEpisodePage();
        }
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
            Images.load(s.fixCover(), posterView, Ui.dp(this, 140), 0);
            if (!s.score.isEmpty() && !"0.0".equals(s.score)) {
                scoreBadge.setText(s.score + " 分");
                scoreBadge.setVisibility(View.VISIBLE);
            }
            String meta = (s.indexShow.isEmpty() ? "" : s.indexShow)
                    + (s.styles.isEmpty() ? "" : ("\n" + s.styles))
                    + (s.views > 0 ? ("\n" + VideoItem.formatCount(s.views) + "播放") : "");
            metaText.setText(meta);
            descText.setText(s.evaluate);

            playlist.clear();
            for (int i = 0; i < s.episodes.size(); i++) {
                PgcSeason.Episode ep = s.episodes.get(i);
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

            syncRememberedEpisode();
            renderRangeTabs();
            renderEpisodePage();
            Ui.forceFocus(playPrimaryBtn);
        });
    }

    private void syncRememberedEpisode() {
        if (season == null || season.episodes.isEmpty()) return;
        int foundIdx = -1;
        PlaybackMemory.Record rec = PlaybackMemory.findSeason(season.seasonId);
        if (rec != null && rec.epId > 0) {
            for (int i = 0; i < season.episodes.size(); i++) {
                if (season.episodes.get(i).epId == rec.epId) {
                    foundIdx = i;
                    break;
                }
            }
        }
        if (foundIdx < 0 && requestedEpId > 0) {
            for (int i = 0; i < season.episodes.size(); i++) {
                if (season.episodes.get(i).epId == requestedEpId) {
                    foundIdx = i;
                    break;
                }
            }
        }
        activeEpIndex = Math.max(0, foundIdx);
        activeRangePage = activeEpIndex / PAGE_SIZE;

        PgcSeason.Episode targetEp = season.episodes.get(activeEpIndex);
        if (rec != null && rec.epId == targetEp.epId && rec.positionMs >= 1000L && !rec.finished) {
            playPrimaryBtn.setText("续播 " + targetEp.shortLabel() + " (" + VideoItem.formatSeconds(rec.positionMs / 1000L) + ")");
        } else if (rec != null && rec.epId == targetEp.epId && rec.finished && activeEpIndex + 1 < season.episodes.size()) {
            activeEpIndex++;
            activeRangePage = activeEpIndex / PAGE_SIZE;
            playPrimaryBtn.setText("连播 " + season.episodes.get(activeEpIndex).shortLabel());
        } else {
            playPrimaryBtn.setText("立即播放 " + targetEp.shortLabel());
        }
    }

    private void renderRangeTabs() {
        rangeTabRow.removeAllViews();
        if (season == null || season.episodes.size() <= PAGE_SIZE) {
            rangeTabRow.setVisibility(View.GONE);
            return;
        }
        rangeTabRow.setVisibility(View.VISIBLE);
        int total = season.episodes.size();
        int pageCount = (total + PAGE_SIZE - 1) / PAGE_SIZE;
        int maxTabs = Math.min(8, pageCount);
        for (int p = 0; p < maxTabs; p++) {
            final int pageIdx = p;
            int from = p * PAGE_SIZE + 1;
            int to = Math.min(total, (p + 1) * PAGE_SIZE);
            TextView tab = Ui.action(this, from + "-" + to, -1, p == activeRangePage);
            tab.setMinHeight(Ui.dp(this, 34));
            tab.setTextSize(12.5f);
            Ui.padding(tab, 13, 0, 13, 0);
            tab.setOnClickListener(v -> {
                activeRangePage = pageIdx;
                renderRangeTabs();
                renderEpisodePage();
            });
            rangeTabRow.addView(tab, Ui.margin(-2, Ui.dp(this, 34), p == 0 ? 0 : Ui.dp(this, 7), 0, 0, 0));
        }
    }

    private void renderEpisodePage() {
        epPageGrid.removeAllViews();
        if (season == null || season.episodes.isEmpty()) {
            epPageGrid.addView(Ui.text(this, "暂无可播放正片选集", 14f, Ui.TEXT_3, false));
            return;
        }
        int total = season.episodes.size();
        int start = activeRangePage * PAGE_SIZE;
        int end = Math.min(total, start + PAGE_SIZE);
        int cols = 4;
        LinearLayout row = null;
        for (int i = start; i < end; i++) {
            int local = i - start;
            if (local % cols == 0) {
                row = Ui.row(this);
                epPageGrid.addView(row, Ui.margin(-1, -2, 0, local == 0 ? 0 : Ui.dp(this, 10), 0, 0));
            }
            final int epIdx = i;
            PgcSeason.Episode ep = season.episodes.get(i);
            boolean isCurrent = (i == activeEpIndex);
            String label = ep.displayTitle() + (ep.badge.isEmpty() ? "" : (" [" + ep.badge + "]"));
            TextView btn = Ui.action(this, label, -1, isCurrent);
            btn.setMinHeight(Ui.dp(this, 48));
            btn.setTextSize(13f);
            Ui.padding(btn, 12, 0, 12, 0);
            btn.setOnClickListener(v -> VideoPlayerActivity.openPlaylist(this, playlist, epIdx));
            LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(this, 48), 1f);
            if (local % cols > 0) lp.leftMargin = Ui.dp(this, 10);
            row.addView(btn, lp);
        }
        int rem = (end - start) % cols;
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

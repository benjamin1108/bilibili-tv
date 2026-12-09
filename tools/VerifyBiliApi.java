import tv.bilibili.lite.model.DanmakuElem;
import tv.bilibili.lite.model.LiveRoom;
import tv.bilibili.lite.model.PgcSeason;
import tv.bilibili.lite.model.PlayStream;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.BiliApi;

import java.util.Collections;
import java.util.List;

/**
 * 真实线上接口与双源弹幕引擎端到端冒烟验证工具（编译产物直接联调 B 站生产环境接口）。
 */
public final class VerifyBiliApi {
    public static void main(String[] args) throws Exception {
        BiliApi api = new BiliApi(null);

        System.out.println("[1/7] Bootstrapping WBI mixin key & buvid3/buvid4...");
        String mixin = api.wbi().ensureMixinKey();
        if (mixin == null || mixin.length() != 32) {
            throw new IllegalStateException("WBI mixin key invalid: " + mixin);
        }
        System.out.println("  OK mixinKey=" + mixin.substring(0, 8) + "... buvid3=" + api.cookies().has("buvid3"));

        System.out.println("[2/7] Testing Home Personalized Recommend Feed (WBI)...");
        List<VideoItem> rcmd = api.recommendFeed(1, Collections.emptySet());
        if (rcmd.isEmpty()) throw new IllegalStateException("Recommend feed empty!");
        VideoItem sample = rcmd.get(0);
        System.out.println("  OK rcmd count=" + rcmd.size() + " sample=" + sample.bvid + " | " + sample.title);

        System.out.println("[3/7] Testing Popular & Top 100 Ranking...");
        List<VideoItem> pop = api.popularFeed(1);
        List<VideoItem> rank = api.rankingFeed(0);
        if (pop.isEmpty() || rank.isEmpty()) throw new IllegalStateException("Popular/Ranking empty!");
        System.out.println("  OK popular=" + pop.size() + " ranking=" + rank.size());

        System.out.println("[4/7] Testing Video Detail + DASH PlayStream Selection...");
        VideoItem detail = api.videoDetail(sample.bvid, sample.aid);
        PlayStream stream = api.resolvePlayStream(detail, detail.cid, 80);
        List<PlayStream.ResolvedPair> pairs = stream.buildCandidates(80, false);
        if (pairs.isEmpty()) throw new IllegalStateException("No playable stream candidates!");
        PlayStream.ResolvedPair p0 = pairs.get(0);
        System.out.println("  OK cid=" + detail.cid + " dashVideos=" + stream.dashVideos.size()
                + " dashAudios=" + stream.dashAudios.size()
                + " picked=" + p0.qualityLabel + " dash=" + p0.dash);

        System.out.println("[5/7] Testing Dual-Source Danmaku Engine (Protobuf seg.so + Raw-Deflate XML list.so)...");
        // Pick top-ranked video which reliably has rich danmaku
        VideoItem hotVideo = api.videoDetail(rank.get(0).bvid, rank.get(0).aid);
        List<DanmakuElem> pbDm = api.danmaku().fetchProtobufSegment(hotVideo.aid, hotVideo.cid, 1);
        List<DanmakuElem> xmlDm = api.danmaku().fetchXmlAll(hotVideo.cid);
        System.out.println("  OK hotVideo=" + hotVideo.bvid + " (" + hotVideo.title + ")"
                + " -> Protobuf seg#1=" + pbDm.size() + " items, XML fallback=" + xmlDm.size() + " items");
        if (pbDm.isEmpty() && xmlDm.isEmpty()) {
            throw new IllegalStateException("Both danmaku engines returned 0 items on Top-1 ranked video!");
        }

        System.out.println("[6/7] Testing Bangumi PGC Season Index & Detail + Live Rooms & PlayInfo...");
        List<PgcSeason> bgm = api.pgcIndex(1, 1);
        PgcSeason sDetail = api.pgcSeasonDetail(bgm.get(0).seasonId, 0);
        List<LiveRoom> lives = api.liveRooms(0, 1);
        LiveRoom livePlay = api.resolveLivePlayInfo(lives.get(0), 10000);
        System.out.println("  OK bangumi=" + bgm.size() + " firstSeasonEps=" + sDetail.episodes.size()
                + " liveRooms=" + lives.size() + " liveStreamLines=" + livePlay.lines.size());

        System.out.println("[7/7] Testing WBI Full-Site Search & QR Code Generation...");
        List<VideoItem> srch = api.searchVideos("4K", 1);
        BiliApi.QrSession qr = api.generateQr();
        if (srch.isEmpty() || qr.url.isEmpty()) throw new IllegalStateException("Search or QR failed!");
        System.out.println("  OK search('4K')=" + srch.size() + " qrKey=" + qr.qrcodeKey.substring(0, 8) + "...");

        System.out.println("ALL 7 END-TO-END BILIBILI TV VERIFICATION CHECKS PASSED!");
    }
}

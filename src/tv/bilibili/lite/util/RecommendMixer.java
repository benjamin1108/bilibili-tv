package tv.bilibili.lite.util;

import tv.bilibili.lite.App;
import tv.bilibili.lite.model.VideoItem;
import tv.bilibili.lite.net.BiliApi;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 无限滚动「智能破圈混合推荐引擎」：
 * 1. 持续拉取 B 站个性化兴趣流（ps=30 大批次，永不断流）；
 * 2. 实时统计用户观看历史与算法推荐流中的高频领域，识别用户「平时不怎么看的低频分区」；
 * 3. 按用户可调比例（0% ~ 65%，默认 25%）均匀穿插「全站热门 / 每周必看」与「少看分区高赞内容」；
 * 4. 严格四维去重（bvid + aid + UP主标题指纹 + 本地观看历史），确保插入的热门/跨区内容与算法推荐流 0 重复。
 */
public final class RecommendMixer {
    private static final RecommendMixer INSTANCE = new RecommendMixer();
    private static final int TARGET_BATCH_SIZE = 24;
    private static final int MAX_EMITTED_MEMORY = 2400;

    public static final int[] ALL_REGIONS = {
            1,   // 动画
            4,   // 游戏
            36,  // 知识
            188, // 科技
            181, // 影视
            3,   // 音乐
            211, // 美食
            119, // 鬼畜
            160, // 生活
            234, // 运动
            217, // 动物圈
            223  // 汽车
    };

    public static RecommendMixer shared() {
        return INSTANCE;
    }

    public static String regionName(int rid) {
        switch (rid) {
            case 1:   return "动画";
            case 4:   return "游戏";
            case 36:  return "知识";
            case 188: return "科技";
            case 181: return "影视";
            case 3:   return "音乐";
            case 211: return "美食";
            case 119: return "鬼畜";
            case 160: return "生活";
            case 234: return "运动";
            case 217: return "动物圈";
            case 223: return "汽车";
            case 129: return "舞蹈";
            default:  return "探索";
        }
    }

    private final Object lock = new Object();
    private final List<VideoItem> liveStream = new ArrayList<>();
    private final LinkedHashSet<String> emittedKeys = new LinkedHashSet<>();
    private final Deque<VideoItem> hotBuffer = new ArrayDeque<>();
    private final Deque<VideoItem> unfamiliarBuffer = new ArrayDeque<>();
    private final Map<Integer, Integer> rcmdSaturation = new HashMap<>();
    private final Map<Integer, Integer> injectedCounts = new HashMap<>();
    private final Map<Integer, Integer> regionPages = new HashMap<>();

    private int boundSessionVersion = -1;
    private int popularPage = 1;
    private int weeklyPage = 1;
    private boolean preciousLoaded = false;
    private int hotSourceCursor = 0;
    private int unfamiliarPickSalt = 0;

    private RecommendMixer() {}

    /** 获取当前会话内已累积的完整推荐流快照（供播放页刷流后返回首页无缝同步）。 */
    public List<VideoItem> snapshotStream() {
        synchronized (lock) {
            return new ArrayList<>(liveStream);
        }
    }

    public int streamSize() {
        synchronized (lock) {
            return liveStream.size();
        }
    }

    /** 当用户调整破圈探索比例时清空待混入缓冲池，使下一批或刷新立即生效。 */
    public void onRatioChanged() {
        synchronized (lock) {
            hotBuffer.clear();
            unfamiliarBuffer.clear();
        }
    }

    /** 记录用户真实观看的视频，沉淀个人高频兴趣画像。 */
    public static void recordUserWatched(VideoItem v) {
        if (v == null) return;
        int mainRid = classifyMainRegion(v);
        if (mainRid > 0) {
            App.get().store().recordRegionInterest(mainRid, 2);
        }
    }

    /** 首页初始化或点击「换一换」：清空当前展示列表，但保留近期已曝光去重池，避免换一换又刷到刚看过的视频。 */
    public List<VideoItem> resetAndFetchBatch() throws Exception {
        synchronized (lock) {
            int curSession = App.get().api().sessionVersion();
            if (curSession != boundSessionVersion) {
                boundSessionVersion = curSession;
                emittedKeys.clear();
                rcmdSaturation.clear();
                injectedCounts.clear();
                regionPages.clear();
                popularPage = 1;
                weeklyPage = 1;
                preciousLoaded = false;
            }
            liveStream.clear();
            hotBuffer.clear();
            unfamiliarBuffer.clear();
        }
        return fetchNextBatch();
    }

    /** 无限续流：生成下一批（约 24~28 条）零重复的「个人兴趣 + 热门 + 少看分区」混合流。 */
    public List<VideoItem> fetchNextBatch() throws Exception {
        BiliApi api = App.get().api();
        Store store = App.get().store();
        int ratio = store.exploreRatioPercent(); // 0, 15, 25, 35, 50, 65

        Set<String> snapshotExclude;
        synchronized (lock) {
            seedHistoryExclusionsLocked(store);
            trimEmittedKeysLocked();
            snapshotExclude = new HashSet<>(emittedKeys);
        }

        int exploreTarget = ratio <= 0 ? 0 : Math.max(2, Math.round(TARGET_BATCH_SIZE * ratio / 100f));
        int interestTarget = Math.max(6, TARGET_BATCH_SIZE - exploreTarget);

        // 1. 拉取 B 站个性化兴趣推荐流（最多连拉 2 次以凑足纯净未曝光的个人兴趣基准流）
        List<VideoItem> interestItems = new ArrayList<>();
        Map<Long, Integer> batchAuthors = new HashMap<>();
        for (int attempt = 0; attempt < 2 && interestItems.size() < interestTarget; attempt++) {
            int freshIdx = store.nextFreshIdx();
            List<VideoItem> rawRcmd = api.recommendFeed(freshIdx, snapshotExclude);
            synchronized (lock) {
                for (VideoItem v : rawRcmd) {
                    if (v == null || v.canonicalId().isEmpty()) continue;
                    if (v.matchesAnyKey(emittedKeys)) continue;
                    if (!allowAuthorInBatch(v.authorMid, batchAuthors)) continue;

                    v.registerKeys(emittedKeys);
                    snapshotExclude.add(v.canonicalId());
                    if (v.aid > 0) snapshotExclude.add("av" + v.aid);

                    int guessedRid = classifyMainRegion(v);
                    if (guessedRid > 0) {
                        int prev = rcmdSaturation.containsKey(guessedRid) ? rcmdSaturation.get(guessedRid) : 0;
                        rcmdSaturation.put(guessedRid, prev + 1);
                    }
                    interestItems.add(v);
                    if (interestItems.size() >= interestTarget + 4) break;
                }
            }
        }

        // 若网络波动导致首轮去重后过少，放宽历史 seen 限制兜底拉取一次，绝不空白
        if (interestItems.isEmpty() && exploreTarget == 0) {
            List<VideoItem> fallback = api.recommendFeed(store.nextFreshIdx(), Collections.emptySet());
            synchronized (lock) {
                for (VideoItem v : fallback) {
                    if (v != null && !v.canonicalId().isEmpty() && !v.matchesAnyKey(emittedKeys)) {
                        v.registerKeys(emittedKeys);
                        interestItems.add(v);
                    }
                }
                if (interestItems.isEmpty()) interestItems.addAll(fallback);
            }
        }

        // 2. 按设定比例抽取「全站热门/必看」与「平时不怎么看的跨领域优质视频」（严格与兴趣流双向零重复）
        List<VideoItem> hotPicked = new ArrayList<>();
        List<VideoItem> unfamiliarPicked = new ArrayList<>();
        if (exploreTarget > 0) {
            int wantUnfamiliar = (exploreTarget + 1) / 2; // 优先保证一半以上是平时不怎么看的破圈分区
            int wantHot = exploreTarget - wantUnfamiliar;
            if (wantHot <= 0) wantHot = 1;

            unfamiliarPicked.addAll(pullUnfamiliarItems(api, store, wantUnfamiliar, batchAuthors));
            int remainingExplore = exploreTarget - unfamiliarPicked.size();
            if (remainingExplore > 0) {
                hotPicked.addAll(pullHotItems(api, remainingExplore, batchAuthors));
            }
            // 若热门池不足，再用另一少看分区补齐；反之亦然
            if (unfamiliarPicked.size() + hotPicked.size() < exploreTarget) {
                int shortBy = exploreTarget - (unfamiliarPicked.size() + hotPicked.size());
                unfamiliarPicked.addAll(pullUnfamiliarItems(api, store, shortBy, batchAuthors));
            }
        }

        // 3. 交替合并探索池（少看分区 <-> 全站热门 交替出现，层次丰富不单调）
        List<VideoItem> exploreMerged = new ArrayList<>(hotPicked.size() + unfamiliarPicked.size());
        int maxExp = Math.max(hotPicked.size(), unfamiliarPicked.size());
        for (int i = 0; i < maxExp; i++) {
            if (i < unfamiliarPicked.size()) exploreMerged.add(unfamiliarPicked.get(i));
            if (i < hotPicked.size()) exploreMerged.add(hotPicked.get(i));
        }

        // 4. 均匀节奏编排：前 2 条保留核心兴趣锚点，随后按精确步长均匀穿插探索内容
        List<VideoItem> finalBatch = interleaveSmoothly(interestItems, exploreMerged);
        synchronized (lock) {
            liveStream.addAll(finalBatch);
        }
        return finalBatch;
    }

    private List<VideoItem> pullHotItems(BiliApi api, int count, Map<Long, Integer> batchAuthors) {
        List<VideoItem> out = new ArrayList<>();
        for (int round = 0; round < 3 && out.size() < count; round++) {
            boolean needFetch;
            synchronized (lock) {
                while (!hotBuffer.isEmpty() && out.size() < count) {
                    VideoItem cand = hotBuffer.pollFirst();
                    if (cand == null || cand.matchesAnyKey(emittedKeys)) continue;
                    if (!allowAuthorInBatch(cand.authorMid, batchAuthors)) continue;
                    cand.registerKeys(emittedKeys);
                    out.add(cand);
                }
                needFetch = out.size() < count;
            }
            if (!needFetch) break;

            // 轮转拉取：综合热门(pn++) -> 每周必看(issue++) -> 入站必刷
            int mode;
            int pageToLoad;
            synchronized (lock) {
                mode = hotSourceCursor % 3;
                hotSourceCursor++;
                if (mode == 2 && preciousLoaded) {
                    mode = 0;
                }
                if (mode == 0) {
                    pageToLoad = popularPage++;
                    if (popularPage > 30) popularPage = 1;
                } else if (mode == 1) {
                    pageToLoad = weeklyPage++;
                    if (weeklyPage > 60) weeklyPage = 1;
                } else {
                    preciousLoaded = true;
                    pageToLoad = 1;
                }
            }

            try {
                List<VideoItem> fetched;
                String tag;
                if (mode == 0) {
                    fetched = api.popularFeed(pageToLoad);
                    tag = "全站热门";
                } else if (mode == 1) {
                    fetched = api.weeklyMustWatch(pageToLoad);
                    tag = "每周必看";
                } else {
                    fetched = new ArrayList<>(api.preciousMustWatch());
                    Collections.shuffle(fetched);
                    tag = "口碑必刷";
                }
                if (fetched == null || fetched.isEmpty()) continue;
                synchronized (lock) {
                    for (VideoItem v : fetched) {
                        if (v == null || v.canonicalId().isEmpty()) continue;
                        if (v.matchesAnyKey(emittedKeys)) continue;
                        v.badge = tag;
                        hotBuffer.addLast(v);
                    }
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    private List<VideoItem> pullUnfamiliarItems(BiliApi api, Store store, int count,
                                                Map<Long, Integer> batchAuthors) {
        List<VideoItem> out = new ArrayList<>();
        for (int round = 0; round < 3 && out.size() < count; round++) {
            boolean needFetch;
            synchronized (lock) {
                while (!unfamiliarBuffer.isEmpty() && out.size() < count) {
                    VideoItem cand = unfamiliarBuffer.pollFirst();
                    if (cand == null || cand.matchesAnyKey(emittedKeys)) continue;
                    if (!allowAuthorInBatch(cand.authorMid, batchAuthors)) continue;
                    cand.registerKeys(emittedKeys);
                    out.add(cand);
                }
                needFetch = out.size() < count;
            }
            if (!needFetch) break;

            int chosenRid;
            int regionPage;
            synchronized (lock) {
                chosenRid = chooseLeastWatchedRegionLocked(store);
                int curPg = regionPages.containsKey(chosenRid) ? regionPages.get(chosenRid) : 1;
                regionPage = curPg;
                regionPages.put(chosenRid, curPg >= 12 ? 1 : (curPg + 1));
                int inj = injectedCounts.containsKey(chosenRid) ? injectedCounts.get(chosenRid) : 0;
                injectedCounts.put(chosenRid, inj + 1);
            }

            try {
                List<VideoItem> regionItems = api.regionFeed(chosenRid, regionPage);
                if (regionItems == null || regionItems.isEmpty()) continue;
                String badge = "破圈 · " + regionName(chosenRid);
                // 从该少看分区中交替抽样并压入缓冲池，保证每次插入的跨区内容来自多个不同少看领域！
                synchronized (lock) {
                    int pushed = 0;
                    for (VideoItem v : regionItems) {
                        if (v == null || v.canonicalId().isEmpty()) continue;
                        if (v.matchesAnyKey(emittedKeys)) continue;
                        v.badge = badge;
                        unfamiliarBuffer.addLast(v);
                        if (++pushed >= 4) break; // 每次只取该分区前 4 条精选，下一轮自动切到另一个少看分区！
                    }
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    /**
     * 核心破圈分区决策：综合「用户历史观看频次 × 3 + 当前 B 站算法流浓度 × 2 + 本次已注入次数 × 4」，
     * 精准挑出用户平时最不怎么看、且算法推荐流里最稀缺的内容分区！
     */
    private int chooseLeastWatchedRegionLocked(Store store) {
        final Map<Integer, Integer> userHist = store.regionInterestCounts();
        List<Integer> candidates = new ArrayList<>(ALL_REGIONS.length);
        for (int r : ALL_REGIONS) candidates.add(r);

        Collections.sort(candidates, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Integer.compare(score(a), score(b));
            }

            private int score(int rid) {
                int w = userHist.containsKey(rid) ? userHist.get(rid) : 0;
                int s = rcmdSaturation.containsKey(rid) ? rcmdSaturation.get(rid) : 0;
                int inj = injectedCounts.containsKey(rid) ? injectedCounts.get(rid) : 0;
                return w * 3 + s * 2 + inj * 4;
            }
        });

        // 在最低频的前 3 个冷门/少看分区中轮转，确保跨领域内容既有针对性又丰富多变
        int pool = Math.min(3, candidates.size());
        int pick = candidates.get((unfamiliarPickSalt++) % pool);
        return pick;
    }

    private static List<VideoItem> interleaveSmoothly(List<VideoItem> interest, List<VideoItem> explore) {
        if (explore.isEmpty()) return new ArrayList<>(interest);
        if (interest.isEmpty()) return new ArrayList<>(explore);

        List<VideoItem> out = new ArrayList<>(interest.size() + explore.size());
        int iIdx = 0;
        int eIdx = 0;

        // 前 2 个位置优先放个人兴趣内容，建立熟悉感
        int anchor = Math.min(2, interest.size());
        while (iIdx < anchor) {
            out.add(interest.get(iIdx++));
        }

        int remI = interest.size() - iIdx;
        int remE = explore.size() - eIdx;
        if (remE <= 0) {
            while (iIdx < interest.size()) out.add(interest.get(iIdx++));
            return out;
        }

        // Bresenham 均匀混流步进：无论是 15%、25%、35% 还是 50%，都能等距穿插不扎堆
        double ratioStep = (double) remI / (double) remE;
        double acc = 0.0;
        while (eIdx < explore.size() || iIdx < interest.size()) {
            if (eIdx < explore.size()) {
                out.add(explore.get(eIdx++));
            }
            acc += ratioStep;
            int takeInterest = (int) Math.round(acc);
            acc -= takeInterest;
            if (takeInterest <= 0 && iIdx < interest.size() && eIdx < explore.size()) {
                takeInterest = 1;
            }
            for (int k = 0; k < takeInterest && iIdx < interest.size(); k++) {
                out.add(interest.get(iIdx++));
            }
            if (eIdx >= explore.size()) {
                while (iIdx < interest.size()) out.add(interest.get(iIdx++));
            }
        }
        return out;
    }

    private static boolean allowAuthorInBatch(long mid, Map<Long, Integer> batchAuthors) {
        if (mid <= 0) return true;
        int c = batchAuthors.containsKey(mid) ? batchAuthors.get(mid) : 0;
        if (c >= 2) return false;
        batchAuthors.put(mid, c + 1);
        return true;
    }

    private void seedHistoryExclusionsLocked(Store store) {
        for (VideoItem h : store.localHistory()) {
            if (h != null) {
                h.registerKeys(emittedKeys);
                int rid = classifyMainRegion(h);
                if (rid > 0 && !rcmdSaturation.containsKey(rid)) {
                    rcmdSaturation.put(rid, 1);
                }
            }
        }
        Set<String> seen = store.seenFeedIds();
        if (!seen.isEmpty()) {
            int skip = Math.max(0, seen.size() - 320);
            int idx = 0;
            for (String id : seen) {
                if (idx++ >= skip) emittedKeys.add(id);
            }
        }
    }

    private void trimEmittedKeysLocked() {
        while (emittedKeys.size() > MAX_EMITTED_MEMORY) {
            String oldest = emittedKeys.iterator().next();
            emittedKeys.remove(oldest);
        }
    }

    /** 将二级 tid 或标题/分区名精准归类到 12 大一级内容领域，供兴趣画像分析。 */
    public static int classifyMainRegion(VideoItem v) {
        if (v == null) return 0;
        int t = v.tid;
        if (t > 0) {
            switch (t) {
                case 1: case 24: case 25: case 47: case 210: case 86: case 253: case 27:
                    return 1; // 动画
                case 4: case 17: case 171: case 172: case 65: case 173: case 121: case 136: case 19:
                    return 4; // 游戏
                case 36: case 201: case 124: case 228: case 207: case 208: case 209: case 229:
                    return 36; // 知识
                case 188: case 95: case 230: case 231: case 232: case 233:
                    return 188; // 科技
                case 181: case 182: case 183: case 85: case 184: case 256:
                    return 181; // 影视
                case 3: case 28: case 31: case 30: case 194: case 59: case 193: case 29: case 130: case 243: case 244:
                    return 3; // 音乐
                case 211: case 76: case 212: case 213: case 214: case 215:
                    return 211; // 美食
                case 119: case 22: case 26: case 126: case 216: case 127:
                    return 119; // 鬼畜
                case 160: case 138: case 21: case 161: case 162: case 239: case 250: case 251: case 254:
                    return 160; // 生活
                case 234: case 235: case 164: case 236: case 237: case 238: case 249:
                    return 234; // 运动
                case 217: case 75: case 218: case 219: case 220: case 221: case 222:
                    return 217; // 动物圈
                case 223: case 258: case 227: case 245: case 246: case 247: case 248: case 176:
                    return 223; // 汽车
            }
        }
        String text = ((v.tname == null ? "" : v.tname) + " " + (v.title == null ? "" : v.title)).toLowerCase();
        if (containsAny(text, "原神", "王者", "英雄联盟", "lol", "cs2", "无畏契约", "黑神话", "游戏", "通关", "实况", "steam", "手游", "云顶", "鸣潮", "铁道", "绝区零", "mc", "我的世界")) return 4;
        if (containsAny(text, "动画", "新番", "动漫", "手书", "mad", "amv", "二创", "二次元", "番剧")) return 1;
        if (containsAny(text, "科普", "数学", "物理", "历史", "经济", "金融", "法律", "哲学", "宇宙", "医学", "真相", "社会", "地理")) return 36;
        if (containsAny(text, "手机", "数码", "芯片", "电脑", "显卡", "苹果", "华为", "小米", "ai", "大模型", "代码", "程序员", "开源", "评测")) return 188;
        if (containsAny(text, "电影", "影视", "票房", "电视剧", "解说", "导演", "大片", "高分剧")) return 181;
        if (containsAny(text, "翻唱", "纯音乐", "mv", "吉他", "钢琴", "歌单", "演唱", "演唱会", "单曲")) return 3;
        if (containsAny(text, "美食", "探店", "食谱", "做饭", "火锅", "烧烤", "吃播", "料理", "厨师")) return 211;
        if (containsAny(text, "鬼畜", "音mad", "人力")) return 119;
        if (containsAny(text, "猫咪", "小猫", "狗狗", "柴犬", "金毛", "萌宠", "动物", "野生")) return 217;
        if (containsAny(text, "汽车", "试驾", "超跑", "新能源", "买车", "赛车", "驾驶")) return 223;
        if (containsAny(text, "篮球", "足球", "nba", "世界杯", "健身", "羽毛球", "乒乓", "欧冠", "跑步")) return 234;
        return 0;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }
}

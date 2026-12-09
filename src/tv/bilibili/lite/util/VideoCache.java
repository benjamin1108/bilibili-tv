package tv.bilibili.lite.util;

import android.content.Context;

import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;

import tv.bilibili.lite.App;
import tv.bilibili.lite.net.Http;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Media3 ExoPlayer 磁盘边播边缓（SimpleCache 220MB）与 B 站防盗链请求头注入器。
 * B 站 bilivideo CDN 必须携带 Referer: https://www.bilibili.com/ 与一致的 User-Agent 否则返回 403。
 */
public final class VideoCache {
    private static final long MAX_CACHE_BYTES = 220L * 1024L * 1024L;
    private static SimpleCache cache;

    private VideoCache() {}

    public static synchronized SimpleCache get(Context context) {
        if (cache == null) {
            try {
                File dir = new File(context.getCacheDir(), "bili_media3_cache");
                if (!dir.exists()) dir.mkdirs();
                cache = new SimpleCache(
                        dir,
                        new LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
                        new StandaloneDatabaseProvider(context.getApplicationContext()));
            } catch (Throwable t) {
                Diag.w("cache", "SimpleCache init skipped: " + t.getMessage());
            }
        }
        return cache;
    }

    public static synchronized void clearCache(Context context) {
        try {
            if (cache != null) {
                cache.release();
                cache = null;
            }
            Images.deleteDir(new File(context.getCacheDir(), "bili_media3_cache"));
        } catch (Throwable ignored) {}
    }

    public static DataSource.Factory httpFactory(final String referer, final AtomicLong byteCounter) {
        Map<String, String> headers = new HashMap<>();
        String ref = (referer == null || referer.isEmpty()) ? "https://www.bilibili.com/" : referer;
        headers.put("Referer", ref);
        headers.put("Origin", ref.contains("live.bilibili.com") ? "https://live.bilibili.com" : "https://www.bilibili.com");
        try {
            App app = App.get();
            if (app != null && app.api() != null) {
                String ck = app.api().cookies().headerFor("https://www.bilibili.com/");
                if (!ck.isEmpty()) headers.put("Cookie", ck);
            }
        } catch (Throwable ignored) {}

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Http.UA)
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(15000)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(headers);

        if (byteCounter != null) {
            http.setTransferListener(new TransferListener() {
                @Override public void onTransferInitializing(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
                @Override public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
                @Override public void onBytesTransferred(DataSource source, DataSpec dataSpec, boolean isNetwork, int bytesTransferred) {
                    if (bytesTransferred > 0) byteCounter.addAndGet(bytesTransferred);
                }
                @Override public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
            });
        }
        return http;
    }

    public static DataSource.Factory cachedFactory(Context context, String referer, AtomicLong byteCounter) {
        DataSource.Factory upstream = httpFactory(referer, byteCounter);
        SimpleCache sc = get(context);
        if (sc == null) return upstream;
        return new CacheDataSource.Factory()
                .setCache(sc)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }
}

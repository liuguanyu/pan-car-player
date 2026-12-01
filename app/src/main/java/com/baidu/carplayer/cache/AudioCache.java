package com.baidu.carplayer.cache;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;

import com.baidu.carplayer.network.LogRedactor;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.function.BooleanSupplier;

/**
 * 音频文件缓存：边播边缓存 + 断网离线重播 + WiFi 下后台预取下一首。
 *
 * <p>关键点：百度下载链接每次解析都带不同的 access_token，直接用 URL 当缓存 key
 * 永远无法命中。所有 MediaItem 都显式设置 {@code customCacheKey = "audio-" + fsId}，
 * 使缓存与链接、token、域名全部解绑。
 *
 * <p>完整性判定不依赖 Media3 内部元数据：预取完成或整首播完时，把文件的 Content-Length
 * 记入 SharedPreferences；{@link #isComplete(long)} 再用 SimpleCache.isCached 校验实际字节。
 * 缓存被 LRU 淘汰一部分时会自然判为不完整并回退网络。
 */
@OptIn(markerClass = UnstableApi.class)
public final class AudioCache {
    private static final String TAG = "AudioCache";
    private static final String CACHE_DIR = "audio-cache";
    private static final String COMPLETE_PREFS = "audio_cache_complete";
    /** 车机内部存储有限，512MB 足够缓存数百首无损歌曲。 */
    static final long MAX_CACHE_BYTES = 512L * 1024 * 1024;
    /** 只用于离线占位；CacheDataSource 命中后不会真的访问这个地址。 */
    private static final String OFFLINE_URI_PREFIX = "http://cache.invalid/audio/";
    private static final int BUFFER_SIZE = 64 * 1024;

    private final SimpleCache cache;
    private final CachedBytesCheck bytesCheck;
    private final CacheDataSource.Factory dataSourceFactory;
    private final SharedPreferences completePrefs;
    private final ExecutorService executor;
    private final BooleanSupplier prefetchAllowed;
    private final Map<Long, PrefetchHandle> inFlight = new HashMap<>();
    private volatile boolean prefetchSuspended;

    /** 缓存字节是否覆盖指定区间；测试可替换，生产走 SimpleCache。 */
    interface CachedBytesCheck {
        boolean isCached(String key, long position, long length);
    }

    public AudioCache(Context context) {
        this(context, () -> false);
    }

    /** @param prefetchAllowed 后台拉取整首是否允许（例如仅 WiFi），在后台线程调用。 */
    public AudioCache(Context context, BooleanSupplier prefetchAllowed) {
        this(new SimpleCache(new File(context.getFilesDir(), CACHE_DIR),
                        new LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)),
                context.getSharedPreferences(COMPLETE_PREFS, Context.MODE_PRIVATE),
                prefetchAllowed, null);
    }

    /** 包级构造：测试可注入受控的字节判定与 SharedPreferences。 */
    AudioCache(SimpleCache cache, SharedPreferences completePrefs, BooleanSupplier prefetchAllowed,
               @Nullable CachedBytesCheck bytesCheck) {
        this.cache = cache;
        this.bytesCheck = bytesCheck != null ? bytesCheck : cache::isCached;
        dataSourceFactory = new CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(new DefaultHttpDataSource.Factory()
                        .setConnectTimeoutMs(15_000)
                        .setReadTimeoutMs(15_000)
                        .setAllowCrossProtocolRedirects(true))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
                        | CacheDataSource.FLAG_BLOCK_ON_CACHE);
        this.completePrefs = completePrefs;
        this.prefetchAllowed = prefetchAllowed;
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "audio-cache-prefetch");
            t.setDaemon(true);
            return t;
        };
        executor = Executors.newSingleThreadExecutor(factory);
    }

    /** 稳定缓存 key：与 access_token、签名参数、CDN 域名全部无关。 */
    public static String keyFor(long fsId) {
        return "audio-" + fsId;
    }

    /** 播放器的上游数据源工厂，所有网络音频自动经过缓存。 */
    public DataSource.Factory dataSourceFactory() {
        return dataSourceFactory;
    }

    /** 在线/正常播放用的媒体项。 */
    public MediaItem mediaItem(String url, long fsId) {
        return new MediaItem.Builder()
                .setUri(url)
                .setCustomCacheKey(keyFor(fsId))
                .build();
    }

    /** 离线播放用的媒体项，仅在 {@link #isComplete(long)} 为 true 时使用。 */
    public MediaItem offlineMediaItem(long fsId) {
        return new MediaItem.Builder()
                .setUri(OFFLINE_URI_PREFIX + fsId)
                .setCustomCacheKey(keyFor(fsId))
                .build();
    }

    /** 该歌曲是否有完整的本地缓存可供断网播放。 */
    public boolean isComplete(long fsId) {
        long length = completePrefs.getLong(String.valueOf(fsId), -1L);
        return length > 0L && bytesCheck.isCached(keyFor(fsId), 0L, length);
    }

    /** 整首播完或后台预取完成后登记完整长度。 */
    public void markComplete(long fsId, long contentLength) {
        if (contentLength <= 0L) {
            return;
        }
        completePrefs.edit().putLong(String.valueOf(fsId), contentLength).apply();
    }

    /** 作废指定歌曲的缓存内容与完整性记录。 */
    public void evict(long fsId) {
        cancelPrefetch(fsId);
        cache.removeResource(keyFor(fsId));
        completePrefs.edit().remove(String.valueOf(fsId)).apply();
    }

    /** 暂停/缓冲时停掉所有后台下载：切歌首缓期间把带宽全部让给当前曲目。 */
    public void suspendPrefetch() {
        prefetchSuspended = true;
        synchronized (inFlight) {
            for (PrefetchHandle handle : new java.util.ArrayList<>(inFlight.values())) {
                handle.cancel();
            }
            inFlight.clear();
        }
    }

    /** 播放稳定后重新允许后台下载。 */
    public void resumePrefetch() {
        prefetchSuspended = false;
    }

    boolean isPrefetchSuspended() {
        return prefetchSuspended;
    }

    /** 后台把整首拉进缓存；已有完整缓存或已在下载中时直接返回。 */
    public PrefetchHandle prefetch(final long fsId, final String url) {
        synchronized (inFlight) {
            if (prefetchSuspended || isComplete(fsId) || inFlight.containsKey(fsId)) {
                return () -> { };
            }
            final PrefetchTask task = new PrefetchTask(fsId, url);
            inFlight.put(fsId, task);
            executor.execute(task);
            return task;
        }
    }

    private void cancelPrefetch(long fsId) {
        synchronized (inFlight) {
            PrefetchHandle handle = inFlight.remove(fsId);
            if (handle != null) {
                handle.cancel();
            }
        }
    }

    /** 释放磁盘索引；Service 销毁时调用，下次创建会重新打开同一目录。 */
    public void release() {
        executor.shutdownNow();
        synchronized (inFlight) {
            for (PrefetchHandle handle : inFlight.values()) {
                handle.cancel();
            }
            inFlight.clear();
        }
        cache.release();
    }

    /** 可取消的后台预取句柄。 */
    public interface PrefetchHandle {
        void cancel();
    }

    private static void closeQuietly(@Nullable DataSource source) {
        if (source == null) {
            return;
        }
        try {
            source.close();
        } catch (IOException ignored) {
            // 取消/销毁路径上的关闭失败无需上报。
        }
    }

    private final class PrefetchTask implements Runnable, PrefetchHandle {
        private final long fsId;
        private final String url;
        private volatile boolean cancelled;
        @Nullable
        private volatile DataSource dataSource;

        PrefetchTask(long fsId, String url) {
            this.fsId = fsId;
            this.url = url;
        }

        @Override
        public void run() {
            if (cancelled || !prefetchAllowed.getAsBoolean()) {
                finish();
                return;
            }
            DataSource source = null;
            try {
                DataSpec spec = new DataSpec.Builder()
                        .setUri(url)
                        .setKey(keyFor(fsId))
                        .build();
                source = dataSourceFactory.createDataSource();
                dataSource = source;
                long contentLength = source.open(spec);
                byte[] buffer = new byte[BUFFER_SIZE];
                while (!cancelled && source.read(buffer, 0, buffer.length) != C.RESULT_END_OF_INPUT) {
                    // 读到底即完成；CacheDataSource 负责把字节写进 SimpleCache。
                }
                if (!cancelled && contentLength > 0L) {
                    markComplete(fsId, contentLength);
                    Log.d(TAG, "预取完成 fsId=" + fsId + "，大小=" + contentLength + "B");
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "预取失败 fsId=" + fsId + ": " + LogRedactor.redact(e.getMessage()));
            } finally {
                closeQuietly(source);
                dataSource = null;
                finish();
            }
        }

        @Override
        public void cancel() {
            cancelled = true;
            closeQuietly(dataSource);
            finish();
        }

        private void finish() {
            synchronized (inFlight) {
                if (inFlight.get(fsId) == this) {
                    inFlight.remove(fsId);
                }
            }
        }
    }
}

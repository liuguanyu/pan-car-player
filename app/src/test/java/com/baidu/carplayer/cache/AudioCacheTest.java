package com.baidu.carplayer.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.media3.common.MediaItem;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;

/**
 * 音频缓存测试：稳定缓存键、离线判定双条件、作废记录。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class AudioCacheTest {

    @Test
    public void cacheKeyDependsOnlyOnFsId() {
        assertEquals("audio-42", AudioCache.keyFor(42L));
        assertEquals(AudioCache.keyFor(42L), AudioCache.keyFor(42L));
        assertFalse(AudioCache.keyFor(42L).equals(AudioCache.keyFor(43L)));
    }

    @Test
    public void mediaItemBindsStableCacheKeyDespiteTokenInUrl() {
        AudioCache cache = cacheWith(false);
        try {
            MediaItem item = cache.mediaItem("http://cdn/a.flac?access_token=token-A", 42L);
            assertNotNull(item.localConfiguration);
            assertEquals("audio-42", item.localConfiguration.customCacheKey);
            assertEquals("http://cdn/a.flac?access_token=token-A",
                    item.localConfiguration.uri.toString());

            MediaItem offline = cache.offlineMediaItem(42L);
            assertNotNull(offline.localConfiguration);
            assertEquals("audio-42", offline.localConfiguration.customCacheKey);
        } finally {
            cache.release();
        }
    }

    @Test
    public void completenessRequiresRecordAndCachedBytes() {
        SharedPreferences prefs = freshPrefs();
        AudioCache empty = cacheWith(false, prefs);
        try {
            assertFalse(empty.isComplete(7L));
            empty.markComplete(7L, 1024L);
            assertFalse("只有长度记录、缓存字节已淘汰时不能离线播放", empty.isComplete(7L));
            empty.markComplete(8L, -1L);
            assertFalse("非法长度不应登记", empty.isComplete(8L));
        } finally {
            empty.release();
        }

        AudioCache full = cacheWith(true, prefs);
        try {
            assertTrue(full.isComplete(7L));
            full.evict(7L);
            assertFalse("作废后应回退网络", full.isComplete(7L));
        } finally {
            full.release();
        }
    }

    @Test
    public void suspendAndResumeGateBackgroundDownload() {
        AudioCache cache = cacheWith(false);
        try {
            assertFalse(cache.isPrefetchSuspended());
            cache.suspendPrefetch();
            assertTrue(cache.isPrefetchSuspended());
            cache.resumePrefetch();
            assertFalse(cache.isPrefetchSuspended());
        } finally {
            cache.release();
        }
    }

    private static SharedPreferences freshPrefs() {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(
                "test_audio_cache_" + System.nanoTime(), Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        return prefs;
    }

    private static AudioCache cacheWith(boolean cached) {
        return cacheWith(cached, freshPrefs());
    }

    /** 真实 SimpleCache 负责目录与索引，字节覆盖判定由测试参数控制。 */
    private static AudioCache cacheWith(boolean cached, SharedPreferences prefs) {
        File dir = new File(ApplicationProvider.getApplicationContext().getCacheDir(),
                "test-simple-cache-" + System.nanoTime());
        assertTrue(dir.mkdirs() || dir.isDirectory());
        SimpleCache cache = new SimpleCache(dir, new LeastRecentlyUsedCacheEvictor(1024L));
        return new AudioCache(cache, prefs, () -> false, (key, position, length) -> cached);
    }
}

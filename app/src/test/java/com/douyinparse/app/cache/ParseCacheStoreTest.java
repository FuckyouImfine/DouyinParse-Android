package com.douyinparse.app.cache;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.model.XhsWorkData;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ParseCacheStoreTest {

    private Context context;
    private ParseCacheStore store;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(ParseCacheStore.DB_NAME);
        store = new ParseCacheStore(context);
    }

    @After
    public void tearDown() {
        if (store != null) {
            store.close();
        }
        context.deleteDatabase(ParseCacheStore.DB_NAME);
    }

    @Test
    public void putFindAndAliasLookupSupportLargeChunkedPayload() {
        ParseCacheEntry entry = ParseCacheFixtures.xhsEntry("65b000000000000000000001", 1000L);
        StringBuilder large = new StringBuilder();
        for (int i = 0; i < 8000; i++) {
            large.append("详情数据-").append(i).append(';');
        }
        entry.result.xhsData.detailJson = large.toString();
        entry.result.detailJson = large.toString();
        assertTrue(entry.payloadSize == 0L);
        assertTrue(store.put(entry, Arrays.asList(
                "https://www.xiaohongshu.com/explore/65b000000000000000000001?xsec_token=abc#frag",
                "https://www.xiaohongshu.com/discovery/item/65b000000000000000000001"), 1000L));
        assertTrue(entry.payloadSize > ParseCachePolicy.PAYLOAD_CHUNK_CHARS);

        ParseCacheEntry found = store.findByKey(entry.cacheKey, 2000L);
        assertNotNull(found);
        assertEquals(entry.result.xhsData.detailJson, found.result.xhsData.detailJson);
        assertEquals("小红书作者", found.result.xhsData.authorName);
        assertEquals(2000L, found.lastAccessAt);

        ParseCacheEntry byAlias = store.findByAlias(PlatformType.XHS,
                "https://www.xiaohongshu.com/explore/65b000000000000000000001?xsec_token=abc",
                3000L);
        assertNotNull(byAlias);
        assertEquals(entry.cacheKey, byAlias.cacheKey);
        assertEquals(1, store.countEntries());
    }

    @Test
    public void staleEntryStaysReadableAndHardExpiredIsCleanedOnlyByDedicatedPurge() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry("731000000000000000001", 1000L);
        assertTrue(store.put(entry, Arrays.asList("https://www.douyin.com/video/731000000000000000001"),
                1000L));

        long afterTtl = 1000L + ParseCachePolicy.CACHE_TTL_MS + 60000L;
        ParseCacheEntry stale = store.findByKey(entry.cacheKey, afterTtl);
        assertNotNull(stale);
        assertTrue(stale.isStale(afterTtl));
        assertFalse(stale.isHardExpired(afterTtl));
        assertEquals(1, store.countEntries());

        long afterHard = 1000L + ParseCachePolicy.HARD_RETENTION_MS + 60000L;
        ParseCacheEntry second = ParseCacheFixtures.douyinVideoEntry("731000000000000000002", afterHard);
        assertTrue(store.put(second, Collections.<String>emptyList(), afterHard));
        assertEquals(1, store.clearHardExpired(afterHard));
        assertNull(store.findByKey(entry.cacheKey, afterHard));
        assertNotNull(store.findByKey(second.cacheKey, afterHard));
        assertNull(store.findByAlias(PlatformType.DOUYIN,
                "https://www.douyin.com/video/731000000000000000001", afterHard));
    }

    @Test
    public void lruEvictsLeastRecentlyUsedNotNewestWrite() {
        store.close();
        store = new ParseCacheStore(context, 3, 1024L * 1024L, 512L * 1024L,
                ParseCachePolicy.HARD_RETENTION_MS);
        for (int i = 1; i <= 3; i++) {
            ParseCacheEntry e = ParseCacheFixtures.douyinVideoEntry(
                    "73200000000000000000" + i, i * 1000L);
            assertTrue(store.put(e, Collections.<String>emptyList(), i * 1000L));
        }
        // 命中第 1 条，刷新其最近访问时间
        assertNotNull(store.findByKey("douyin:732000000000000000001", 4000L));
        ParseCacheEntry fourth = ParseCacheFixtures.douyinVideoEntry("732000000000000000004", 5000L);
        assertTrue(store.put(fourth, Collections.<String>emptyList(), 5000L));
        assertEquals(3, store.countEntries());
        assertNotNull(store.findByKey("douyin:732000000000000000001", 6000L));
        assertNull(store.findByKey("douyin:732000000000000000002", 6000L));
        assertNotNull(store.findByKey("douyin:732000000000000000003", 6000L));
        assertNotNull(store.findByKey("douyin:732000000000000000004", 6000L));
    }

    @Test
    public void totalBytesLimitAndSingleEntryLimitAreEnforced() {
        store.close();
        store = new ParseCacheStore(context, 10, 20000L, 5000L, ParseCachePolicy.HARD_RETENTION_MS);
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            detail.append("payload-").append(i).append('；');
        }
        for (int i = 1; i <= 8; i++) {
            ParseCacheEntry e = ParseCacheFixtures.xhsEntry("65c00000000000000000000" + i, i * 1000L);
            e.result.xhsData.detailJson = detail.toString();
            e.result.detailJson = detail.toString();
            boolean ok = store.put(e, Collections.<String>emptyList(), i * 1000L);
            if (e.payloadSize > 5000L) {
                assertFalse(ok);
            } else {
                assertTrue(ok);
            }
            assertTrue(store.totalPayloadBytes() <= 20000L);
        }
        assertTrue(store.countEntries() > 0 && store.countEntries() <= 10);
    }

    @Test
    public void corruptedPayloadIsRejectedAndRemoved() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry("733000000000000000001", 1000L);
        assertTrue(store.put(entry, Collections.<String>emptyList(), 1000L));
        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                context.getDatabasePath(ParseCacheStore.DB_NAME).getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        ContentValues values = new ContentValues();
        values.put("chunk_text", "{\"tampered\":true}");
        db.update("parse_cache_payload_chunks", values, "cache_key=? AND chunk_index=0",
                new String[]{entry.cacheKey});
        db.close();

        assertNull(store.findByKey(entry.cacheKey, 2000L));
        assertEquals(0, store.countEntries());
    }

    @Test
    public void replacementKeepsOldAliasAndRewritesPayloadAtomically() {
        ParseCacheEntry first = ParseCacheFixtures.xhsEntry("65d000000000000000000001", 1000L);
        first.result.xhsData.title = "旧标题";
        assertTrue(store.put(first, Arrays.asList(
                "https://www.xiaohongshu.com/explore/65d000000000000000000001"), 1000L));

        ParseCacheEntry second = ParseCacheFixtures.xhsEntry("65d000000000000000000001", 5000L);
        second.result.xhsData.title = "新标题";
        second.result.title = "新标题";
        assertTrue(store.put(second, Arrays.asList(
                "https://www.xiaohongshu.com/discovery/item/65d000000000000000000001"), 5000L));
        assertEquals(1, store.countEntries());

        ParseCacheEntry oldAlias = store.findByAlias(PlatformType.XHS,
                "https://www.xiaohongshu.com/explore/65d000000000000000000001", 6000L);
        ParseCacheEntry newAlias = store.findByAlias(PlatformType.XHS,
                "https://www.xiaohongshu.com/discovery/item/65d000000000000000000001", 6000L);
        assertNotNull(oldAlias);
        assertNotNull(newAlias);
        assertEquals("新标题", oldAlias.result.xhsData.title);
        assertEquals("新标题", newAlias.result.xhsData.title);
        assertEquals(5000L, newAlias.fetchedAt);
    }

    @Test
    public void platformIsolationAndStaleMediaMarkingPreserveFullResult() {
        ParseCacheEntry dy = ParseCacheFixtures.douyinVideoEntry("734000000000000000001", 1000L);
        ParseCacheEntry xhs = ParseCacheFixtures.xhsEntry("65e000000000000000000001", 1000L);
        String sharedAlias = "https://www.douyin.com/video/shared";
        assertTrue(store.put(dy, Arrays.asList(sharedAlias), 1000L));
        assertTrue(store.put(xhs, Arrays.asList(sharedAlias), 1000L));
        assertEquals("douyin:734000000000000000001",
                store.findByAlias(PlatformType.DOUYIN, sharedAlias, 2000L).cacheKey);
        assertEquals("xhs:65e000000000000000000001",
                store.findByAlias(PlatformType.XHS, sharedAlias, 2000L).cacheKey);

        String failedUrl = "https://v26-web.douyinvod.com/1080.mp4";
        assertTrue(store.markMediaStale(dy.cacheKey, failedUrl, 3000L));
        ParseCacheEntry marked = store.findByKey(dy.cacheKey, 4000L);
        assertNotNull(marked);
        assertTrue(marked.hasStaleMediaUrls());
        assertTrue(marked.staleMediaUrls.contains(failedUrl));
        assertEquals(2, marked.result.douyinAweme.qualities.size());
        assertEquals("抖音视频标题", marked.result.douyinAweme.desc);
        assertEquals(1000L, marked.fetchedAt);
    }

    @Test
    public void mediaExpiryIsComputedAtPutAndSoftWarnStartsAfter24Hours() {
        long now = 1700000000000L;
        ParseCacheEntry album = ParseCacheFixtures.douyinLiveAlbumEntry(
                "735000000000000000001", now, now + 3600000L);
        assertTrue(store.put(album, Collections.<String>emptyList(), now));
        ParseCacheEntry loaded = store.findByKey(album.cacheKey, now + 1000L);
        assertNotNull(loaded);
        assertEquals(now + 3600000L, loaded.mediaUrlExpiresAt);
        assertFalse(ParseCachePolicy.isMediaExplicitlyExpired(loaded, now + 1000L));
        assertTrue(ParseCachePolicy.isMediaExplicitlyExpired(loaded, now + 3600000L));
        assertTrue(loaded.result.images.get(0).liveVideoUrl != null);
        assertTrue(loaded.result.douyinAweme.album.live);

        ParseCacheEntry noExpiry = ParseCacheFixtures.douyinVideoEntry(
                "735000000000000000002", now);
        assertTrue(store.put(noExpiry, Collections.<String>emptyList(), now));
        ParseCacheEntry soft = store.findByKey(noExpiry.cacheKey,
                now + ParseCachePolicy.MEDIA_URL_SOFT_WARN_MS + 1L);
        assertNotNull(soft);
        assertEquals(0L, soft.mediaUrlExpiresAt);
        assertTrue(ParseCachePolicy.needsMediaSoftWarning(soft,
                now + ParseCachePolicy.MEDIA_URL_SOFT_WARN_MS + 1L));
    }

    @Test
    public void clearAllOnlyClearsParseCacheAndInvalidPutIsRejected() {
        ParseCacheEntry valid = ParseCacheFixtures.xhsEntry("65f000000000000000000001", 1000L);
        assertTrue(store.put(valid, Collections.<String>emptyList(), 1000L));
        ParseCacheEntry invalid = ParseCacheFixtures.xhsEntry("65f000000000000000000002", 1000L);
        ((XhsWorkData) invalid.result.xhsData).mediaResources.clear();
        invalid.result.images.clear();
        invalid.result.videos.clear();
        assertFalse(store.put(invalid, Collections.<String>emptyList(), 1000L));
        assertEquals(1, store.countEntries());
        store.clearAll();
        assertEquals(0, store.countEntries());
        assertNull(store.findByAlias(PlatformType.XHS, valid.normalizedUrl, 2000L));
    }

    @Test
    public void cancelBeforeCommitRollsBackWholeTransactionAndLeavesNoResidue() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                "7410000000000000099", 1000L);
        AtomicInteger checks = new AtomicInteger();
        boolean persisted = store.put(entry,
                Arrays.asList("https://www.douyin.com/video/7410000000000000099"),
                1000L, () -> checks.incrementAndGet() >= 4, new Object());

        assertFalse(persisted);
        assertTrue(checks.get() >= 4);
        assertEquals(0, store.countEntries());
        assertNull(store.findByKey(entry.cacheKey, 2000L));
        assertNull(store.findByAlias(PlatformType.DOUYIN,
                "https://www.douyin.com/video/7410000000000000099", 2000L));
    }

    @Test
    public void afterCommitCallbackRuntimeExceptionStillReturnsCommittedWithFailure() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                "7410000000000000100", 1000L);
        AtomicInteger callbacks = new AtomicInteger();
        ParseCacheStore.PutResult result = store.putWithResult(entry,
                Arrays.asList("https://www.douyin.com/video/7410000000000000100"),
                1000L, null, new Object(), () -> {
                    callbacks.incrementAndGet();
                    throw new RuntimeException("after-commit-boom");
                });

        assertTrue(result.isCommitted());
        assertNotNull(result.afterCommitFailure());
        assertTrue(result.afterCommitFailure() instanceof RuntimeException);
        assertEquals(1, callbacks.get());
        assertEquals(1, store.countEntries());
        assertNotNull(store.findByKey(entry.cacheKey, 2000L));

        ParseCacheEntry second = ParseCacheFixtures.douyinVideoEntry(
                "7410000000000000101", 1000L);
        boolean booleanResult = store.put(second,
                Arrays.asList("https://www.douyin.com/video/7410000000000000101"),
                1000L, null, new Object(), () -> {
                    throw new AssertionError("after-commit-error");
                });
        assertTrue(booleanResult);
        assertEquals(2, store.countEntries());
        assertNotNull(store.findByKey(second.cacheKey, 2000L));
    }
}
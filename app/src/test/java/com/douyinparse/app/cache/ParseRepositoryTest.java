package com.douyinparse.app.cache;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ParseRepositoryTest {

    private Context context;
    private ParseCacheStore store;
    private FakeEngine engine;
    private ParseRepository repository;
    private final long[] clock = {1700000000000L};
    private final List<Long> sleeps = new ArrayList<>();

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(ParseCacheStore.DB_NAME);
        store = new ParseCacheStore(context);
        engine = new FakeEngine();
        repository = newRepository(store, engine, new ParseRepository.RetryConfig(3, 1L, 8L, 5000L, 3000L));
    }

    @After
    public void tearDown() {
        if (repository != null) {
            repository.close();
        }
        context.deleteDatabase(ParseCacheStore.DB_NAME);
    }

    private ParseRepository newRepository(ParseCacheStore cacheStore, FakeEngine fake,
                                          ParseRepository.RetryConfig config) {
        return newRepository(cacheStore, fake, config, null);
    }

    private ParseRepository newRepository(ParseCacheStore cacheStore, FakeEngine fake,
                                          ParseRepository.RetryConfig config,
                                          ParseRepository.TestHooks hooks) {
        return new ParseRepository(cacheStore, fake, Runnable::run,
                millis -> sleeps.add(millis), () -> clock[0], config, hooks);
    }

    private ParseOutcome await(BlockingQueue<ParseOutcome> queue) throws InterruptedException {
        ParseOutcome outcome = queue.poll(5, TimeUnit.SECONDS);
        assertNotNull("等待解析结果超时", outcome);
        return outcome;
    }

    private ParseOutcome awaitTerminal(BlockingQueue<ParseOutcome> queue) throws InterruptedException {
        while (true) {
            ParseOutcome outcome = await(queue);
            if (outcome.type != ParseOutcome.Type.LOADING) {
                return outcome;
            }
        }
    }

    private String awaitLoadingKey(BlockingQueue<ParseOutcome> queue) throws InterruptedException {
        ParseOutcome loading = await(queue);
        assertEquals(ParseOutcome.Type.LOADING, loading.type);
        return loading.requestKey;
    }

    private void awaitParseFinished(FakeEngine targetEngine, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            if (targetEngine.parseFinished.get() >= expected) {
                return;
            }
            Thread.sleep(10L);
        }
        assertEquals(expected, targetEngine.parseFinished.get());
    }

    @Test
    public void firstParseSavesCacheAndSecondSubmitHitsLocalCacheWithoutParseRequest() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000001";
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry(route.platform == PlatformType.DOUYIN
                        ? "7410000000000000001" : "1", clock[0]).result);
        BlockingQueue<ParseOutcome> first = new LinkedBlockingQueue<>();
        repository.submit(url, first::offer);
        ParseOutcome loading = await(first);
        assertEquals(ParseOutcome.Type.LOADING, loading.type);
        ParseOutcome success = awaitTerminal(first);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(1, store.countEntries());

        BlockingQueue<ParseOutcome> second = new LinkedBlockingQueue<>();
        repository.submit(url, second::offer);
        ParseOutcome hit = awaitTerminal(second);
        assertEquals(ParseOutcome.Type.CACHE_HIT, hit.type);
        assertFalse(hit.stale);
        assertEquals(1, engine.parseCalls.get());
        assertEquals("抖音视频标题", hit.entry.result.douyinAweme.desc);
        assertEquals(2, hit.entry.result.douyinAweme.qualities.size());
    }

    @Test
    public void loadCachedIsPureLocalAndNeverResolvesShortLinksOrParses() {
        String canonical = "https://www.douyin.com/video/7410000000000000002";
        ParseCacheEntry cached = ParseCacheFixtures.douyinVideoEntry("7410000000000000002", clock[0]);
        assertTrue(store.put(cached, java.util.Arrays.asList(canonical,
                "https://www.douyin.com/note/7410000000000000002"), clock[0]));

        ParseOutcome hit = repository.loadCached(canonical);
        assertEquals(ParseOutcome.Type.CACHE_HIT, hit.type);
        assertEquals("douyin:7410000000000000002", hit.entry.cacheKey);
        assertEquals(0, engine.parseCalls.get());
        assertEquals(0, engine.redirectCalls.get());

        ParseOutcome miss = repository.loadCached("https://v.douyin.com/iMiss/");
        assertEquals(ParseOutcome.Type.LOCAL_MISS, miss.type);
        assertEquals(0, engine.parseCalls.get());
        assertEquals(0, engine.redirectCalls.get());

        ParseOutcome invalid = repository.loadCached("https://example.com/video/1");
        assertEquals(ParseOutcome.Type.ERROR, invalid.type);
        assertEquals(0, engine.parseCalls.get());
        assertEquals(0, engine.redirectCalls.get());
    }

    @Test
    public void shortLinkSubmitResolvesOnceThenUsesAliasCacheOffline() throws Exception {
        String shortUrl = "https://v.douyin.com/iAbCdEf/";
        String canonical = "https://www.douyin.com/video/7410000000000000003";
        // 走真实 PlatformRedirectResolver 3xx 路径，不再用 redirectedTo 伪造重定向结果。
        engine.redirectBehavior = route -> PlatformRedirectResolver.resolveIfNeeded(
                route, url -> new PlatformRedirectResolver.Hop(302, canonical));
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000003", clock[0]).result);

        BlockingQueue<ParseOutcome> first = new LinkedBlockingQueue<>();
        repository.submit(shortUrl, first::offer);
        ParseOutcome success = awaitTerminal(first);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(1, engine.redirectCalls.get());
        assertEquals(1, engine.parseCalls.get());
        assertEquals(canonical, engine.parsedUrls.get(0));
        assertEquals("初始短链 originalUrl 必须保留到最终路由结果",
                shortUrl, success.entry.originalUrl);
        assertEquals(canonical, success.entry.resolvedUrl);
        assertEquals(1, success.entry.redirectCount);
        assertNotNull("L2 别名表必须保存原始短链别名",
                store.findByAlias(PlatformType.DOUYIN, shortUrl, clock[0]));

        BlockingQueue<ParseOutcome> second = new LinkedBlockingQueue<>();
        repository.submit(shortUrl, second::offer);
        ParseOutcome hit = awaitTerminal(second);
        assertEquals(ParseOutcome.Type.CACHE_HIT, hit.type);
        assertEquals(1, engine.redirectCalls.get());
        assertEquals(1, engine.parseCalls.get());

        ParseOutcome offlineHit = repository.loadCached(shortUrl);
        assertEquals(ParseOutcome.Type.CACHE_HIT, offlineHit.type);
        assertEquals(1, engine.redirectCalls.get());
        assertEquals(1, engine.parseCalls.get());
    }

    @Test
    public void staleCacheIsDisplayedAndNeverAutoParsedUntilRefresh() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000004";
        ParseCacheEntry old = ParseCacheFixtures.douyinVideoEntry("7410000000000000004",
                clock[0] - ParseCachePolicy.CACHE_TTL_MS - 3600000L);
        assertTrue(store.put(old, java.util.Arrays.asList(url), old.fetchedAt));

        ParseOutcome cached = repository.loadCached(url);
        assertEquals(ParseOutcome.Type.CACHE_HIT, cached.type);
        assertTrue(cached.stale);
        assertEquals(0, engine.parseCalls.get());

        BlockingQueue<ParseOutcome> submit = new LinkedBlockingQueue<>();
        repository.submit(url, submit::offer);
        ParseOutcome submitHit = awaitTerminal(submit);
        assertEquals(ParseOutcome.Type.CACHE_HIT, submitHit.type);
        assertTrue(submitHit.stale);
        assertEquals(0, engine.parseCalls.get());

        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000004", clock[0]).result);
        BlockingQueue<ParseOutcome> refresh = new LinkedBlockingQueue<>();
        repository.refresh(cached.entry, refresh::offer);
        assertEquals(ParseOutcome.Type.LOADING, await(refresh).type);
        ParseOutcome refreshed = awaitTerminal(refresh);
        assertEquals(ParseOutcome.Type.SUCCESS, refreshed.type);
        assertTrue(refreshed.refreshed);
        assertFalse(refreshed.stale);
        assertEquals(1, engine.parseCalls.get());
        assertFalse(repository.loadCached(url).stale);
    }

    @Test
    public void expiredMediaAndHardExpiredRulesDoNotTriggerParsing() {
        String url = "https://www.douyin.com/note/7410000000000000005";
        long expiry = clock[0] + 60000L;
        ParseCacheEntry album = ParseCacheFixtures.douyinLiveAlbumEntry(
                "7410000000000000005", clock[0], expiry);
        assertTrue(store.put(album, java.util.Arrays.asList(url), clock[0]));

        ParseOutcome before = repository.loadCached(url);
        assertEquals(ParseOutcome.Type.CACHE_HIT, before.type);
        assertFalse(before.mediaWarning);

        clock[0] = expiry + 1000L;
        ParseOutcome expired = repository.loadCached(url);
        assertEquals(ParseOutcome.Type.CACHE_HIT, expired.type);
        assertTrue(expired.mediaWarning);
        assertFalse(expired.stale);
        assertNotNull(expired.entry.result.images.get(0).liveVideoUrl);
        assertEquals(0, engine.parseCalls.get());

        clock[0] = album.fetchedAt + ParseCachePolicy.HARD_RETENTION_MS + 1000L;
        ParseOutcome hard = repository.loadCached(url);
        assertEquals(ParseOutcome.Type.LOCAL_MISS, hard.type);
        assertEquals(0, engine.parseCalls.get());
    }

    @Test
    public void concurrentSubmitsOfSameWorkOnlyStartOneParseRequest() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000006";
        engine.blockFirstCall();
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000006", clock[0]).result);

        BlockingQueue<ParseOutcome> first = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> second = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> third = new LinkedBlockingQueue<>();
        repository.submit(url, first::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        repository.submit(url, second::offer);
        repository.submit(url, third::offer);
        engine.releaseFirst.countDown();

        ParseOutcome o1 = awaitTerminal(first);
        ParseOutcome o2 = awaitTerminal(second);
        ParseOutcome o3 = awaitTerminal(third);
        assertEquals(ParseOutcome.Type.SUCCESS, o1.type);
        assertEquals(ParseOutcome.Type.SUCCESS, o2.type);
        assertEquals(ParseOutcome.Type.SUCCESS, o3.type);
        assertEquals("douyin:7410000000000000006", o2.entry.cacheKey);
        assertEquals("douyin:7410000000000000006", o3.entry.cacheKey);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void differentLinksAreQueuedAndNeverShareOrCancelEachOther() throws Exception {
        String dyUrl = "https://www.douyin.com/video/7410000000000000007";
        String xhsUrl = "https://www.xiaohongshu.com/explore/7410000000000000007";
        engine.blockFirstCall();
        engine.behavior = route -> route.platform == PlatformType.DOUYIN
                ? ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000007", clock[0]).result)
                : ParserResult.success(PlatformType.XHS,
                ParseCacheFixtures.xhsEntry("7410000000000000007", clock[0]).result);

        BlockingQueue<ParseOutcome> dy = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> xhs = new LinkedBlockingQueue<>();
        repository.submit(dyUrl, dy::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        repository.submit(xhsUrl, xhs::offer);
        engine.releaseFirst.countDown();

        ParseOutcome dyResult = awaitTerminal(dy);
        ParseOutcome xhsResult = awaitTerminal(xhs);
        assertEquals(ParseOutcome.Type.SUCCESS, dyResult.type);
        assertEquals(ParseOutcome.Type.SUCCESS, xhsResult.type);
        assertEquals(PlatformType.DOUYIN, dyResult.entry.platform);
        assertEquals(PlatformType.XHS, xhsResult.entry.platform);
        assertEquals("douyin:7410000000000000007", dyResult.entry.cacheKey);
        assertEquals("xhs:7410000000000000007", xhsResult.entry.cacheKey);
        assertEquals("抖音视频标题", dyResult.entry.result.douyinAweme.desc);
        assertEquals("小红书标题", xhsResult.entry.result.xhsData.title);
        assertEquals(2, engine.parseCalls.get());
        assertEquals(2, store.countEntries());
        assertEquals(0, engine.cancelCalls.get());
    }

    @Test
    public void refreshFailureKeepsOldCacheAndMetadataWithoutAutoOverwrite() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000008";
        ParseCacheEntry old = ParseCacheFixtures.douyinVideoEntry("7410000000000000008", clock[0]);
        old.result.douyinAweme.desc = "旧作品信息";
        assertTrue(store.put(old, java.util.Arrays.asList(url), clock[0]));
        engine.behavior = route -> ParserResult.failureWithMeta(PlatformType.DOUYIN,
                "DOUYIN_DETAIL_FAILED", "平台拒绝访问（HTTP 403）", 403, "", false, false,
                "HTTP_FORBIDDEN");

        ParseOutcome active = repository.loadCached(url);
        BlockingQueue<ParseOutcome> refresh = new LinkedBlockingQueue<>();
        repository.refresh(active.entry, refresh::offer);
        assertEquals(ParseOutcome.Type.LOADING, await(refresh).type);
        ParseOutcome error = awaitTerminal(refresh);
        assertEquals(ParseOutcome.Type.ERROR, error.type);
        assertTrue(error.hasFallback());
        assertEquals(old.cacheKey, error.entry.cacheKey);
        assertEquals("旧作品信息", error.entry.result.douyinAweme.desc);
        assertEquals(403, error.httpStatus);
        assertEquals(1, engine.parseCalls.get());
        assertTrue(sleeps.isEmpty());

        ParseCacheEntry stored = store.findByKey(old.cacheKey, clock[0]);
        assertNotNull(stored);
        assertEquals("旧作品信息", stored.result.douyinAweme.desc);
        assertEquals(old.fetchedAt, stored.fetchedAt);
        assertEquals(2, stored.result.douyinAweme.qualities.size());
    }

    @Test
    public void refreshSuccessAtomicallyReplacesOldCache() throws Exception {
        String url = "https://www.xiaohongshu.com/explore/7420000000000000001";
        ParseCacheEntry old = ParseCacheFixtures.xhsEntry("7420000000000000001", clock[0]);
        old.result.xhsData.title = "旧标题";
        assertTrue(store.put(old, java.util.Arrays.asList(url), clock[0]));
        ParseOutcome active = repository.loadCached(url);

        clock[0] += 10000L;
        engine.behavior = route -> {
            ParseCacheEntry fresh = ParseCacheFixtures.xhsEntry("7420000000000000001", clock[0]);
            fresh.result.xhsData.title = "新标题";
            fresh.result.xhsData.workDetail = "{\"noteId\":\"7420000000000000001\",\"v\":2}";
            return ParserResult.success(PlatformType.XHS, fresh.result);
        };
        BlockingQueue<ParseOutcome> refresh = new LinkedBlockingQueue<>();
        repository.refresh(active.entry, refresh::offer);
        await(refresh);
        ParseOutcome success = awaitTerminal(refresh);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertTrue(success.refreshed);
        assertEquals("新标题", success.entry.result.xhsData.title);
        assertEquals(clock[0], success.entry.fetchedAt);

        ParseCacheEntry stored = store.findByKey(old.cacheKey, clock[0]);
        assertNotNull(stored);
        assertEquals("新标题", stored.result.xhsData.title);
        assertTrue(((String) stored.result.xhsData.workDetail).contains("\"v\":2"));
        assertEquals(2, stored.result.xhsData.mediaResources.size());
        assertEquals(1, store.countEntries());
        ParseOutcome after = repository.loadCached(url);
        assertEquals(ParseOutcome.Type.CACHE_HIT, after.type);
        assertFalse(after.stale);
        assertEquals("新标题", after.entry.result.xhsData.title);
    }

    @Test
    public void failureIsNotCachedAndPlatformsStayIsolated() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000009";
        engine.behavior = route -> ParserResult.failureWithMeta(PlatformType.DOUYIN,
                "DOUYIN_DETAIL_FAILED", "作品不存在", 404, "", false, false, "HTTP_ERROR");
        BlockingQueue<ParseOutcome> failed = new LinkedBlockingQueue<>();
        repository.submit(url, failed::offer);
        ParseOutcome error = awaitTerminal(failed);
        assertEquals(ParseOutcome.Type.ERROR, error.type);
        assertEquals(404, error.httpStatus);
        assertEquals(0, store.countEntries());
        assertEquals(ParseOutcome.Type.LOCAL_MISS, repository.loadCached(url).type);

        String dyUrl = "https://www.douyin.com/video/111";
        String xhsUrl = "https://www.xiaohongshu.com/explore/111";
        engine.behavior = route -> route.platform == PlatformType.DOUYIN
                ? ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("111", clock[0]).result)
                : ParserResult.success(PlatformType.XHS,
                ParseCacheFixtures.xhsEntry("111", clock[0]).result);
        BlockingQueue<ParseOutcome> dy = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> xhs = new LinkedBlockingQueue<>();
        repository.submit(dyUrl, dy::offer);
        awaitTerminal(dy);
        repository.submit(xhsUrl, xhs::offer);
        awaitTerminal(xhs);
        ParseOutcome dyHit = repository.loadCached(dyUrl);
        ParseOutcome xhsHit = repository.loadCached(xhsUrl);
        assertEquals("douyin:111", dyHit.entry.cacheKey);
        assertEquals("xhs:111", xhsHit.entry.cacheKey);
        assertEquals(PlatformType.DOUYIN, dyHit.entry.platform);
        assertEquals(PlatformType.XHS, xhsHit.entry.platform);
        assertEquals("抖音视频标题", dyHit.entry.result.douyinAweme.desc);
        assertEquals("小红书标题", xhsHit.entry.result.xhsData.title);
    }

    @Test
    public void retriesAreLimitedAndRespectRetryAfterThenStopOnRestriction() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000010";
        AtomicInteger calls = new AtomicInteger();
        engine.behavior = route -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                return ParserResult.failureWithMeta(PlatformType.DOUYIN, "DOUYIN_DETAIL_FAILED",
                        "HTTP 503", 503, "", false, false, "SERVER_ERROR");
            }
            if (n == 2) {
                return ParserResult.failureWithMeta(PlatformType.DOUYIN, "DOUYIN_RATE_LIMITED",
                        "HTTP 429", 429, "2", true, false, "RATE_LIMITED");
            }
            return ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry("7410000000000000010", clock[0]).result);
        };
        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        repository.submit(url, queue::offer);
        ParseOutcome success = awaitTerminal(queue);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(3, engine.parseCalls.get());
        assertEquals(2, sleeps.size());
        assertEquals(Long.valueOf(1L), sleeps.get(0));
        assertEquals(Long.valueOf(2000L), sleeps.get(1));

        sleeps.clear();
        String restrictedUrl = "https://www.douyin.com/video/7410000000000000011";
        engine.parseCalls.set(0);
        engine.behavior = route -> ParserResult.failureWithMeta(PlatformType.DOUYIN,
                "DOUYIN_DETAIL_FAILED", "需要安全验证", 403, "", false, false,
                "ACCESS_RESTRICTED");
        BlockingQueue<ParseOutcome> restricted = new LinkedBlockingQueue<>();
        repository.submit(restrictedUrl, restricted::offer);
        ParseOutcome error = awaitTerminal(restricted);
        assertEquals(ParseOutcome.Type.ERROR, error.type);
        assertTrue(error.accessRestricted);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(0, sleeps.size());

        engine.parseCalls.set(0);
        engine.behavior = route -> ParserResult.failureWithMeta(PlatformType.DOUYIN,
                "DOUYIN_DETAIL_FAILED", "HTTP 403", 403, "", false, false, "HTTP_FORBIDDEN");
        BlockingQueue<ParseOutcome> forbidden = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/7410000000000000012", forbidden::offer);
        ParseOutcome generic403 = awaitTerminal(forbidden);
        assertEquals(ParseOutcome.Type.ERROR, generic403.type);
        assertFalse(generic403.cookieInvalid);
        assertFalse(generic403.accessRestricted);
        assertFalse(generic403.rateLimited);
        assertEquals(1, engine.parseCalls.get());
    }

    @Test
    public void cancelReleasesSingleFlightStateAndAllowsNextRequest() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000013";
        engine.cancelAware = true;
        engine.blockFirstCall();
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000013", clock[0]).result);
        BlockingQueue<ParseOutcome> cancelledQueue = new LinkedBlockingQueue<>();
        repository.submit(url, cancelledQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        assertEquals(1, repository.inFlightCount());
        assertTrue(repository.cancel("douyin:7410000000000000013"));
        ParseOutcome cancelled = awaitTerminal(cancelledQueue);
        assertEquals(ParseOutcome.Type.ERROR, cancelled.type);
        assertEquals("PARSE_CANCELLED", cancelled.errorCode);
        assertEquals(0, repository.inFlightCount());
        assertEquals(0, store.countEntries());

        engine.cancelAware = false;
        engine.parseCalls.set(0);
        BlockingQueue<ParseOutcome> next = new LinkedBlockingQueue<>();
        repository.submit(url, next::offer);
        ParseOutcome success = awaitTerminal(next);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void shortLinkCancelCancelsNestedWorkFlightAndPreventsLateCacheWrite() throws Exception {
        String shortUrl = "https://v.douyin.com/iCancelNested/";
        String canonical = "https://www.douyin.com/video/7410000000000000021";
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.blockFirstCall();
        engine.ignoreCancelWhileBlocked = true;
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000021", clock[0]).result);

        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        repository.submit(shortUrl, queue::offer);
        String parentKey = awaitLoadingKey(queue);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        assertEquals(2, repository.inFlightCount());

        assertTrue(repository.cancel(parentKey));
        ParseOutcome cancelled = awaitTerminal(queue);
        assertEquals(ParseOutcome.Type.ERROR, cancelled.type);
        assertEquals("PARSE_CANCELLED", cancelled.errorCode);
        assertEquals(0, repository.inFlightCount());
        assertEquals(1, engine.cancelCalls.get());
        assertEquals(0, engine.parseFinished.get());

        engine.releaseFirst.countDown();
        awaitParseFinished(engine, 1);
        Thread.sleep(100L);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(0, store.countEntries());
        assertEquals(0, repository.l1Size());
        assertEquals(ParseOutcome.Type.LOCAL_MISS, repository.loadCached(canonical).type);
    }

    @Test
    public void shortLinkCancelWhileResolvingRedirectNeverStartsNestedParse() throws Exception {
        String shortUrl = "https://v.douyin.com/iCancelRedirect/";
        String canonical = "https://www.douyin.com/video/7410000000000000022";
        engine.blockFirstRedirect();
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000022", clock[0]).result);

        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        repository.submit(shortUrl, queue::offer);
        String parentKey = awaitLoadingKey(queue);
        assertTrue(engine.firstRedirectEntered.await(3, TimeUnit.SECONDS));

        assertTrue(repository.cancel(parentKey));
        ParseOutcome cancelled = awaitTerminal(queue);
        assertEquals("PARSE_CANCELLED", cancelled.errorCode);
        engine.releaseFirstRedirect.countDown();
        assertTrue(repository.inFlightCount() == 0);
        Thread.sleep(100L);
        assertEquals(1, engine.redirectCalls.get());
        assertEquals(0, engine.parseCalls.get());
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(0, store.countEntries());
    }

    @Test
    public void parentCancelLeavesSharedWorkFlightRunningForDirectListener() throws Exception {
        String shortUrl = "https://v.douyin.com/iSharedDirect/";
        String canonical = "https://www.douyin.com/video/7410000000000000023";
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.blockFirstCall();
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000023", clock[0]).result);

        BlockingQueue<ParseOutcome> shortQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> directQueue = new LinkedBlockingQueue<>();
        repository.submit(shortUrl, shortQueue::offer);
        String shortKey = awaitLoadingKey(shortQueue);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        repository.submit(canonical, directQueue::offer);
        assertEquals("douyin:7410000000000000023", awaitLoadingKey(directQueue));
        assertEquals(1, engine.parseCalls.get());

        assertTrue(repository.cancel(shortKey));
        ParseOutcome parentCancelled = awaitTerminal(shortQueue);
        assertEquals("PARSE_CANCELLED", parentCancelled.errorCode);
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(1, repository.inFlightCount());

        engine.releaseFirst.countDown();
        ParseOutcome direct = awaitTerminal(directQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, direct.type);
        assertEquals("douyin:7410000000000000023", direct.entry.cacheKey);
        assertNull(shortQueue.poll(120L, TimeUnit.MILLISECONDS));
        assertEquals(1, engine.parseCalls.get());
        assertEquals(1, store.countEntries());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void directCancelLeavesSharedWorkFlightRunningForShortLinkListener() throws Exception {
        String shortUrl = "https://v.douyin.com/iSharedParent/";
        String canonical = "https://www.douyin.com/video/7410000000000000024";
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.blockFirstCall();
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000024", clock[0]).result);

        BlockingQueue<ParseOutcome> shortQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> directQueue = new LinkedBlockingQueue<>();
        repository.submit(shortUrl, shortQueue::offer);
        awaitLoadingKey(shortQueue);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        repository.submit(canonical, directQueue::offer);
        String directKey = awaitLoadingKey(directQueue);
        assertEquals(1, engine.parseCalls.get());

        assertTrue(repository.cancel(directKey));
        ParseOutcome directCancelled = awaitTerminal(directQueue);
        assertEquals("PARSE_CANCELLED", directCancelled.errorCode);
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(2, repository.inFlightCount());

        engine.releaseFirst.countDown();
        ParseOutcome parent = awaitTerminal(shortQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, parent.type);
        assertEquals("douyin:7410000000000000024", parent.entry.cacheKey);
        assertNull(directQueue.poll(120L, TimeUnit.MILLISECONDS));
        assertEquals(1, engine.parseCalls.get());
        assertEquals(1, store.countEntries());
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void twoShortLinksSharingWorkFlightCancelOneKeepsOther() throws Exception {
        String shortA = "https://v.douyin.com/iShareA/";
        String shortB = "https://v.douyin.com/iShareB/";
        String canonical = "https://www.douyin.com/video/7410000000000000025";
        engine.blockFirstRedirect();
        engine.blockFirstCall();
        engine.redirectBehavior = route -> route.redirectedTo(canonical,
                "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000025", clock[0]).result);

        BlockingQueue<ParseOutcome> queueA = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> queueB = new LinkedBlockingQueue<>();
        repository.submit(shortA, queueA::offer);
        String keyA = awaitLoadingKey(queueA);
        assertTrue(engine.firstRedirectEntered.await(3, TimeUnit.SECONDS));
        repository.submit(shortB, queueB::offer);
        awaitLoadingKey(queueB);
        engine.releaseFirstRedirect.countDown();
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        assertEquals(2, engine.redirectCalls.get());
        assertEquals(1, engine.parseCalls.get());

        assertTrue(repository.cancel(keyA));
        ParseOutcome cancelledA = awaitTerminal(queueA);
        assertEquals("PARSE_CANCELLED", cancelledA.errorCode);
        assertEquals(0, engine.cancelCalls.get());

        engine.releaseFirst.countDown();
        ParseOutcome successB = awaitTerminal(queueB);
        assertEquals(ParseOutcome.Type.SUCCESS, successB.type);
        assertEquals("douyin:7410000000000000025", successB.entry.cacheKey);
        assertNull(queueA.poll(120L, TimeUnit.MILLISECONDS));
        assertEquals(1, engine.parseCalls.get());
        assertEquals(1, store.countEntries());
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void cancellingAllSharedParentsCancelsWorkFlightOnceAndSkipsCache() throws Exception {
        String shortA = "https://v.douyin.com/iShareCancelA/";
        String shortB = "https://v.douyin.com/iShareCancelB/";
        String canonical = "https://www.douyin.com/video/7410000000000000026";
        engine.blockFirstRedirect();
        engine.blockFirstCall();
        engine.ignoreCancelWhileBlocked = true;
        engine.redirectBehavior = route -> route.redirectedTo(canonical,
                "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000026", clock[0]).result);

        BlockingQueue<ParseOutcome> queueA = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> queueB = new LinkedBlockingQueue<>();
        repository.submit(shortA, queueA::offer);
        String keyA = awaitLoadingKey(queueA);
        assertTrue(engine.firstRedirectEntered.await(3, TimeUnit.SECONDS));
        repository.submit(shortB, queueB::offer);
        String keyB = awaitLoadingKey(queueB);
        engine.releaseFirstRedirect.countDown();
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        assertTrue(repository.cancel(keyA));
        assertEquals("PARSE_CANCELLED", awaitTerminal(queueA).errorCode);
        assertEquals(0, engine.cancelCalls.get());
        assertTrue(repository.inFlightCount() > 0);

        assertTrue(repository.cancel(keyB));
        assertEquals("PARSE_CANCELLED", awaitTerminal(queueB).errorCode);
        assertEquals(1, engine.cancelCalls.get());
        assertEquals(0, repository.inFlightCount());

        engine.releaseFirst.countDown();
        awaitParseFinished(engine, 1);
        Thread.sleep(100L);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(0, store.countEntries());
        assertEquals(0, repository.l1Size());
    }

    @Test
    public void directCancelPreventsLateSuccessFromWritingCache() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000027";
        engine.blockFirstCall();
        engine.ignoreCancelWhileBlocked = true;
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000027", clock[0]).result);

        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        repository.submit(url, queue::offer);
        String key = awaitLoadingKey(queue);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        assertTrue(repository.cancel(key));
        ParseOutcome cancelled = awaitTerminal(queue);
        assertEquals("PARSE_CANCELLED", cancelled.errorCode);
        assertEquals(1, engine.cancelCalls.get());
        assertEquals(0, repository.inFlightCount());

        engine.releaseFirst.countDown();
        awaitParseFinished(engine, 1);
        Thread.sleep(100L);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(0, store.countEntries());
        assertEquals(0, repository.l1Size());
        assertEquals(ParseOutcome.Type.LOCAL_MISS, repository.loadCached(url).type);
    }

    @Test
    public void cancelDuringCachePersistenceAbortsCommitAndKeepsCacheEmpty() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000028";
        CountDownLatch persistEntered = new CountDownLatch(1);
        CountDownLatch releasePersist = new CountDownLatch(1);
        ParseCacheStore hookedStore = new ParseCacheStore(context,
                ParseCachePolicy.L2_MAX_ENTRIES, ParseCachePolicy.L2_MAX_TOTAL_BYTES,
                ParseCachePolicy.L2_MAX_SINGLE_BYTES, ParseCachePolicy.HARD_RETENTION_MS,
                () -> {
                    persistEntered.countDown();
                    try {
                        releasePersist.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        ParseRepository hookedRepository = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry("7410000000000000028", clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            hookedRepository.submit(url, queue::offer);
            String key = awaitLoadingKey(queue);
            assertTrue(persistEntered.await(3, TimeUnit.SECONDS));

            assertTrue(hookedRepository.cancel(key));
            ParseOutcome cancelled = awaitTerminal(queue);
            assertEquals("PARSE_CANCELLED", cancelled.errorCode);
            assertEquals(0, hookedRepository.inFlightCount());

            releasePersist.countDown();
            Thread.sleep(150L);
            assertEquals(1, engine.parseCalls.get());
            assertEquals(0, hookedStore.countEntries());
            assertEquals(0, hookedRepository.l1Size());
            assertEquals(ParseOutcome.Type.LOCAL_MISS, hookedRepository.loadCached(url).type);
        } finally {
            releasePersist.countDown();
            hookedRepository.close();
        }
    }

    @Test
    public void parentCancelDuringChildPersistenceAbortsCommitAndKeepsCacheEmpty() throws Exception {
        String shortUrl = "https://v.douyin.com/iCancelPersist/";
        String canonical = "https://www.douyin.com/video/7410000000000000029";
        CountDownLatch persistEntered = new CountDownLatch(1);
        CountDownLatch releasePersist = new CountDownLatch(1);
        ParseCacheStore hookedStore = new ParseCacheStore(context,
                ParseCachePolicy.L2_MAX_ENTRIES, ParseCachePolicy.L2_MAX_TOTAL_BYTES,
                ParseCachePolicy.L2_MAX_SINGLE_BYTES, ParseCachePolicy.HARD_RETENTION_MS,
                () -> {
                    persistEntered.countDown();
                    try {
                        releasePersist.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        ParseRepository hookedRepository = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        try {
            engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                    .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry("7410000000000000029", clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            hookedRepository.submit(shortUrl, queue::offer);
            String parentKey = awaitLoadingKey(queue);
            assertTrue(persistEntered.await(3, TimeUnit.SECONDS));
            assertEquals(2, hookedRepository.inFlightCount());

            assertTrue(hookedRepository.cancel(parentKey));
            ParseOutcome cancelled = awaitTerminal(queue);
            assertEquals("PARSE_CANCELLED", cancelled.errorCode);
            assertEquals(0, hookedRepository.inFlightCount());

            releasePersist.countDown();
            Thread.sleep(150L);
            assertEquals(1, engine.parseCalls.get());
            assertEquals(0, hookedStore.countEntries());
            assertEquals(0, hookedRepository.l1Size());
            assertEquals(ParseOutcome.Type.LOCAL_MISS,
                    hookedRepository.loadCached(canonical).type);
        } finally {
            releasePersist.countDown();
            hookedRepository.close();
        }
    }

    private static int mapSize(ParseRepository target, String fieldName) throws Exception {
        Field field = ParseRepository.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        Object value = field.get(target);
        return value instanceof Map ? ((Map<?, ?>) value).size() : -1;
    }

    private static Object fieldValue(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }

    private static List<?> handlesFor(ParseRepository target, String key) throws Exception {
        Field field = ParseRepository.class.getDeclaredField("requests");
        field.setAccessible(true);
        Map<?, ?> requests = (Map<?, ?>) field.get(target);
        Object list = requests.get(key);
        return list instanceof List ? (List<?>) list : new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    private static Object firstControl(ParseRepository target) throws Exception {
        Map<String, Object> controls = (Map<String, Object>) fieldValue(target, "controls");
        return controls.isEmpty() ? null : controls.values().iterator().next();
    }

    @SuppressWarnings("unchecked")
    private static Object controlForKey(ParseRepository target, String key) throws Exception {
        Map<String, Object> controls = (Map<String, Object>) fieldValue(target, "controls");
        return controls.get(key);
    }

    @Test
    public void cancelWhileCommitLockHeldWaitsThenReturnsFalseAndSuccessWins() throws Exception {
        String id = "7410000000000000031";
        String url = "https://www.douyin.com/video/" + id;
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ParseCacheStore hookedStore = new ParseCacheStore(context,
                ParseCachePolicy.L2_MAX_ENTRIES, ParseCachePolicy.L2_MAX_TOTAL_BYTES,
                ParseCachePolicy.L2_MAX_SINGLE_BYTES, ParseCachePolicy.HARD_RETENTION_MS,
                null, () -> {
                    commitEntered.countDown();
                    try {
                        releaseCommit.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        ParseRepository hookedRepository = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            ParseRepository.RequestId requestId = hookedRepository.submitWithRequestId(
                    url, queue::offer);
            assertNotNull(requestId);
            assertEquals(requestId.requestKey, awaitLoadingKey(queue));
            assertTrue(commitEntered.await(3, TimeUnit.SECONDS));

            AtomicReference<Boolean> cancelResult = new AtomicReference<>();
            CountDownLatch cancelDone = new CountDownLatch(1);
            Thread cancelThread = new Thread(() -> {
                cancelResult.set(hookedRepository.cancelRequest(requestId));
                cancelDone.countDown();
            });
            cancelThread.start();
            assertFalse("取消必须等待正在提交的控制锁", cancelDone.await(150, TimeUnit.MILLISECONDS));

            releaseCommit.countDown();
            assertTrue(cancelDone.await(3, TimeUnit.SECONDS));
            cancelThread.join(3000);
            assertFalse("提交已赢得提交锁，取消不得误报成功", cancelResult.get());

            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertNull("成功完成后不得再投递取消结果", queue.poll(120, TimeUnit.MILLISECONDS));
            assertEquals(1, engine.parseCalls.get());
            assertEquals(0, engine.cancelCalls.get());
            assertEquals(1, hookedStore.countEntries());
            assertEquals(1, hookedRepository.l1Size());
            assertEquals(0, hookedRepository.inFlightCount());
            assertFalse(hookedRepository.cancelRequest(requestId));
        } finally {
            releaseCommit.countDown();
            hookedRepository.close();
        }
    }

    @Test
    public void parentCancelWhileChildCommitLockHeldWaitsThenReceivesChildSuccess() throws Exception {
        String shortUrl = "https://v.douyin.com/iChildCommitLock/";
        String canonical = "https://www.douyin.com/video/7410000000000000032";
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ParseCacheStore hookedStore = new ParseCacheStore(context,
                ParseCachePolicy.L2_MAX_ENTRIES, ParseCachePolicy.L2_MAX_TOTAL_BYTES,
                ParseCachePolicy.L2_MAX_SINGLE_BYTES, ParseCachePolicy.HARD_RETENTION_MS,
                null, () -> {
                    commitEntered.countDown();
                    try {
                        releaseCommit.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        ParseRepository hookedRepository = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        try {
            engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                    .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry("7410000000000000032", clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            ParseRepository.RequestId parentId = hookedRepository.submitWithRequestId(
                    shortUrl, queue::offer);
            assertNotNull(parentId);
            assertEquals(parentId.requestKey, awaitLoadingKey(queue));
            assertTrue(commitEntered.await(3, TimeUnit.SECONDS));

            AtomicReference<Boolean> cancelResult = new AtomicReference<>();
            CountDownLatch cancelDone = new CountDownLatch(1);
            Thread cancelThread = new Thread(() -> {
                cancelResult.set(hookedRepository.cancelRequest(parentId));
                cancelDone.countDown();
            });
            cancelThread.start();
            assertFalse("父取消必须等待子提交临界区", cancelDone.await(150, TimeUnit.MILLISECONDS));

            releaseCommit.countDown();
            assertTrue(cancelDone.await(3, TimeUnit.SECONDS));
            cancelThread.join(3000);
            assertFalse("子提交成功后再取消不得误报取消", cancelResult.get());

            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertNull("不得再投递取消结果", queue.poll(120, TimeUnit.MILLISECONDS));
            assertEquals(1, engine.parseCalls.get());
            assertEquals(0, engine.cancelCalls.get());
            assertEquals(1, hookedStore.countEntries());
            assertEquals(1, hookedRepository.l1Size());
            assertEquals(0, hookedRepository.inFlightCount());
            assertEquals(ParseOutcome.Type.CACHE_HIT,
                    hookedRepository.loadCached(canonical).type);
        } finally {
            releaseCommit.countDown();
            hookedRepository.close();
        }
    }

    @Test
    public void cancelAfterChildCommitCompletedReturnsFalseAndKeepsSuccess() throws Exception {
        String shortUrl = "https://v.douyin.com/iAfterCommit/";
        String canonical = "https://www.douyin.com/video/7410000000000000033";
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000033", clock[0]).result);
        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId parentId = repository.submitWithRequestId(shortUrl, queue::offer);
        assertNotNull(parentId);
        ParseOutcome success = awaitTerminal(queue);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(1, store.countEntries());

        assertFalse("已完成请求再取消不得返回取消成功",
                repository.cancelRequest(parentId));
        assertFalse("按 key 也不应找到已完成的请求",
                repository.cancel(parentId.requestKey));
        assertNull("不得追加取消通知", queue.poll(120, TimeUnit.MILLISECONDS));
        assertEquals(ParseOutcome.Type.CACHE_HIT, repository.loadCached(canonical).type);
        assertEquals(1, store.countEntries());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void cancelRequestTokenOnlyCancelsOneOfTwoSameKeySubmits() throws Exception {
        String id = "7410000000000000034";
        String url = "https://www.douyin.com/video/" + id;
        engine.blockFirstCall();
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);

        BlockingQueue<ParseOutcome> firstQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> secondQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId first = repository.submitWithRequestId(url, firstQueue::offer);
        assertNotNull(first);
        assertEquals(first.requestKey, awaitLoadingKey(firstQueue));
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        ParseRepository.RequestId second = repository.submitWithRequestId(url, secondQueue::offer);
        assertNotNull(second);
        assertEquals(second.requestKey, awaitLoadingKey(secondQueue));
        assertEquals(first.requestKey, second.requestKey);
        assertFalse(first.requestToken.equals(second.requestToken));

        assertTrue(repository.cancelRequest(first));
        ParseOutcome cancelled = awaitTerminal(firstQueue);
        assertEquals("PARSE_CANCELLED", cancelled.errorCode);
        assertNull("同 key 的第二个 RequestHandle 不得被连带取消",
                secondQueue.poll(120, TimeUnit.MILLISECONDS));
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(1, repository.inFlightCount());

        engine.releaseFirst.countDown();
        ParseOutcome success = awaitTerminal(secondQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(1, store.countEntries());
        assertEquals(0, repository.inFlightCount());
        assertFalse(repository.cancelRequest(second));
    }

    @Test
    public void preciseCancelParentTokenLeavesDirectSharedWorkFlightRunning() throws Exception {
        String shortUrl = "https://v.douyin.com/iPreciseShared/";
        String canonical = "https://www.douyin.com/video/7410000000000000035";
        engine.blockFirstCall();
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000035", clock[0]).result);

        BlockingQueue<ParseOutcome> shortQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> directQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId parent = repository.submitWithRequestId(shortUrl, shortQueue::offer);
        assertNotNull(parent);
        assertEquals(parent.requestKey, awaitLoadingKey(shortQueue));
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        ParseRepository.RequestId direct = repository.submitWithRequestId(canonical, directQueue::offer);
        assertNotNull(direct);
        assertEquals(direct.requestKey, awaitLoadingKey(directQueue));
        assertEquals("父短链 Flight + 子 Work Flight", 2, repository.inFlightCount());

        assertTrue(repository.cancelRequest(parent));
        ParseOutcome cancelled = awaitTerminal(shortQueue);
        assertEquals("PARSE_CANCELLED", cancelled.errorCode);
        assertNull("直接链接共享同一 Work Flight，不得被父取消影响",
                directQueue.poll(120, TimeUnit.MILLISECONDS));
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(1, repository.inFlightCount());

        engine.releaseFirst.countDown();
        ParseOutcome success = awaitTerminal(directQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertEquals(1, engine.parseCalls.get());
        assertEquals(1, store.countEntries());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void cancellingAllSharedRequestTokensReleasesFlightRegistrationHandleAndControl()
            throws Exception {
        String shortUrl = "https://v.douyin.com/iReleaseAll/";
        String canonical = "https://www.douyin.com/video/7410000000000000036";
        engine.blockFirstCall();
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000036", clock[0]).result);

        BlockingQueue<ParseOutcome> shortQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> directQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId parent = repository.submitWithRequestId(shortUrl, shortQueue::offer);
        assertNotNull(parent);
        assertEquals(parent.requestKey, awaitLoadingKey(shortQueue));
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));
        ParseRepository.RequestId direct = repository.submitWithRequestId(canonical, directQueue::offer);
        assertNotNull(direct);
        assertEquals(direct.requestKey, awaitLoadingKey(directQueue));
        assertEquals("父短链 Flight + 子 Work Flight", 2, repository.inFlightCount());

        Object parentHandle = handlesFor(repository, parent.requestKey).get(0);
        Object directHandle = handlesFor(repository, direct.requestKey).get(0);
        ParseSingleFlight.Join<?> parentJoin =
                (ParseSingleFlight.Join<?>) fieldValue(parentHandle, "join");
        ParseSingleFlight.Join<?> workJoin =
                (ParseSingleFlight.Join<?>) fieldValue(directHandle, "join");
        @SuppressWarnings("unchecked")
        List<Object> controls = new ArrayList<>(
                ((Map<String, Object>) fieldValue(repository, "controls")).values());
        assertEquals(2, controls.size());

        assertTrue(repository.cancelRequest(parent));
        assertEquals("PARSE_CANCELLED", awaitTerminal(shortQueue).errorCode);
        assertEquals(0, engine.cancelCalls.get());
        assertEquals(1, repository.inFlightCount());

        assertTrue(repository.cancelRequest(direct));
        assertEquals("PARSE_CANCELLED", awaitTerminal(directQueue).errorCode);
        assertEquals(0, repository.inFlightCount());
        assertEquals(0, store.countEntries());
        assertEquals(0, repository.l1Size());
        awaitParseFinished(engine, 1);
        assertEquals(1, engine.cancelCalls.get());
        assertEquals("requests 不得残留 RequestHandle", 0, mapSize(repository, "requests"));
        assertEquals("controls 不得残留 ParseTaskControl", 0, mapSize(repository, "controls"));
        assertTrue("父 Flight 必须释放", parentJoin.flight.isFinished());
        assertTrue("子 Work Flight 必须释放", workJoin.flight.isFinished());
        assertTrue("父 Flight Registration 必须清空",
                ((List<?>) fieldValue(parentJoin.flight, "registrations")).isEmpty());
        assertTrue("子 Flight Registration 必须清空",
                ((List<?>) fieldValue(workJoin.flight, "registrations")).isEmpty());
        assertTrue("父 RequestHandle 必须完成",
                ((AtomicBoolean) fieldValue(parentHandle, "finished")).get());
        assertTrue("直接 RequestHandle 必须完成",
                ((AtomicBoolean) fieldValue(directHandle, "finished")).get());
        for (Object control : controls) {
            assertTrue("ParseTaskControl 必须 finished",
                    (Boolean) fieldValue(control, "finished"));
            assertTrue("ParseTaskControl 必须 cancelled",
                    ((AtomicBoolean) fieldValue(control, "cancelled")).get());
            assertNull("ParseTaskControl.childJoin 必须清空",
                    fieldValue(control, "childJoin"));
        }
        assertEquals(ParseOutcome.Type.LOCAL_MISS, repository.loadCached(canonical).type);
        assertFalse(repository.cancelRequest(direct));
        assertFalse(repository.cancel(parent.requestKey));
    }

    @Test
    public void persistedCacheSurvivesRepositoryAndStoreRestart() throws Exception {
        String url = "https://www.xiaohongshu.com/explore/7420000000000000002";
        engine.behavior = route -> ParserResult.success(PlatformType.XHS,
                ParseCacheFixtures.xhsEntry("7420000000000000002", clock[0]).result);
        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        repository.submit(url, queue::offer);
        ParseOutcome success = awaitTerminal(queue);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        repository.close();
        repository = null;

        ParseCacheStore reopened = new ParseCacheStore(context);
        FakeEngine restartedEngine = new FakeEngine();
        ParseRepository restarted = newRepository(reopened, restartedEngine,
                new ParseRepository.RetryConfig(3, 1L, 8L, 5000L, 3000L));
        try {
            ParseOutcome hit = restarted.loadCached(url);
            assertEquals(ParseOutcome.Type.CACHE_HIT, hit.type);
            assertEquals("xhs:7420000000000000002", hit.entry.cacheKey);
            assertEquals("小红书标题", hit.entry.result.xhsData.title);
            assertEquals(2, hit.entry.result.xhsData.mediaResources.size());
            assertEquals("旅行", hit.entry.result.xhsData.tags.get(0));
            assertEquals(0, restartedEngine.parseCalls.get());
            assertEquals(0, hit.entry.result.xhsData.workDetail == null ? 1 : 0);
        } finally {
            restarted.close();
        }
    }

    @Test
    public void clearAllCacheIsIndependentAndMarkMediaStaleKeepsEntry() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000014";
        engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                ParseCacheFixtures.douyinVideoEntry("7410000000000000014", clock[0]).result);
        BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
        repository.submit(url, queue::offer);
        ParseOutcome success = awaitTerminal(queue);
        assertTrue(repository.markMediaUrlStale(success.entry.cacheKey,
                "https://v26-web.douyinvod.com/1080.mp4"));
        ParseOutcome marked = repository.loadCached(url);
        assertTrue(marked.mediaWarning);
        assertTrue(marked.entry.staleMediaUrls.contains(
                "https://v26-web.douyinvod.com/1080.mp4"));
        assertEquals(2, marked.entry.result.douyinAweme.qualities.size());

        repository.clearAllCache();
        assertEquals(0, store.countEntries());
        assertEquals(ParseOutcome.Type.LOCAL_MISS, repository.loadCached(url).type);
        assertEquals(1, engine.parseCalls.get());
    }

    @Test
    public void postCommitRuntimeExceptionStillCommitsCompletesControlAndNotifiesSuccess()
            throws Exception {
        String id = "7410000000000000041";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        final ParseRepository[] holder = new ParseRepository[1];
        AtomicReference<Object> controlRef = new AtomicReference<>();
        AtomicReference<Object> flightRef = new AtomicReference<>();
        AtomicInteger hookCalls = new AtomicInteger();
        hooks.afterCommitBeforePrepare = () -> {
            hookCalls.incrementAndGet();
            try {
                Object control = firstControl(holder[0]);
                controlRef.set(control);
                if (control != null) {
                    flightRef.set(fieldValue(control, "flight"));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            throw new RuntimeException("post-commit-fault");
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        holder[0] = hooked;
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            AtomicInteger terminalCount = new AtomicInteger();
            ParseRepository.Listener listener = outcome -> {
                if (outcome.type != ParseOutcome.Type.LOADING) {
                    terminalCount.incrementAndGet();
                }
                queue.offer(outcome);
            };
            ParseRepository.RequestId requestId = hooked.submitWithRequestId(url, listener);
            assertNotNull(requestId);
            assertEquals(requestId.requestKey, awaitLoadingKey(queue));
            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertEquals(1, hookCalls.get());
            assertEquals(1, terminalCount.get());

            Object control = controlRef.get();
            assertNotNull("必须已捕获完成后的 ParseTaskControl", control);
            assertEquals(Boolean.TRUE, fieldValue(control, "committed"));
            assertEquals(Boolean.TRUE, fieldValue(control, "finished"));
            assertNull(fieldValue(control, "childJoin"));
            Object flight = flightRef.get();
            assertNotNull(flight);
            assertTrue(((ParseSingleFlight.Flight<?>) flight).isFinished());
            assertEquals(1, hookedStore.countEntries());
            assertNotNull(hookedStore.findByKey("douyin:" + id, clock[0]));
            assertEquals(1, hooked.l1Size());
            assertEquals(0, hooked.inFlightCount());
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
            assertFalse("提交已成功，之后取消必须失败", hooked.cancelRequest(requestId));
        } finally {
            hooked.close();
        }
    }

    @Test
    public void prepareCompleteStateFaultRecoversCompletionAndNotifiesSuccess() throws Exception {
        String id = "7410000000000000042";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        final ParseRepository[] holder = new ParseRepository[1];
        AtomicReference<Object> controlRef = new AtomicReference<>();
        AtomicReference<Object> flightRef = new AtomicReference<>();
        AtomicInteger hookCalls = new AtomicInteger();
        hooks.afterPrepareComplete = () -> {
            hookCalls.incrementAndGet();
            try {
                Object control = firstControl(holder[0]);
                controlRef.set(control);
                if (control != null) {
                    flightRef.set(fieldValue(control, "flight"));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            throw new RuntimeException("post-prepare-fault");
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        holder[0] = hooked;
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            hooked.submit(url, queue::offer);
            awaitLoadingKey(queue);
            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertEquals(1, hookCalls.get());
            Object control = controlRef.get();
            assertNotNull(control);
            assertTrue(((ParseSingleFlight.Flight<?>) flightRef.get()).isFinished());
            assertEquals(Boolean.TRUE, fieldValue(control, "finished"));
            assertEquals(1, hookedStore.countEntries());
            assertEquals(0, hooked.inFlightCount());
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
        } finally {
            hooked.close();
        }
    }

    @Test
    public void finishControlExceptionRecoversWithoutControlResidue() throws Exception {
        String id = "7410000000000000043";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        final ParseRepository[] holder = new ParseRepository[1];
        AtomicReference<Object> controlRef = new AtomicReference<>();
        AtomicInteger hookCalls = new AtomicInteger();
        hooks.beforeFinishControl = () -> {
            hookCalls.incrementAndGet();
            try {
                controlRef.set(firstControl(holder[0]));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            throw new RuntimeException("finish-control-fault");
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        holder[0] = hooked;
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            hooked.submit(url, queue::offer);
            awaitLoadingKey(queue);
            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertEquals(1, hookCalls.get());
            Object control = controlRef.get();
            assertNotNull(control);
            assertEquals(Boolean.TRUE, fieldValue(control, "finished"));
            assertEquals(1, hookedStore.countEntries());
            assertEquals(0, hooked.inFlightCount());
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
        } finally {
            hooked.close();
        }
    }

    @Test
    public void committedEntryCannotBeCanceledIntoParseCancelledDuringPostCommitFault()
            throws Exception {
        String id = "7410000000000000044";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        hooks.afterCommitBeforePrepare = () -> {
            callbackEntered.countDown();
            try {
                releaseCallback.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("post-commit-cancel-race-fault");
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            AtomicInteger terminalCount = new AtomicInteger();
            ParseRepository.Listener listener = outcome -> {
                if (outcome.type != ParseOutcome.Type.LOADING) {
                    terminalCount.incrementAndGet();
                }
                queue.offer(outcome);
            };
            ParseRepository.RequestId requestId = hooked.submitWithRequestId(url, listener);
            assertNotNull(requestId);
            awaitLoadingKey(queue);
            assertTrue(callbackEntered.await(3, TimeUnit.SECONDS));

            AtomicReference<Boolean> cancelResult = new AtomicReference<>();
            CountDownLatch cancelStarted = new CountDownLatch(1);
            CountDownLatch cancelDone = new CountDownLatch(1);
            Thread cancelThread = new Thread(() -> {
                cancelStarted.countDown();
                cancelResult.set(hooked.cancelRequest(requestId));
                cancelDone.countDown();
            }, "cancel-during-post-commit");
            cancelThread.start();
            assertTrue(cancelStarted.await(3, TimeUnit.SECONDS));

            releaseCallback.countDown();
            assertTrue(cancelDone.await(3, TimeUnit.SECONDS));
            cancelThread.join(3000);
            assertFalse("已提交缓存不得被取消", cancelResult.get());

            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertEquals(1, terminalCount.get());
            assertEquals(1, hookedStore.countEntries());
            assertNotNull(hookedStore.findByKey("douyin:" + id, clock[0]));
            assertEquals(ParseOutcome.Type.CACHE_HIT, hooked.loadCached(url).type);
            assertEquals(0, hooked.inFlightCount());
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
        } finally {
            releaseCallback.countDown();
            hooked.close();
        }
    }

    @Test
    public void postCommitErrorAfterPrepareStillNotifiesSuccess() throws Exception {
        String id = "7410000000000000045";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        AtomicInteger hookCalls = new AtomicInteger();
        hooks.afterPrepareComplete = () -> {
            hookCalls.incrementAndGet();
            throw new AssertionError("post-prepare-error");
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        try {
            engine.behavior = route -> ParserResult.success(PlatformType.DOUYIN,
                    ParseCacheFixtures.douyinVideoEntry(id, clock[0]).result);
            BlockingQueue<ParseOutcome> queue = new LinkedBlockingQueue<>();
            AtomicInteger terminalCount = new AtomicInteger();
            ParseRepository.Listener listener = outcome -> {
                if (outcome.type != ParseOutcome.Type.LOADING) {
                    terminalCount.incrementAndGet();
                }
                queue.offer(outcome);
            };
            hooked.submit(url, listener);
            awaitLoadingKey(queue);
            ParseOutcome terminal = awaitTerminal(queue);
            assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
            assertEquals(1, hookCalls.get());
            assertEquals(1, terminalCount.get());
            assertEquals(1, hookedStore.countEntries());
            assertEquals(0, hooked.inFlightCount());
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
        } finally {
            hooked.close();
        }
    }

    @Test
    public void submitQueueRejectionCompletesAfterHandleLockReleased() throws Exception {
        String url = "https://www.douyin.com/video/7410000000000000051";
        java.util.concurrent.ExecutorService queue =
                (java.util.concurrent.ExecutorService) fieldValue(repository, "parseQueue");
        queue.shutdownNow();

        AtomicReference<Object> handleRef = new AtomicReference<>();
        AtomicReference<Object> requestLockRef = new AtomicReference<>();
        AtomicBoolean heldHandleLock = new AtomicBoolean(true);
        AtomicBoolean heldRequestLock = new AtomicBoolean(true);
        AtomicInteger terminalCount = new AtomicInteger();
        AtomicReference<String> terminalCode = new AtomicReference<>();
        List<ParseOutcome.Type> types = new ArrayList<>();
        ParseRepository.Listener listener = outcome -> {
            types.add(outcome.type);
            try {
                if (outcome.type == ParseOutcome.Type.LOADING) {
                    List<?> handles = handlesFor(repository, outcome.requestKey);
                    if (!handles.isEmpty()) {
                        handleRef.set(handles.get(0));
                    }
                    requestLockRef.set(fieldValue(repository, "requestLock"));
                } else {
                    terminalCount.incrementAndGet();
                    terminalCode.set(outcome.errorCode);
                    heldHandleLock.set(handleRef.get() != null
                            && Thread.holdsLock(handleRef.get()));
                    heldRequestLock.set(requestLockRef.get() != null
                            && Thread.holdsLock(requestLockRef.get()));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        ParseRepository.RequestId requestId = repository.submitWithRequestId(url, listener);
        assertNotNull(requestId);
        assertEquals("REPOSITORY_CLOSED", terminalCode.get());
        assertEquals(1, terminalCount.get());
        assertNotNull("LOADING 时必须捕获 RequestHandle", handleRef.get());
        assertFalse("队列入队被拒绝时不得持有 RequestHandle 锁执行回调",
                heldHandleLock.get());
        assertFalse("回调时不得持有 requestLock", heldRequestLock.get());
        assertTrue(types.contains(ParseOutcome.Type.LOADING));
        assertTrue(types.contains(ParseOutcome.Type.ERROR));
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void shortLinkChildQueueRejectionCompletesAfterParentGateReleasedAndCleansUp()
            throws Exception {
        String shortUrl = "https://v.douyin.com/iRejectChild/";
        String canonical = "https://www.douyin.com/video/7410000000000000052";
        engine.blockFirstRedirect();
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);

        AtomicBoolean heldParentGate = new AtomicBoolean(true);
        AtomicReference<Thread> callbackThread = new AtomicReference<>();
        AtomicInteger terminalCount = new AtomicInteger();
        AtomicReference<String> terminalCode = new AtomicReference<>();
        CountDownLatch terminalLatch = new CountDownLatch(1);
        ParseRepository.Listener listener = outcome -> {
            if (outcome.type != ParseOutcome.Type.LOADING) {
                terminalCount.incrementAndGet();
                terminalCode.set(outcome.errorCode);
                callbackThread.set(Thread.currentThread());
                terminalLatch.countDown();
            }
        };
        ParseRepository.RequestId requestId = repository.submitWithRequestId(shortUrl, listener);
        assertNotNull(requestId);
        assertTrue(engine.firstRedirectEntered.await(3, TimeUnit.SECONDS));

        Object parentControl = firstControl(repository);
        assertNotNull("父短链 Flight 应已建立 control", parentControl);
        Object parentGate = fieldValue(parentControl, "gate");

        java.util.concurrent.ExecutorService queue =
                (java.util.concurrent.ExecutorService) fieldValue(repository, "parseQueue");
        queue.shutdownNow();
        assertTrue(terminalLatch.await(3, TimeUnit.SECONDS));
        Thread worker = callbackThread.get();
        if (worker != null) {
            worker.join(3000);
        }
        assertEquals("REPOSITORY_CLOSED", terminalCode.get());
        assertEquals(1, terminalCount.get());
        heldParentGate.set(Thread.holdsLock(parentGate));

        assertFalse("子 Flight 队列拒绝时不得持有父 control.gate 执行完成回调",
                heldParentGate.get());
        assertEquals(Boolean.TRUE, fieldValue(parentControl, "finished"));
        assertNull(fieldValue(parentControl, "childJoin"));
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        assertEquals(0, engine.parseCalls.get());
    }

    @Test
    public void queuedRequestHitsCacheWrittenDuringWaitWithoutNetworkParse() throws Exception {
        String targetId = "7410000000000000061";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> targetQueue = new LinkedBlockingQueue<>();
        AtomicInteger terminalCount = new AtomicInteger();
        AtomicReference<Object> handleRef = new AtomicReference<>();
        ParseRepository.Listener listener = outcome -> {
            try {
                if (outcome.type == ParseOutcome.Type.LOADING) {
                    List<?> handles = handlesFor(repository, outcome.requestKey);
                    if (!handles.isEmpty()) {
                        handleRef.set(handles.get(0));
                    }
                } else {
                    terminalCount.incrementAndGet();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            targetQueue.offer(outcome);
        };
        ParseRepository.RequestId requestId = repository.submitWithRequestId(url, listener);
        assertNotNull(requestId);
        assertEquals(requestId.requestKey, awaitLoadingKey(targetQueue));
        Object targetControl = controlForKey(repository, requestId.requestKey);
        assertNotNull("目标请求应已建立 Control 并等待出队", targetControl);

        ParseCacheEntry cached = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        cached.result.douyinAweme.desc = "等待期间写入缓存";
        assertTrue(store.put(cached, java.util.Collections.singletonList(url), clock[0]));
        assertEquals(0, repository.l1Size());

        engine.releaseFirst.countDown();
        ParseOutcome terminal = awaitTerminal(targetQueue);
        assertEquals(ParseOutcome.Type.CACHE_HIT, terminal.type);
        assertEquals("等待期间写入缓存", terminal.entry.result.douyinAweme.desc);
        assertFalse(terminal.stale);
        assertEquals(1, engine.parseCalls.get());
        assertFalse(engine.parsedUrls.contains(url));
        assertEquals(1, terminalCount.get());
        assertNotNull(handleRef.get());
        assertTrue(((AtomicBoolean) fieldValue(handleRef.get(), "finished")).get());
        assertEquals(Boolean.TRUE, fieldValue(targetControl, "finished"));
        ParseSingleFlight.Flight<?> targetFlight =
                (ParseSingleFlight.Flight<?>) fieldValue(targetControl, "flight");
        assertTrue(targetFlight.isFinished());
        assertEquals(1, repository.l1Size());
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedRequestHitsValidL1WrittenDuringWait() throws Exception {
        String targetId = "7410000000000000062";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> targetQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId requestId = repository.submitWithRequestId(url, targetQueue::offer);
        assertNotNull(requestId);
        awaitLoadingKey(targetQueue);

        ParseCacheEntry cached = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        cached.result.douyinAweme.desc = "L1等待命中";
        assertTrue(store.put(cached, java.util.Collections.singletonList(url), clock[0]));
        assertEquals(ParseOutcome.Type.CACHE_HIT, repository.loadCached(url).type);
        assertEquals(1, repository.l1Size());
        store.clearAll();
        assertEquals(0, store.countEntries());
        assertEquals(1, repository.l1Size());

        engine.releaseFirst.countDown();
        ParseOutcome terminal = awaitTerminal(targetQueue);
        assertEquals(ParseOutcome.Type.CACHE_HIT, terminal.type);
        assertEquals("L1等待命中", terminal.entry.result.douyinAweme.desc);
        assertEquals(1, engine.parseCalls.get());
        assertFalse(engine.parsedUrls.contains(url));
        assertEquals(1, repository.l1Size());
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedRequestReadsValidL2WrittenDuringWait() throws Exception {
        String targetId = "7410000000000000063";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> targetQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId requestId = repository.submitWithRequestId(url, targetQueue::offer);
        assertNotNull(requestId);
        awaitLoadingKey(targetQueue);
        assertEquals(0, repository.l1Size());

        ParseCacheEntry cached = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        cached.result.douyinAweme.desc = "L2等待命中";
        assertTrue(store.put(cached, java.util.Collections.singletonList(url), clock[0]));
        assertEquals(0, repository.l1Size());

        engine.releaseFirst.countDown();
        ParseOutcome terminal = awaitTerminal(targetQueue);
        assertEquals(ParseOutcome.Type.CACHE_HIT, terminal.type);
        assertEquals("L2等待命中", terminal.entry.result.douyinAweme.desc);
        assertEquals(1, engine.parseCalls.get());
        assertFalse(engine.parsedUrls.contains(url));
        assertEquals(1, repository.l1Size());
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedRequestDoesNotHitHardExpiredCacheWrittenDuringWait() throws Exception {
        String targetId = "7410000000000000064";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> targetQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId requestId = repository.submitWithRequestId(url, targetQueue::offer);
        assertNotNull(requestId);
        awaitLoadingKey(targetQueue);

        long expiredFetchedAt = clock[0] - ParseCachePolicy.HARD_RETENTION_MS - 1000L;
        ParseCacheEntry expired = ParseCacheFixtures.douyinVideoEntry(targetId, expiredFetchedAt);
        expired.result.douyinAweme.desc = "过期缓存不应命中";
        assertTrue(store.put(expired, java.util.Collections.singletonList(url), expiredFetchedAt));
        assertEquals(1, store.countEntries());
        assertEquals(0, repository.l1Size());

        engine.releaseFirst.countDown();
        ParseOutcome terminal = awaitTerminal(targetQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
        assertFalse("硬过期缓存不得被二次检查错误返回", terminal.type == ParseOutcome.Type.CACHE_HIT);
        assertEquals(2, engine.parseCalls.get());
        ParseCacheEntry saved = store.findByKey("douyin:" + targetId, clock[0]);
        assertNotNull(saved);
        assertEquals(clock[0], saved.fetchedAt);
        assertFalse("过期缓存不应命中".equals(saved.result.douyinAweme.desc));
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedRequestDoesNotHitCorruptedCacheWrittenDuringWait() throws Exception {
        String targetId = "7410000000000000065";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> targetQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId requestId = repository.submitWithRequestId(url, targetQueue::offer);
        assertNotNull(requestId);
        awaitLoadingKey(targetQueue);

        ParseCacheEntry damaged = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        damaged.result.douyinAweme.desc = "损坏缓存不应命中";
        assertTrue(store.put(damaged, java.util.Collections.singletonList(url), clock[0]));
        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                context.getDatabasePath(ParseCacheStore.DB_NAME).getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        ContentValues values = new ContentValues();
        values.put("chunk_text", "{\"tampered\":true}");
        db.update("parse_cache_payload_chunks", values, "cache_key=? AND chunk_index=0",
                new String[]{damaged.cacheKey});
        db.close();
        assertEquals(1, store.countEntries());
        assertEquals(0, repository.l1Size());

        engine.releaseFirst.countDown();
        ParseOutcome terminal = awaitTerminal(targetQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, terminal.type);
        ParseCacheEntry saved = store.findByKey("douyin:" + targetId, clock[0]);
        assertNotNull(saved);
        assertFalse("损坏缓存不应命中".equals(saved.result.douyinAweme.desc));
        assertEquals(2, engine.parseCalls.get());
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedShortAndDirectSameWorkRequestsDoNotDuplicateParse() throws Exception {
        String targetId = "7410000000000000066";
        String blockerId = "7410000000000000060";
        String shortUrl = "https://v.douyin.com/iQueueDedupe/";
        String canonical = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> shortQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> directQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId shortReq = repository.submitWithRequestId(shortUrl, shortQueue::offer);
        ParseRepository.RequestId directReq = repository.submitWithRequestId(canonical, directQueue::offer);
        assertNotNull(shortReq);
        assertNotNull(directReq);
        assertEquals(shortReq.requestKey, awaitLoadingKey(shortQueue));
        assertEquals(directReq.requestKey, awaitLoadingKey(directQueue));

        engine.releaseFirst.countDown();
        ParseOutcome direct = awaitTerminal(directQueue);
        ParseOutcome shortResult = awaitTerminal(shortQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, direct.type);
        assertEquals(ParseOutcome.Type.SUCCESS, shortResult.type);
        assertEquals(direct.entry.cacheKey, shortResult.entry.cacheKey);
        assertEquals(1, engine.redirectCalls.get());
        assertEquals(2, engine.parseCalls.get());
        int targetParses = 0;
        for (String parsed : engine.parsedUrls) {
            if (canonical.equals(parsed)) {
                targetParses++;
            }
        }
        assertEquals(1, targetParses);
        assertEquals(1, store.countEntries());
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedChildWorkFlightHitsCacheWrittenBeforeChildDequeue() throws Exception {
        String targetId = "7410000000000000070";
        String blockerId = "7410000000000000060";
        String unrelatedId = "7410000000000000071";
        String shortUrl = "https://v.douyin.com/iChildCache/";
        String canonical = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.blockUrlOnce(unrelatedId);
        engine.resolvedRedirect = PlatformDetector.detect(shortUrl)
                .redirectedTo(canonical, "www.douyin.com", PlatformType.DOUYIN, 1);
        engine.behavior = route -> route.normalizedUrl.contains(blockerId)
                || route.normalizedUrl.contains(unrelatedId)
                ? ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker")
                : ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> shortQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId shortReq = repository.submitWithRequestId(shortUrl, shortQueue::offer);
        assertNotNull(shortReq);
        awaitLoadingKey(shortQueue);
        BlockingQueue<ParseOutcome> unrelatedQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId unrelatedReq = repository.submitWithRequestId(
                "https://www.douyin.com/video/" + unrelatedId, unrelatedQueue::offer);
        assertNotNull(unrelatedReq);
        awaitLoadingKey(unrelatedQueue);

        engine.releaseFirst.countDown();
        assertTrue(engine.urlBlockEntered.await(3, TimeUnit.SECONDS));
        // 此时短链父任务已创建子 Work Flight 并入队，但子 Flight 尚未出队执行。
        ParseCacheEntry cached = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        cached.result.douyinAweme.desc = "子Flight等待命中";
        assertTrue(store.put(cached, java.util.Collections.singletonList(canonical), clock[0]));
        assertEquals(0, repository.l1Size());
        engine.releaseUrlBlock.countDown();

        ParseOutcome shortResult = awaitTerminal(shortQueue);
        assertEquals(ParseOutcome.Type.CACHE_HIT, shortResult.type);
        assertEquals("子Flight等待命中", shortResult.entry.result.douyinAweme.desc);
        int targetParses = 0;
        for (String parsed : engine.parsedUrls) {
            if (canonical.equals(parsed)) {
                targetParses++;
            }
        }
        assertEquals(0, targetParses);
        assertEquals(1, engine.redirectCalls.get());
        assertEquals(1, store.countEntries());
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(unrelatedQueue);
        awaitTerminal(blockerQueue);
    }

    @Test
    public void queuedRefreshBypassesSecondCacheCheckAndForcesNetworkParse() throws Exception {
        String targetId = "7410000000000000067";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> {
            if (route.normalizedUrl.contains(blockerId)) {
                return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
            }
            ParseCacheEntry fresh = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            fresh.result.douyinAweme.desc = "刷新后的新结果";
            return ParserResult.success(PlatformType.DOUYIN, fresh.result);
        };
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        active.result.douyinAweme.desc = "刷新前旧结果";
        assertTrue(store.put(active, java.util.Collections.singletonList(url), clock[0]));
        assertEquals(0, repository.l1Size());

        BlockingQueue<ParseOutcome> refreshQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId refreshReq = repository.refreshWithRequestId(active, refreshQueue::offer);
        assertNotNull(refreshReq);
        assertEquals("douyin:" + targetId, awaitLoadingKey(refreshQueue));

        engine.releaseFirst.countDown();
        ParseOutcome refreshed = awaitTerminal(refreshQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, refreshed.type);
        assertTrue(refreshed.refreshed);
        assertFalse(refreshed.stale);
        assertEquals("刷新后的新结果", refreshed.entry.result.douyinAweme.desc);
        assertEquals(2, engine.parseCalls.get());
        assertNotNull(store.findByKey("douyin:" + targetId, clock[0]));
        assertEquals("刷新后的新结果",
                store.findByKey("douyin:" + targetId, clock[0]).result.douyinAweme.desc);
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void secondCacheCheckHitCancellationRaceKeepsCancelSemanticsAndSingleTerminal()
            throws Exception {
        String targetId = "7410000000000000068";
        String blockerId = "7410000000000000060";
        String sentinelId = "7410000000000000069";
        String url = "https://www.douyin.com/video/" + targetId;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        CountDownLatch hitReached = new CountDownLatch(1);
        CountDownLatch releaseHit = new CountDownLatch(1);
        hooks.afterSecondCacheCheck = () -> {
            hitReached.countDown();
            try {
                releaseHit.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        try {
            engine.blockFirstCall();
            engine.behavior = route -> {
                if (route.normalizedUrl.contains(blockerId)) {
                    return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
                }
                if (route.normalizedUrl.contains(sentinelId)) {
                    return ParserResult.failure(PlatformType.DOUYIN, "SENTINEL", "sentinel");
                }
                return ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]).result);
            };
            BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
            hooked.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
            assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

            BlockingQueue<ParseOutcome> targetQueue = new LinkedBlockingQueue<>();
            AtomicInteger terminalCount = new AtomicInteger();
            ParseRepository.Listener listener = outcome -> {
                if (outcome.type != ParseOutcome.Type.LOADING) {
                    terminalCount.incrementAndGet();
                }
                targetQueue.offer(outcome);
            };
            ParseRepository.RequestId requestId = hooked.submitWithRequestId(url, listener);
            assertNotNull(requestId);
            awaitLoadingKey(targetQueue);
            Object targetControl = controlForKey(hooked, requestId.requestKey);
            assertNotNull("目标请求应已建立 Control 并等待出队", targetControl);

            ParseCacheEntry cached = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            cached.result.douyinAweme.desc = "命中缓存";
            assertTrue(hookedStore.put(cached, java.util.Collections.singletonList(url), clock[0]));
            engine.releaseFirst.countDown();
            assertTrue(hitReached.await(3, TimeUnit.SECONDS));

            assertTrue(hooked.cancelRequest(requestId));
            ParseOutcome cancelled = awaitTerminal(targetQueue);
            assertEquals(ParseOutcome.Type.ERROR, cancelled.type);
            assertEquals("PARSE_CANCELLED", cancelled.errorCode);
            assertEquals(1, terminalCount.get());
            releaseHit.countDown();

            BlockingQueue<ParseOutcome> sentinelQueue = new LinkedBlockingQueue<>();
            ParseRepository.RequestId sentinelReq = hooked.submitWithRequestId(
                    "https://www.douyin.com/video/" + sentinelId, sentinelQueue::offer);
            assertNotNull(sentinelReq);
            awaitLoadingKey(sentinelQueue);
            ParseOutcome sentinel = awaitTerminal(sentinelQueue);
            assertEquals(ParseOutcome.Type.ERROR, sentinel.type);

            assertNull("取消后不得再收到缓存命中终态", targetQueue.poll());
            assertEquals(1, terminalCount.get());
            assertNotNull(hookedStore.findByKey("douyin:" + targetId, clock[0]));
            assertEquals(Boolean.TRUE, fieldValue(targetControl, "finished"));
            ParseSingleFlight.Flight<?> targetFlight =
                    (ParseSingleFlight.Flight<?>) fieldValue(targetControl, "flight");
            assertTrue(targetFlight.isFinished());
            int targetParses = 0;
            for (String parsed : new ArrayList<>(engine.parsedUrls)) {
                if (url.equals(parsed)) {
                    targetParses++;
                }
            }
            assertEquals(0, targetParses);
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
            assertEquals(0, hooked.inFlightCount());
            awaitTerminal(blockerQueue);
        } finally {
            releaseHit.countDown();
            hooked.close();
        }
    }

    @Test
    public void refreshJoiningQueuedSubmitForcesNetworkParseForBothListeners() throws Exception {
        String targetId = "7410000000000000081";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> {
            if (route.normalizedUrl.contains(blockerId)) {
                return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
            }
            ParseCacheEntry fresh = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            fresh.result.douyinAweme.desc = "刷新意图网络结果";
            return ParserResult.success(PlatformType.DOUYIN, fresh.result);
        };
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> submitQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> refreshQueue = new LinkedBlockingQueue<>();
        AtomicInteger submitTerminals = new AtomicInteger();
        AtomicInteger refreshTerminals = new AtomicInteger();
        ParseRepository.Listener submitListener = outcome -> {
            if (outcome.type != ParseOutcome.Type.LOADING) {
                submitTerminals.incrementAndGet();
            }
            submitQueue.offer(outcome);
        };
        ParseRepository.Listener refreshListener = outcome -> {
            if (outcome.type != ParseOutcome.Type.LOADING) {
                refreshTerminals.incrementAndGet();
            }
            refreshQueue.offer(outcome);
        };
        ParseRepository.RequestId submitReq = repository.submitWithRequestId(url, submitListener);
        assertNotNull(submitReq);
        assertEquals(submitReq.requestKey, awaitLoadingKey(submitQueue));

        ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        active.result.douyinAweme.desc = "旧展示缓存";
        ParseRepository.RequestId refreshReq =
                repository.refreshWithRequestId(active, refreshListener);
        assertNotNull(refreshReq);
        assertEquals(submitReq.requestKey, refreshReq.requestKey);
        assertEquals("douyin:" + targetId, awaitLoadingKey(refreshQueue));
        assertEquals(2, handlesFor(repository, submitReq.requestKey).size());

        ParseCacheEntry waiting = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        waiting.result.douyinAweme.desc = "等待期间缓存";
        assertTrue(store.put(waiting, java.util.Collections.singletonList(url), clock[0]));
        assertEquals(0, repository.l1Size());

        engine.releaseFirst.countDown();
        ParseOutcome submitResult = awaitTerminal(submitQueue);
        ParseOutcome refreshResult = awaitTerminal(refreshQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, submitResult.type);
        assertEquals(ParseOutcome.Type.SUCCESS, refreshResult.type);
        assertFalse(submitResult.refreshed);
        assertTrue(refreshResult.refreshed);
        assertEquals("刷新意图网络结果", submitResult.entry.result.douyinAweme.desc);
        assertEquals("刷新意图网络结果", refreshResult.entry.result.douyinAweme.desc);
        assertEquals(1, submitTerminals.get());
        assertEquals(1, refreshTerminals.get());
        assertEquals(2, engine.parseCalls.get());
        int targetParses = 0;
        for (String parsed : new ArrayList<>(engine.parsedUrls)) {
            if (url.equals(parsed)) {
                targetParses++;
            }
        }
        assertEquals(1, targetParses);
        assertEquals("刷新意图网络结果",
                store.findByKey("douyin:" + targetId, clock[0]).result.douyinAweme.desc);
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void refreshJoiningBeforeCacheCompletionDecisionPreventsCacheShortCircuit()
            throws Exception {
        String targetId = "7410000000000000082";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        CountDownLatch hitReached = new CountDownLatch(1);
        CountDownLatch releaseDecision = new CountDownLatch(1);
        hooks.afterSecondCacheCheck = () -> {
            hitReached.countDown();
            try {
                releaseDecision.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        try {
            engine.blockFirstCall();
            engine.behavior = route -> {
                if (route.normalizedUrl.contains(blockerId)) {
                    return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
                }
                ParseCacheEntry fresh = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
                fresh.result.douyinAweme.desc = "竞态强制网络结果";
                return ParserResult.success(PlatformType.DOUYIN, fresh.result);
            };
            BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
            hooked.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
            assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

            BlockingQueue<ParseOutcome> submitQueue = new LinkedBlockingQueue<>();
            BlockingQueue<ParseOutcome> refreshQueue = new LinkedBlockingQueue<>();
            ParseRepository.RequestId submitReq = hooked.submitWithRequestId(
                    url, submitQueue::offer);
            assertNotNull(submitReq);
            assertEquals(submitReq.requestKey, awaitLoadingKey(submitQueue));

            ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            active.result.douyinAweme.desc = "旧展示缓存";
            ParseRepository.RequestId refreshReq =
                    hooked.refreshWithRequestId(active, refreshQueue::offer);
            assertNotNull(refreshReq);
            awaitLoadingKey(refreshQueue);
            assertEquals(2, handlesFor(hooked, submitReq.requestKey).size());

            ParseCacheEntry waiting = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            waiting.result.douyinAweme.desc = "等待期间缓存";
            assertTrue(hookedStore.put(waiting, java.util.Collections.singletonList(url), clock[0]));
            engine.releaseFirst.countDown();
            assertTrue("submit 应在二次缓存命中后暂停在原子完成判定之前",
                    hitReached.await(3, TimeUnit.SECONDS));

            releaseDecision.countDown();
            ParseOutcome submitResult = awaitTerminal(submitQueue);
            ParseOutcome refreshResult = awaitTerminal(refreshQueue);
            assertEquals(ParseOutcome.Type.SUCCESS, submitResult.type);
            assertEquals(ParseOutcome.Type.SUCCESS, refreshResult.type);
            assertFalse(submitResult.refreshed);
            assertTrue(refreshResult.refreshed);
            assertEquals("竞态强制网络结果", submitResult.entry.result.douyinAweme.desc);
            assertEquals("竞态强制网络结果", refreshResult.entry.result.douyinAweme.desc);
            assertEquals(2, engine.parseCalls.get());
            int targetParses = 0;
            for (String parsed : new ArrayList<>(engine.parsedUrls)) {
                if (url.equals(parsed)) {
                    targetParses++;
                }
            }
            assertEquals(1, targetParses);
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
            assertEquals(0, hooked.inFlightCount());
            awaitTerminal(blockerQueue);
        } finally {
            releaseDecision.countDown();
            hooked.close();
        }
    }

    @Test
    public void cancelledRefreshBeforeCacheDecisionAllowsSubmitCacheHit() throws Exception {
        String targetId = "7410000000000000083";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        ParseCacheStore hookedStore = new ParseCacheStore(context);
        ParseRepository.TestHooks hooks = new ParseRepository.TestHooks();
        CountDownLatch hitReached = new CountDownLatch(1);
        CountDownLatch releaseDecision = new CountDownLatch(1);
        hooks.afterSecondCacheCheck = () -> {
            hitReached.countDown();
            try {
                releaseDecision.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        ParseRepository hooked = newRepository(hookedStore, engine,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L), hooks);
        try {
            engine.blockFirstCall();
            engine.behavior = route -> {
                if (route.normalizedUrl.contains(blockerId)) {
                    return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
                }
                return ParserResult.failure(PlatformType.DOUYIN, "SHOULD_NOT_PARSE", "unexpected");
            };
            BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
            hooked.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
            assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

            BlockingQueue<ParseOutcome> submitQueue = new LinkedBlockingQueue<>();
            BlockingQueue<ParseOutcome> refreshQueue = new LinkedBlockingQueue<>();
            AtomicInteger submitTerminals = new AtomicInteger();
            AtomicInteger refreshTerminals = new AtomicInteger();
            ParseRepository.Listener submitListener = outcome -> {
                if (outcome.type != ParseOutcome.Type.LOADING) {
                    submitTerminals.incrementAndGet();
                }
                submitQueue.offer(outcome);
            };
            ParseRepository.Listener refreshListener = outcome -> {
                if (outcome.type != ParseOutcome.Type.LOADING) {
                    refreshTerminals.incrementAndGet();
                }
                refreshQueue.offer(outcome);
            };
            ParseRepository.RequestId submitReq =
                    hooked.submitWithRequestId(url, submitListener);
            assertNotNull(submitReq);
            awaitLoadingKey(submitQueue);
            Object targetControl = controlForKey(hooked, submitReq.requestKey);
            assertNotNull(targetControl);

            ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            active.result.douyinAweme.desc = "旧展示缓存";
            ParseRepository.RequestId refreshReq =
                    hooked.refreshWithRequestId(active, refreshListener);
            assertNotNull(refreshReq);
            awaitLoadingKey(refreshQueue);
            assertEquals(2, handlesFor(hooked, submitReq.requestKey).size());

            ParseCacheEntry waiting = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            waiting.result.douyinAweme.desc = "取消刷新后等待缓存命中";
            assertTrue(hookedStore.put(waiting, java.util.Collections.singletonList(url), clock[0]));
            engine.releaseFirst.countDown();
            assertTrue(hitReached.await(3, TimeUnit.SECONDS));

            assertTrue(hooked.cancelRequest(refreshReq));
            ParseOutcome refreshCancelled = awaitTerminal(refreshQueue);
            assertEquals(ParseOutcome.Type.ERROR, refreshCancelled.type);
            assertEquals("PARSE_CANCELLED", refreshCancelled.errorCode);
            assertEquals(Boolean.FALSE, fieldValue(targetControl, "finished"));
            ParseSingleFlight.Flight<?> targetFlight =
                    (ParseSingleFlight.Flight<?>) fieldValue(targetControl, "flight");
            assertFalse(targetFlight.isFinished());

            releaseDecision.countDown();
            ParseOutcome submitResult = awaitTerminal(submitQueue);
            assertEquals(ParseOutcome.Type.CACHE_HIT, submitResult.type);
            assertEquals("取消刷新后等待缓存命中", submitResult.entry.result.douyinAweme.desc);
            assertNull("refresh 取消后不得再收到终态", refreshQueue.poll());
            assertNull("submit 不得重复收到终态", submitQueue.poll());
            assertEquals(1, submitTerminals.get());
            assertEquals(1, refreshTerminals.get());
            assertEquals(1, engine.parseCalls.get());
            assertFalse(engine.parsedUrls.contains(url));
            assertTrue(targetFlight.isFinished());
            assertEquals(Boolean.TRUE, fieldValue(targetControl, "finished"));
            assertEquals(0, mapSize(hooked, "requests"));
            assertEquals(0, mapSize(hooked, "controls"));
            assertEquals(0, hooked.inFlightCount());
            awaitTerminal(blockerQueue);
        } finally {
            releaseDecision.countDown();
            hooked.close();
        }
    }

    @Test
    public void multipleRefreshesKeepCacheBlockedWhenOneRefreshCancelled() throws Exception {
        String targetId = "7410000000000000084";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> {
            if (route.normalizedUrl.contains(blockerId)) {
                return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
            }
            ParseCacheEntry fresh = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            fresh.result.douyinAweme.desc = "多刷新仍强制网络";
            return ParserResult.success(PlatformType.DOUYIN, fresh.result);
        };
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> submitQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> refreshOneQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> refreshTwoQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId submitReq =
                repository.submitWithRequestId(url, submitQueue::offer);
        assertNotNull(submitReq);
        awaitLoadingKey(submitQueue);
        ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        ParseRepository.RequestId refreshOneReq =
                repository.refreshWithRequestId(active, refreshOneQueue::offer);
        ParseRepository.RequestId refreshTwoReq =
                repository.refreshWithRequestId(active, refreshTwoQueue::offer);
        assertNotNull(refreshOneReq);
        assertNotNull(refreshTwoReq);
        awaitLoadingKey(refreshOneQueue);
        awaitLoadingKey(refreshTwoQueue);
        assertEquals(3, handlesFor(repository, submitReq.requestKey).size());

        assertTrue(repository.cancelRequest(refreshOneReq));
        ParseOutcome refreshOneCancelled = awaitTerminal(refreshOneQueue);
        assertEquals(ParseOutcome.Type.ERROR, refreshOneCancelled.type);
        assertEquals("PARSE_CANCELLED", refreshOneCancelled.errorCode);
        assertEquals(2, handlesFor(repository, submitReq.requestKey).size());

        ParseCacheEntry waiting = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        waiting.result.douyinAweme.desc = "等待期间缓存不应短路";
        assertTrue(store.put(waiting, java.util.Collections.singletonList(url), clock[0]));
        engine.releaseFirst.countDown();

        ParseOutcome submitResult = awaitTerminal(submitQueue);
        ParseOutcome refreshTwoResult = awaitTerminal(refreshTwoQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, submitResult.type);
        assertEquals(ParseOutcome.Type.SUCCESS, refreshTwoResult.type);
        assertFalse(submitResult.refreshed);
        assertTrue(refreshTwoResult.refreshed);
        assertEquals("多刷新仍强制网络", submitResult.entry.result.douyinAweme.desc);
        assertEquals("多刷新仍强制网络", refreshTwoResult.entry.result.douyinAweme.desc);
        assertNull(refreshOneQueue.poll());
        assertEquals(2, engine.parseCalls.get());
        int targetParses = 0;
        for (String parsed : new ArrayList<>(engine.parsedUrls)) {
            if (url.equals(parsed)) {
                targetParses++;
            }
        }
        assertEquals(1, targetParses);
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void submitCancellationWithActiveRefreshStillForcesNetworkParse() throws Exception {
        String targetId = "7410000000000000085";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> {
            if (route.normalizedUrl.contains(blockerId)) {
                return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
            }
            ParseCacheEntry fresh = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            fresh.result.douyinAweme.desc = "submit取消后刷新网络";
            return ParserResult.success(PlatformType.DOUYIN, fresh.result);
        };
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> submitQueue = new LinkedBlockingQueue<>();
        BlockingQueue<ParseOutcome> refreshQueue = new LinkedBlockingQueue<>();
        AtomicInteger submitTerminals = new AtomicInteger();
        AtomicInteger refreshTerminals = new AtomicInteger();
        ParseRepository.Listener submitListener = outcome -> {
            if (outcome.type != ParseOutcome.Type.LOADING) {
                submitTerminals.incrementAndGet();
            }
            submitQueue.offer(outcome);
        };
        ParseRepository.Listener refreshListener = outcome -> {
            if (outcome.type != ParseOutcome.Type.LOADING) {
                refreshTerminals.incrementAndGet();
            }
            refreshQueue.offer(outcome);
        };
        ParseRepository.RequestId submitReq =
                repository.submitWithRequestId(url, submitListener);
        assertNotNull(submitReq);
        awaitLoadingKey(submitQueue);
        Object targetControl = controlForKey(repository, submitReq.requestKey);
        assertNotNull(targetControl);

        ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        ParseRepository.RequestId refreshReq =
                repository.refreshWithRequestId(active, refreshListener);
        assertNotNull(refreshReq);
        awaitLoadingKey(refreshQueue);
        assertEquals(2, handlesFor(repository, submitReq.requestKey).size());

        assertTrue(repository.cancelRequest(submitReq));
        ParseOutcome submitCancelled = awaitTerminal(submitQueue);
        assertEquals(ParseOutcome.Type.ERROR, submitCancelled.type);
        assertEquals("PARSE_CANCELLED", submitCancelled.errorCode);
        assertEquals(Boolean.FALSE, fieldValue(targetControl, "finished"));

        ParseCacheEntry waiting = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        waiting.result.douyinAweme.desc = "等待期间缓存不应短路";
        assertTrue(store.put(waiting, java.util.Collections.singletonList(url), clock[0]));
        engine.releaseFirst.countDown();

        ParseOutcome refreshResult = awaitTerminal(refreshQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, refreshResult.type);
        assertTrue(refreshResult.refreshed);
        assertEquals("submit取消后刷新网络", refreshResult.entry.result.douyinAweme.desc);
        assertNull("submit 取消后不得再收到终态", submitQueue.poll());
        assertEquals(1, submitTerminals.get());
        assertEquals(1, refreshTerminals.get());
        assertEquals(2, engine.parseCalls.get());
        int targetParses = 0;
        for (String parsed : new ArrayList<>(engine.parsedUrls)) {
            if (url.equals(parsed)) {
                targetParses++;
            }
        }
        assertEquals(1, targetParses);
        assertEquals(Boolean.TRUE, fieldValue(targetControl, "finished"));
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    @Test
    public void refreshJoiningAfterCompletedCacheHitCreatesNewOwnerAndParses() throws Exception {
        String targetId = "7410000000000000086";
        String blockerId = "7410000000000000060";
        String url = "https://www.douyin.com/video/" + targetId;
        engine.blockFirstCall();
        engine.behavior = route -> {
            if (route.normalizedUrl.contains(blockerId)) {
                return ParserResult.failure(PlatformType.DOUYIN, "BLOCKER", "blocker");
            }
            ParseCacheEntry fresh = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
            fresh.result.douyinAweme.desc = "缓存完成后刷新网络";
            return ParserResult.success(PlatformType.DOUYIN, fresh.result);
        };
        BlockingQueue<ParseOutcome> blockerQueue = new LinkedBlockingQueue<>();
        repository.submit("https://www.douyin.com/video/" + blockerId, blockerQueue::offer);
        assertTrue(engine.firstEntered.await(3, TimeUnit.SECONDS));

        BlockingQueue<ParseOutcome> submitQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId submitReq =
                repository.submitWithRequestId(url, submitQueue::offer);
        assertNotNull(submitReq);
        awaitLoadingKey(submitQueue);
        ParseCacheEntry waiting = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        waiting.result.douyinAweme.desc = "submit缓存命中";
        assertTrue(store.put(waiting, java.util.Collections.singletonList(url), clock[0]));
        engine.releaseFirst.countDown();

        ParseOutcome submitResult = awaitTerminal(submitQueue);
        assertEquals(ParseOutcome.Type.CACHE_HIT, submitResult.type);
        assertEquals("submit缓存命中", submitResult.entry.result.douyinAweme.desc);
        assertEquals(1, engine.parseCalls.get());
        assertFalse(engine.parsedUrls.contains(url));
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());

        ParseCacheEntry active = ParseCacheFixtures.douyinVideoEntry(targetId, clock[0]);
        active.result.douyinAweme.desc = "旧展示缓存";
        BlockingQueue<ParseOutcome> refreshQueue = new LinkedBlockingQueue<>();
        ParseRepository.RequestId refreshReq =
                repository.refreshWithRequestId(active, refreshQueue::offer);
        assertNotNull(refreshReq);
        assertEquals("douyin:" + targetId, awaitLoadingKey(refreshQueue));
        ParseOutcome refreshResult = awaitTerminal(refreshQueue);
        assertEquals(ParseOutcome.Type.SUCCESS, refreshResult.type);
        assertTrue(refreshResult.refreshed);
        assertEquals("缓存完成后刷新网络", refreshResult.entry.result.douyinAweme.desc);
        assertEquals(2, engine.parseCalls.get());
        int targetParses = 0;
        for (String parsed : new ArrayList<>(engine.parsedUrls)) {
            if (url.equals(parsed)) {
                targetParses++;
            }
        }
        assertEquals(1, targetParses);
        assertEquals("缓存完成后刷新网络",
                store.findByKey("douyin:" + targetId, clock[0]).result.douyinAweme.desc);
        assertEquals(0, mapSize(repository, "requests"));
        assertEquals(0, mapSize(repository, "controls"));
        assertEquals(0, repository.inFlightCount());
        awaitTerminal(blockerQueue);
    }

    private static final class FakeEngine implements ParserEngine {
        final AtomicInteger parseCalls = new AtomicInteger();
        final AtomicInteger parseFinished = new AtomicInteger();
        final AtomicInteger redirectCalls = new AtomicInteger();
        final AtomicInteger cancelCalls = new AtomicInteger();
        final List<String> parsedUrls = new ArrayList<>();
        volatile Function<PlatformRouteResult, ParserResult> behavior;
        volatile Function<PlatformRouteResult, PlatformRouteResult> redirectBehavior;
        volatile PlatformRouteResult resolvedRedirect;
        volatile boolean blockFirstCall;
        volatile boolean ignoreCancelWhileBlocked;
        volatile boolean blockFirstRedirect;
        volatile boolean cancelAware;
        volatile boolean blockUrlOnce;
        volatile String blockUrlPart;
        final CountDownLatch firstEntered = new CountDownLatch(1);
        final CountDownLatch releaseFirst = new CountDownLatch(1);
        final CountDownLatch firstRedirectEntered = new CountDownLatch(1);
        final CountDownLatch releaseFirstRedirect = new CountDownLatch(1);
        final CountDownLatch urlBlockEntered = new CountDownLatch(1);
        final CountDownLatch releaseUrlBlock = new CountDownLatch(1);
        private final AtomicBoolean first = new AtomicBoolean(true);
        private final AtomicBoolean firstRedirect = new AtomicBoolean(true);
        private final AtomicBoolean firstUrlBlock = new AtomicBoolean(true);

        void blockFirstCall() {
            blockFirstCall = true;
        }

        void blockFirstRedirect() {
            blockFirstRedirect = true;
        }

        void blockUrlOnce(String urlPart) {
            blockUrlPart = urlPart;
            blockUrlOnce = true;
        }

        @Override
        public PlatformRouteResult inspect(CharSequence input) {
            return PlatformDetector.detect(input);
        }

        @Override
        public PlatformRouteResult resolveRedirect(PlatformRouteResult route) {
            redirectCalls.incrementAndGet();
            if (blockFirstRedirect && firstRedirect.compareAndSet(true, false)) {
                firstRedirectEntered.countDown();
                try {
                    releaseFirstRedirect.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            Function<PlatformRouteResult, PlatformRouteResult> fn = redirectBehavior;
            if (fn != null) {
                return fn.apply(route);
            }
            return resolvedRedirect == null ? route : resolvedRedirect;
        }

        @Override
        public ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                          AtomicBoolean cancelFlag) {
            parseCalls.incrementAndGet();
            synchronized (parsedUrls) {
                parsedUrls.add(resolvedRoute.normalizedUrl);
            }
            try {
                boolean block = blockFirstCall && first.compareAndSet(true, false);
                if (block) {
                    firstEntered.countDown();
                    while (true) {
                        if (!ignoreCancelWhileBlocked && cancelFlag != null && cancelFlag.get()) {
                            return ParserResult.failureWithMeta(resolvedRoute.platform,
                                    "PARSE_CANCELLED", "解析已取消", 0, "", false, false,
                                    "CANCELLED");
                        }
                        try {
                            if (releaseFirst.await(10, TimeUnit.MILLISECONDS)) {
                                break;
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                boolean blockUrl = blockUrlOnce && blockUrlPart != null
                        && resolvedRoute.normalizedUrl.contains(blockUrlPart)
                        && firstUrlBlock.compareAndSet(true, false);
                if (blockUrl) {
                    urlBlockEntered.countDown();
                    try {
                        releaseUrlBlock.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (cancelAware) {
                    while (cancelFlag != null && !cancelFlag.get()) {
                        try {
                            Thread.sleep(5L);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    return ParserResult.failureWithMeta(resolvedRoute.platform, "PARSE_CANCELLED",
                            "解析已取消", 0, "", false, false, "CANCELLED");
                }
                Function<PlatformRouteResult, ParserResult> fn = behavior;
                return fn == null ? ParserResult.failure(resolvedRoute.platform, "NO_BEHAVIOR", "no")
                        : fn.apply(resolvedRoute);
            } finally {
                parseFinished.incrementAndGet();
            }
        }

        @Override
        public void cancel() {
            cancelCalls.incrementAndGet();
        }
    }
}
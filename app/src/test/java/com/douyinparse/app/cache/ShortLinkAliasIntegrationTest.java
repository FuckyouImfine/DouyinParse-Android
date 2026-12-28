package com.douyinparse.app.cache;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformType;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * FUNC-01 / C-05 真实生产路径集成测试：
 * ParseRepository -> UnifiedParserEngine -> PlatformRedirectResolver -> UnifiedParser -> ParserAdapter -> L1/L2 缓存别名。
 * 不使用 redirectedTo 伪造重定向结果，验证 3xx 逐跳后初始短链 originalUrl 不丢失。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ShortLinkAliasIntegrationTest {

    private static final long NOW = 1700000000000L;
    private static final String SHORT_URL = "https://v.douyin.com/iFirst/";
    private static final String MID_SHORT_URL = "https://v.douyin.com/iSecond/";
    private static final String CANONICAL = "https://www.douyin.com/video/7410000000000000099";

    private Context context;
    private ParseCacheStore store;
    private ParseRepository repository;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(ParseCacheStore.DB_NAME);
        store = new ParseCacheStore(context);
    }

    @After
    public void tearDown() {
        if (repository != null) {
            repository.close();
        }
        context.deleteDatabase(ParseCacheStore.DB_NAME);
    }

    @Test
    public void realMultiHopProductionChainKeepsInitialShortAliasOffline() throws Exception {
        AtomicInteger hopCalls = new AtomicInteger();
        PlatformRedirectResolver.HopFetcher fetcher = new PlatformRedirectResolver.HopFetcher() {
            @Override
            public PlatformRedirectResolver.Hop fetch(String url) {
                int call = hopCalls.incrementAndGet();
                if (call == 1) {
                    assertEquals(SHORT_URL, url);
                    return new PlatformRedirectResolver.Hop(302, MID_SHORT_URL);
                }
                assertEquals(MID_SHORT_URL, url);
                return new PlatformRedirectResolver.Hop(302, CANONICAL);
            }
        };
        List<String> parsedUrls = new ArrayList<>();
        AtomicInteger parseCalls = new AtomicInteger();
        ParserAdapter adapter = new ParserAdapter() {
            @Override
            public boolean supports(String normalizedUrl) {
                return normalizedUrl.startsWith("https://www.douyin.com/video/");
            }

            @Override
            public void parse(String normalizedUrl, Callback callback) {
                parseCalls.incrementAndGet();
                parsedUrls.add(normalizedUrl);
                callback.onResult(ParserResult.success(PlatformType.DOUYIN,
                        ParseCacheFixtures.douyinVideoEntry("7410000000000000099", NOW).result));
            }

            @Override
            public void cancel() {
            }

            @Override
            public PlatformType getPlatformType() {
                return PlatformType.DOUYIN;
            }
        };
        UnifiedParser parser = new UnifiedParser(fetcher, adapter);
        UnifiedParserEngine engine = new UnifiedParserEngine(parser, fetcher);
        repository = new ParseRepository(store, engine, Runnable::run, millis -> {
        }, () -> NOW, new ParseRepository.RetryConfig(3, 1L, 8L, 5000L, 1000L), null);

        BlockingQueue<ParseOutcome> first = new LinkedBlockingQueue<>();
        repository.submit(SHORT_URL, first::offer);
        ParseOutcome success = awaitTerminal(first);
        assertEquals(ParseOutcome.Type.SUCCESS, success.type);
        assertNotNull(success.entry);
        assertEquals("初始短链 originalUrl 必须保留", SHORT_URL, success.entry.originalUrl);
        assertEquals(CANONICAL, success.entry.resolvedUrl);
        assertEquals(2, success.entry.redirectCount);
        assertEquals(2, hopCalls.get());
        assertEquals(1, parseCalls.get());
        assertEquals(CANONICAL, parsedUrls.get(0));

        ParseCacheEntry byAlias = store.findByAlias(PlatformType.DOUYIN, SHORT_URL, NOW);
        assertNotNull("L2 别名表必须能按初始短链命中", byAlias);
        assertEquals("douyin:7410000000000000099", byAlias.cacheKey);

        BlockingQueue<ParseOutcome> second = new LinkedBlockingQueue<>();
        repository.submit(SHORT_URL, second::offer);
        ParseOutcome hit = awaitTerminal(second);
        assertEquals(ParseOutcome.Type.CACHE_HIT, hit.type);
        assertEquals("第二次提交必须 0 重定向", 2, hopCalls.get());
        assertEquals("第二次提交必须 0 解析", 1, parseCalls.get());
        assertEquals(CANONICAL, hit.entry.resolvedUrl);

        ParseOutcome offline = repository.loadCached(SHORT_URL);
        assertEquals(ParseOutcome.Type.CACHE_HIT, offline.type);
        assertEquals(2, hopCalls.get());
        assertEquals(1, parseCalls.get());
    }

    private ParseOutcome awaitTerminal(BlockingQueue<ParseOutcome> outcomes)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            ParseOutcome outcome = outcomes.poll(500, TimeUnit.MILLISECONDS);
            if (outcome != null && outcome.type != ParseOutcome.Type.LOADING) {
                return outcome;
            }
        }
        throw new AssertionError("等待真实解析路径结果超时");
    }
}
package com.douyinparse.app.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.kuaishou.KuaishouTestSupport;
import com.douyinparse.app.kuaishou.adapter.KuaishouParserAdapter;
import com.douyinparse.app.kuaishou.network.KuaishouBoundedDns;
import com.douyinparse.app.kuaishou.network.KuaishouNetworkClient;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Interceptor;

/**
 * 真实调用链集成测试：
 * ParseRepository -> UnifiedParserEngine -> UnifiedParser -> KuaishouParserAdapter
 * -> KuaishouNetworkClient -> 合成 OkHttp 响应。
 *
 * 不使用 FakeEngine；仅网络远端响应使用本地 OkHttp 拦截器合成（真实手机页面仍然 BLOCKED）。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouRepositoryIntegrationTest {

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

    private static final class FakeHopFetcher implements PlatformRedirectResolver.HopFetcher {
        final String location;
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<RequestDeadline> deadlineRef = new AtomicReference<>();

        FakeHopFetcher(String location) {
            this.location = location;
        }

        @Override
        public PlatformRedirectResolver.Hop fetch(String url) {
            calls.incrementAndGet();
            return new PlatformRedirectResolver.Hop(302, location);
        }

        @Override
        public PlatformRedirectResolver.Hop fetch(String url, RequestDeadline deadline) {
            calls.incrementAndGet();
            deadlineRef.set(deadline);
            assertNotNull("快手短链重定向必须携带共享 deadline", deadline);
            return new PlatformRedirectResolver.Hop(302, location);
        }
    }

    private ParseRepository createRepository(Interceptor interceptor,
                                             String exactTrustedMediaHost,
                                             FakeHopFetcher hopFetcher,
                                             List<String> requestedUrls) {
        KuaishouNetworkClient network = new KuaishouNetworkClient(
                KuaishouTestSupport.syntheticClient(chain -> {
                    requestedUrls.add(chain.request().url().toString());
                    return interceptor.intercept(chain);
                }),
                new KuaishouBoundedDns(),
                0L);
        KuaishouParserAdapter adapter = exactTrustedMediaHost == null
                ? new KuaishouParserAdapter(network, () -> "")
                : new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(exactTrustedMediaHost));
        UnifiedParser parser = new UnifiedParser(hopFetcher, adapter);
        UnifiedParserEngine engine = new UnifiedParserEngine(parser, hopFetcher);
        return new ParseRepository(store, engine, Runnable::run, millis -> {
        }, () -> 1700000000000L,
                new ParseRepository.RetryConfig(3, 1L, 8L, 5000L, 1000L), null);
    }

    private ParseOutcome awaitTerminal(BlockingQueue<ParseOutcome> outcomes)
            throws InterruptedException {
        long end = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < end) {
            ParseOutcome outcome = outcomes.poll(1, TimeUnit.SECONDS);
            if (outcome != null && outcome.type != ParseOutcome.Type.LOADING) {
                return outcome;
            }
        }
        throw new AssertionError("等待真实解析链结果超时");
    }

    @Test
    public void directLinkRealChainFailsClosedWithoutRetryOrCacheWrite() throws Exception {
        List<String> requestedUrls = new CopyOnWriteArrayList<>();
        repository = createRepository(
                chain -> KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.pcVideoHtml()),
                null,
                new FakeHopFetcher(KuaishouTestSupport.PC_URL),
                requestedUrls);
        BlockingQueue<ParseOutcome> outcomes = new LinkedBlockingQueue<>();
        repository.submit(KuaishouTestSupport.PC_URL, outcomes::offer);
        ParseOutcome outcome = awaitTerminal(outcomes);
        assertEquals(ParseOutcome.Type.ERROR, outcome.type);
        assertEquals("KUAISHOU_MEDIA_UNTRUSTED", outcome.errorCode);
        assertEquals("未确认媒体 Host 只能请求一次，不得通用二次重试", 1, requestedUrls.size());
        assertEquals("未确认媒体 Host 不得写入任何缓存", 0, store.countEntries());
        assertEquals("失败不得留下历史/缓存条目", 0, repository.inFlightCount());

        BlockingQueue<ParseOutcome> second = new LinkedBlockingQueue<>();
        repository.submit(KuaishouTestSupport.PC_URL, second::offer);
        ParseOutcome secondOutcome = awaitTerminal(second);
        assertEquals(ParseOutcome.Type.ERROR, secondOutcome.type);
        assertEquals("失败未被缓存，第二次提交必须重新请求", 2, requestedUrls.size());
        assertEquals(0, store.countEntries());
    }

    @Test
    public void testOnlyTrustedHostSuccessStillRejectedByProductionCacheValidator()
            throws Exception {
        List<String> requestedUrls = new CopyOnWriteArrayList<>();
        repository = createRepository(
                chain -> KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.pcVideoHtml()),
                KuaishouTestSupport.TRUSTED_MEDIA_HOST,
                new FakeHopFetcher(KuaishouTestSupport.PC_URL),
                requestedUrls);
        BlockingQueue<ParseOutcome> outcomes = new LinkedBlockingQueue<>();
        repository.submit(KuaishouTestSupport.PC_URL, outcomes::offer);
        ParseOutcome outcome = awaitTerminal(outcomes);
        assertEquals("解析适配器单测注入的测试媒体 Host 不得绕过生产缓存校验",
                ParseOutcome.Type.ERROR, outcome.type);
        assertEquals("CACHE_RESULT_INVALID", outcome.errorCode);
        assertEquals(1, requestedUrls.size());
        assertEquals(0, store.countEntries());
        assertEquals("缓存校验失败不得返回成功缓存命中", ParseOutcome.Type.LOCAL_MISS,
                repository.loadCached(KuaishouTestSupport.PC_URL).type);
    }

    @Test
    public void shortLinkRealChainSharesDeadlineClosesItAndNeverCachesUntrustedMedia()
            throws Exception {
        List<String> requestedUrls = new CopyOnWriteArrayList<>();
        FakeHopFetcher hopFetcher = new FakeHopFetcher(KuaishouTestSupport.PC_URL);
        repository = createRepository(
                chain -> KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.pcVideoHtml()),
                null,
                hopFetcher,
                requestedUrls);
        BlockingQueue<ParseOutcome> outcomes = new LinkedBlockingQueue<>();
        repository.submit("https://v.kuaishou.com/Abcd1234", outcomes::offer);
        ParseOutcome outcome = awaitTerminal(outcomes);
        assertEquals(ParseOutcome.Type.ERROR, outcome.type);
        assertEquals("KUAISHOU_MEDIA_UNTRUSTED", outcome.errorCode);
        assertEquals(1, hopFetcher.calls.get());
        assertEquals(1, requestedUrls.size());
        assertEquals(KuaishouTestSupport.PC_URL, requestedUrls.get(0));
        RequestDeadline deadline = hopFetcher.deadlineRef.get();
        assertNotNull(deadline);
        assertEquals(RequestDeadline.DEFAULT_TIMEOUT_MS, deadline.timeoutMillis());
        assertTrue("解析结束后共享 deadline 必须关闭/取消并清理活动 Call",
                deadline.isCancelled());
        assertEquals(0, store.countEntries());
        assertEquals(0, repository.inFlightCount());
    }

    @Test
    public void transient5xxFromRealNetworkIsRetriedOnlyByAdapterNotRepository()
            throws Exception {
        AtomicInteger pages = new AtomicInteger();
        List<String> requestedUrls = new CopyOnWriteArrayList<>();
        repository = createRepository(chain -> {
            if (pages.incrementAndGet() == 1) {
                return KuaishouTestSupport.errorHtml(chain.request(), 502, "bad gateway");
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        }, null, new FakeHopFetcher(KuaishouTestSupport.PC_URL), requestedUrls);
        BlockingQueue<ParseOutcome> outcomes = new LinkedBlockingQueue<>();
        repository.submit(KuaishouTestSupport.PC_URL, outcomes::offer);
        ParseOutcome outcome = awaitTerminal(outcomes);
        assertEquals(ParseOutcome.Type.ERROR, outcome.type);
        assertEquals("KUAISHOU_MEDIA_UNTRUSTED", outcome.errorCode);
        assertEquals("仅适配器瞬时重试一次，仓库不得再执行 maxAttempts=3 重试",
                2, requestedUrls.size());
        assertEquals(0, store.countEntries());
        assertEquals(0, repository.inFlightCount());
        assertFalse(outcome.cookieInvalid);
    }
}
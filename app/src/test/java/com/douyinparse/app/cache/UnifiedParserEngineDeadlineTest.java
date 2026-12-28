package com.douyinparse.app.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.KuaishouTestSupport;
import com.douyinparse.app.kuaishou.adapter.KuaishouParserAdapter;
import com.douyinparse.app.kuaishou.network.KuaishouBoundedDns;
import com.douyinparse.app.kuaishou.network.KuaishouNetworkClient;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;
import okio.Timeout;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class UnifiedParserEngineDeadlineTest {

    private static final String PC_URL = "https://www.kuaishou.com/short-video/123456789012345678";
    private static final String SHORT_URL = "https://v.kuaishou.com/Abcd1234";

    private static final class DelayedAdapter implements ParserAdapter {
        final long delayMs;
        final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "synthetic-kuaishou-adapter");
            thread.setDaemon(true);
            return thread;
        });
        final AtomicReference<RequestDeadline> receivedDeadline = new AtomicReference<>();
        final AtomicLong callbackNanos = new AtomicLong();

        DelayedAdapter(long delayMs) {
            this.delayMs = delayMs;
        }

        @Override
        public boolean supports(String normalizedUrl) {
            return true;
        }

        @Override
        public void parse(String normalizedUrl, Callback callback) {
            parse(normalizedUrl, callback, null);
        }

        @Override
        public void parse(String normalizedUrl, Callback callback, @Nullable RequestDeadline deadline) {
            receivedDeadline.set(deadline);
            executor.schedule(() -> {
                callbackNanos.set(System.nanoTime());
                callback.onResult(ParserResult.failureWithMeta(PlatformType.KUAISHOU,
                        "SYNTHETIC_DONE", "合成完成", 0, "", false, false, "TEST"));
            }, delayMs, TimeUnit.MILLISECONDS);
        }

        @Override
        public void cancel() {
        }

        @Override
        public PlatformType getPlatformType() {
            return PlatformType.KUAISHOU;
        }
    }

    private static final class FakeHopFetcher implements PlatformRedirectResolver.HopFetcher {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicReference<RequestDeadline> deadlineRef = new AtomicReference<>();
        final String location;

        FakeHopFetcher(String location) {
            this.location = location;
        }

        @Override
        public PlatformRedirectResolver.Hop fetch(String url) {
            return new PlatformRedirectResolver.Hop(302, location);
        }

        @Override
        public PlatformRedirectResolver.Hop fetch(String url, RequestDeadline deadline) {
            deadlineRef.set(deadline);
            entered.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new PlatformRedirectResolver.Hop(302, location);
        }
    }

    private static final class RegisteringHopFetcher implements PlatformRedirectResolver.HopFetcher {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch callCanceled = new CountDownLatch(1);
        final AtomicReference<RequestDeadline> registeredDeadline = new AtomicReference<>();

        @Override
        public PlatformRedirectResolver.Hop fetch(String url) {
            return new PlatformRedirectResolver.Hop(302, PC_URL);
        }

        @Override
        public PlatformRedirectResolver.Hop fetch(String url, RequestDeadline deadline) {
            registeredDeadline.set(deadline);
            RequestDeadline.CallRegistration registration =
                    deadline.registerActiveCall(new LatchCall(callCanceled));
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            } finally {
                deadline.unregisterActiveCall(registration);
            }
            return new PlatformRedirectResolver.Hop(302, PC_URL);
        }
    }

    private static final class LatchCall implements Call {
        private final CountDownLatch canceled;
        private volatile boolean isCanceled;

        LatchCall(CountDownLatch canceled) {
            this.canceled = canceled;
        }

        @Override
        public Request request() {
            return new Request.Builder().url("https://v.kuaishou.com/Abcd1234").build();
        }

        @Override
        public Response execute() throws IOException {
            throw new IOException("fake");
        }

        @Override
        public void enqueue(Callback responseCallback) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void cancel() {
            isCanceled = true;
            canceled.countDown();
        }

        @Override
        public boolean isCanceled() {
            return isCanceled;
        }

        @Override
        public boolean isExecuted() {
            return false;
        }

        @Override
        public Timeout timeout() {
            return Timeout.NONE;
        }

        @Override
        public Call clone() {
            return new LatchCall(canceled);
        }
    }

    @Test
    public void outerTimeoutDoesNotTerminateKuaishouEarlierThanSharedDeadline() {
        DelayedAdapter adapter = new DelayedAdapter(150L);
        UnifiedParserEngine engine = new UnifiedParserEngine(new UnifiedParser(adapter));
        PlatformRouteResult route = PlatformDetector.detectDirect(PC_URL);
        assertTrue(route.isSuccess());
        RequestDeadline deadline = new RequestDeadline(2000L);
        long start = System.nanoTime();
        try {
            ParserResult result = engine.parseBlocking(route, 5L, new AtomicBoolean(false), deadline);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertEquals("外层 5ms 不得早于共享 deadline 终止请求", "SYNTHETIC_DONE",
                    result.errorCode);
            assertTrue("elapsed=" + elapsedMs, elapsedMs >= 120L);
            assertSame(deadline, adapter.receivedDeadline.get());
        } finally {
            deadline.close();
        }
    }

    @Test
    public void outerTimeoutDoesNotExtendOrResetInternalDeadline() {
        DelayedAdapter adapter = new DelayedAdapter(600L);
        UnifiedParserEngine engine = new UnifiedParserEngine(new UnifiedParser(adapter));
        PlatformRouteResult route = PlatformDetector.detectDirect(PC_URL);
        assertTrue(route.isSuccess());
        RequestDeadline deadline = new RequestDeadline(120L);
        long start = System.nanoTime();
        try {
            ParserResult result = engine.parseBlocking(route, 60_000L, new AtomicBoolean(false),
                    deadline);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertEquals("PARSE_TIMEOUT", result.errorCode);
            assertEquals("TIMEOUT", result.errorCategory);
            assertTrue("outer timeout 不得延长内部 120ms deadline: " + elapsedMs,
                    elapsedMs < 1000L);
            assertTrue("到期才返回: " + elapsedMs, elapsedMs >= 80L);
        } finally {
            deadline.close();
        }
    }

    @Test
    public void redirectAndAdapterShareExactSameDeadlineObject() throws Exception {
        DelayedAdapter adapter = new DelayedAdapter(1L);
        FakeHopFetcher hopFetcher = new FakeHopFetcher(PC_URL);
        UnifiedParser parser = new UnifiedParser(hopFetcher, adapter);
        UnifiedParserEngine engine = new UnifiedParserEngine(parser, hopFetcher);
        PlatformRouteResult shortRoute = PlatformDetector.detectDirect(SHORT_URL);
        assertTrue(shortRoute.isSuccess());
        assertTrue(PlatformDetector.requiresRedirectVerification(shortRoute));
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            PlatformRouteResult resolved;
            Thread releaser = new Thread(() -> {
                try {
                    assertTrue(hopFetcher.entered.await(3, TimeUnit.SECONDS));
                    Thread.sleep(80L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    hopFetcher.release.countDown();
                }
            });
            releaser.start();
            resolved = engine.resolveRedirect(shortRoute, deadline);
            releaser.join(3000L);
            assertTrue(resolved.isSuccess());
            assertEquals(PC_URL, resolved.normalizedUrl);
            assertSame(deadline, hopFetcher.deadlineRef.get());

            ParserResult result = engine.parseBlocking(resolved, 1L,
                    new AtomicBoolean(false), deadline);
            assertEquals("SYNTHETIC_DONE", result.errorCode);
            assertSame("短链重定向与适配器必须共享同一个 Deadline 对象",
                    deadline, adapter.receivedDeadline.get());
            assertNotNull(adapter.callbackNanos.get());
            assertTrue("重定向+适配器均在同一未重置预算内完成",
                    deadline.remainingMillis() < 3000L);
        } finally {
            deadline.close();
        }
    }

    @Test
    public void externalDeadlineWatchdogIsArmedByResolveRedirect() throws Exception {
        RegisteringHopFetcher hopFetcher = new RegisteringHopFetcher();
        UnifiedParserEngine engine = new UnifiedParserEngine(
                new UnifiedParser(hopFetcher, new DelayedAdapter(1L)), hopFetcher);
        PlatformRouteResult shortRoute = PlatformDetector.detectDirect(SHORT_URL);
        assertTrue(shortRoute.isSuccess());
        RequestDeadline deadline = new RequestDeadline(80L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<PlatformRouteResult> future = pool.submit(
                    () -> engine.resolveRedirect(shortRoute, deadline));
            assertTrue("重定向应已进入 HopFetcher", hopFetcher.entered.await(2, TimeUnit.SECONDS));
            assertTrue("外部传入的 Deadline 也必须启动 watchdog 并取消活动 Call",
                    hopFetcher.callCanceled.await(2, TimeUnit.SECONDS));
            assertSame(deadline, hopFetcher.registeredDeadline.get());
            assertTrue(deadline.isTerminated());
            assertFalse(deadline.isCancelled());
            hopFetcher.release.countDown();
            PlatformRouteResult result = future.get(2, TimeUnit.SECONDS);
            assertFalse(result.isSuccess());
            assertEquals(PlatformRouteResult.Error.REDIRECT_TIMEOUT, result.error);
        } finally {
            hopFetcher.release.countDown();
            pool.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void cancelFlagTerminatesSharedDeadlineAndCannotBeReused() {
        DelayedAdapter adapter = new DelayedAdapter(600L);
        UnifiedParserEngine engine = new UnifiedParserEngine(new UnifiedParser(adapter));
        PlatformRouteResult route = PlatformDetector.detectDirect(PC_URL);
        assertTrue(route.isSuccess());
        RequestDeadline deadline = new RequestDeadline(5000L);
        try {
            ParserResult result = engine.parseBlocking(route, 15_000L,
                    new AtomicBoolean(true), deadline);
            assertEquals("PARSE_CANCELLED", result.errorCode);
            assertTrue(deadline.isTerminated());
            assertTrue(deadline.isCancelled());
            assertFalse(deadline.ensureActive());
        } finally {
            deadline.close();
        }
    }

    @Test
    public void replacingShortLinkParseTerminatesOldDeadlineAndDropsOldCallback()
            throws Exception {
        FakeHopFetcher hopFetcher = new FakeHopFetcher(PC_URL);
        DelayedAdapter adapter = new DelayedAdapter(1L);
        UnifiedParser parser = new UnifiedParser(hopFetcher, adapter);
        RequestDeadline firstDeadline = new RequestDeadline(3000L);
        RequestDeadline secondDeadline = new RequestDeadline(3000L);
        CountDownLatch firstCallback = new CountDownLatch(1);
        CountDownLatch secondCallback = new CountDownLatch(1);
        AtomicReference<ParserResult> secondResult = new AtomicReference<>();
        try {
            parser.parse(SHORT_URL, result -> firstCallback.countDown(), firstDeadline);
            assertTrue("旧短链重定向应已开始", hopFetcher.entered.await(2, TimeUnit.SECONDS));
            parser.parse(PC_URL, result -> {
                secondResult.set(result);
                secondCallback.countDown();
            }, secondDeadline);
            assertTrue("替换短链解析必须终止旧 Deadline", firstDeadline.isTerminated());
            assertTrue(firstDeadline.isCancelled());
            hopFetcher.release.countDown();
            assertTrue(secondCallback.await(2, TimeUnit.SECONDS));
            assertNotNull(secondResult.get());
            assertEquals("SYNTHETIC_DONE", secondResult.get().errorCode);
            assertEquals("旧短链回调不得送达", 1, firstCallback.getCount());
            assertSame(secondDeadline, adapter.receivedDeadline.get());
            assertFalse("新解析的 Deadline 必须保持可用", secondDeadline.isCancelled());
        } finally {
            hopFetcher.release.countDown();
            parser.cancel();
            firstDeadline.close();
            secondDeadline.close();
        }
    }

    @Test
    public void unifiedParserAndRealKuaishouAdapterDoNotDeadlockWhenNewParseReplacesCallback()
            throws Exception {
        KuaishouNetworkClient network = new KuaishouNetworkClient(
                KuaishouTestSupport.syntheticClient(chain -> KuaishouTestSupport.html(
                        chain.request(), 200, KuaishouTestSupport.pcVideoHtml())),
                new KuaishouBoundedDns(), 0L);
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        UnifiedParser parser = new UnifiedParser(adapter);
        RequestDeadline firstDeadline = new RequestDeadline(3000L);
        RequestDeadline secondDeadline = new RequestDeadline(3000L);
        CountDownLatch firstCallbackEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstCallback = new CountDownLatch(1);
        CountDownLatch firstCallbackReturned = new CountDownLatch(1);
        CountDownLatch secondCallback = new CountDownLatch(1);
        AtomicInteger firstCallbacks = new AtomicInteger();
        AtomicReference<ParserResult> secondResult = new AtomicReference<>();
        try {
            parser.parse(PC_URL, result -> {
                firstCallbacks.incrementAndGet();
                firstCallbackEntered.countDown();
                try {
                    releaseFirstCallback.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                } finally {
                    firstCallbackReturned.countDown();
                }
            }, firstDeadline);
            assertTrue("旧回调应已进入", firstCallbackEntered.await(2, TimeUnit.SECONDS));

            // 回调阻塞期间触发新 parse：旧 Adapter 锁已释放，不应形成 AB/BA 死锁。
            parser.parse(PC_URL, result -> {
                secondResult.set(result);
                secondCallback.countDown();
            }, secondDeadline);
            assertTrue("新 parse 必须终止旧 Deadline", firstDeadline.isTerminated());
            releaseFirstCallback.countDown();
            assertTrue(firstCallbackReturned.await(2, TimeUnit.SECONDS));
            assertTrue(secondCallback.await(2, TimeUnit.SECONDS));
            assertNotNull(secondResult.get());
            assertTrue("新解析应成功: " + secondResult.get().errorCode, secondResult.get().success);
            assertEquals("旧回调只允许投递一次", 1, firstCallbacks.get());
            assertFalse("新 Deadline 不得被旧任务误终止", secondDeadline.isCancelled());
        } finally {
            releaseFirstCallback.countDown();
            parser.cancel();
            firstDeadline.close();
            secondDeadline.close();
        }
    }
}
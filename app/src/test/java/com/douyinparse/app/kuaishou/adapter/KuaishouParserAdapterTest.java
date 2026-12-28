package com.douyinparse.app.kuaishou.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.KuaishouTestSupport;
import com.douyinparse.app.kuaishou.network.KuaishouBoundedDns;
import com.douyinparse.app.kuaishou.network.KuaishouNetworkClient;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouParserAdapterTest {

    private static final String PC_USER_URL = KuaishouTestSupport.PC_URL
            + "?userId=" + KuaishouTestSupport.AUTHOR_ID;

    private static final class Outcome {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<ParserResult> result = new AtomicReference<>();
        final AtomicInteger callbacks = new AtomicInteger();

        void onResult(ParserResult value) {
            callbacks.incrementAndGet();
            result.set(value);
            latch.countDown();
        }

        ParserResult await() throws InterruptedException {
            assertTrue("等待适配器结果超时", latch.await(5, TimeUnit.SECONDS));
            assertNotNull(result.get());
            return result.get();
        }
    }

    private static KuaishouNetworkClient client(Interceptor interceptor) {
        OkHttpClient ok = KuaishouTestSupport.syntheticClient(interceptor);
        return new KuaishouNetworkClient(ok, new KuaishouBoundedDns(), 0L);
    }

    private static ParserResult parse(KuaishouParserAdapter adapter, String url,
                                      RequestDeadline deadline) throws InterruptedException {
        Outcome outcome = new Outcome();
        adapter.parse(url, outcome::onResult, deadline);
        ParserResult result = outcome.await();
        assertEquals("必须只回调一次", 1, outcome.callbacks.get());
        return result;
    }

    @Test
    public void supportsOnlyTrustedKuaishouLinks() {
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(
                client(chain -> KuaishouTestSupport.html(chain.request(), 200, "")), () -> "");
        assertTrue(adapter.supports(KuaishouTestSupport.PC_URL));
        assertTrue(adapter.supports(KuaishouTestSupport.APP_URL));
        assertTrue(adapter.supports("https://v.kuaishou.com/Abcd1234"));
        assertFalse(adapter.supports("https://www.douyin.com/video/7410000000000000001"));
        assertFalse(adapter.supports("https://evil.kuaishou.com/short-video/123456789012345678"));
        assertFalse(adapter.supports("https://unknown.chenzhongtech.com/fw/photo/123456789012345678"));
        assertFalse(adapter.supports("https://www.kuaishou.com/profile/123456789"));
    }

    @Test
    public void pcVideoSuccessWithExactTrustedHostKeepsCookieAndUsesSingleRequest()
            throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            requests.add(chain.request());
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network,
                () -> "did=web_secret; kuaishou.server.web_st=token_secret",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, KuaishouTestSupport.PC_URL, deadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals(PlatformType.KUAISHOU, result.platformType);
            UnifiedParseResult data = result.data;
            assertNotNull(data.kuaishouData);
            assertEquals(1, data.videos.size());
            assertEquals(KuaishouTestSupport.MEDIA_URL, data.videos.get(0).url);
            assertEquals(1, requests.size());
            assertEquals(KuaishouTestSupport.PC_URL, requests.get(0).url().toString());
            assertEquals("did=web_secret; kuaishou.server.web_st=token_secret",
                    requests.get(0).header("Cookie"));
            assertFalse(String.valueOf(data.kuaishouData.detailJson).contains("web_secret"));
            assertFalse(String.valueOf(data.kuaishouData.detailJson).contains("token_secret"));
            assertTrue("适配器不得自行关闭调用方共享 deadline", deadline.ensureActive());
        } finally {
            deadline.close();
        }
    }

    @Test
    public void productionPolicyParsesRealStructureVideoThroughAdapterAndKeepsCookieOutOfResult()
            throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            requests.add(chain.request());
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoRealStructureHtml());
        });
        KuaishouParserAdapter.CookieSource cookieSource =
                () -> "did=COOKIE_SECRET; kuaishou.server.web_st=TOKEN_SECRET";
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, cookieSource);
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, KuaishouTestSupport.REAL_PC_URL, deadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertNotNull(result.data);
            assertNotNull(result.data.kuaishouData);
            assertEquals(1, result.data.videos.size());
            assertEquals(KuaishouTestSupport.REAL_PC_HOST,
                    java.net.URI.create(result.data.videos.get(0).url).getHost());
            assertEquals(1, requests.size());
            // 真实样本是字母数字混合 App token，规范化详情页属于 App 分享页 Host，
            // Cookie 只允许发送到 www.kuaishou.com / kuaishou.com，因此这里必须不携带 Cookie。
            assertEquals("v.m.chenzhongtech.com", requests.get(0).url().host());
            assertNull("Cookie 不得发送到 App 分享页 Host", requests.get(0).header("Cookie"));
            String visibleResult = String.valueOf(result.data.kuaishouData.detailJson)
                    + String.valueOf(result.data.extras);
            assertFalse(visibleResult.contains("COOKIE_SECRET"));
            assertFalse(visibleResult.contains("TOKEN_SECRET"));
            assertFalse(visibleResult.contains("TOP_SECRET"));
        } finally {
            deadline.close();
        }
    }

    @Test
    public void productionPolicyParsesRealStructureSingleAndGalleryThroughAdapter() throws Exception {
        String appSingleUrl = "https://v.m.chenzhongtech.com/fw/photo/"
                + KuaishouTestSupport.REAL_SINGLE_WORK_ID;
        KuaishouNetworkClient singleNetwork = client(chain -> KuaishouTestSupport.html(
                chain.request(), 200, KuaishouTestSupport.appSingleRealStructureHtml()));
        KuaishouParserAdapter singleAdapter = new KuaishouParserAdapter(singleNetwork, () -> "");
        RequestDeadline singleDeadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(singleAdapter, appSingleUrl, singleDeadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals(1, result.data.images.size());
            assertEquals("p2.a.yximgs.com",
                    java.net.URI.create(result.data.images.get(0).url).getHost());
        } finally {
            singleDeadline.close();
        }

        KuaishouNetworkClient galleryNetwork = client(chain -> KuaishouTestSupport.html(
                chain.request(), 200, KuaishouTestSupport.appGalleryRealStructureHtml()));
        KuaishouParserAdapter galleryAdapter = new KuaishouParserAdapter(galleryNetwork, () -> "");
        RequestDeadline galleryDeadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(galleryAdapter, KuaishouTestSupport.REAL_GALLERY_URL,
                    galleryDeadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals(3, result.data.images.size());
            for (int i = 0; i < 3; i++) {
                assertEquals("p2.a.yximgs.com",
                        java.net.URI.create(result.data.images.get(i).url).getHost());
                assertTrue(result.data.images.get(i).url.endsWith("/upic/gallery/" + (i + 1) + ".jpg"));
            }
        } finally {
            galleryDeadline.close();
        }
    }

    @Test
    public void productionEmptyMediaTrustFailsClosedAndDoesNotReturnResult()
            throws Exception {
        List<String> urls = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            urls.add(chain.request().url().toString());
            if (chain.request().url().host().equals("www.kuaishou.com")) {
                return KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.pcVideoHtml());
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.appSingleImageHtml());
        });
        // 生产构造：媒体信任集合来自 KuaishouHostPolicy.MEDIA_TRUSTED（空集）。
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "");
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, PC_USER_URL, deadline);
            assertFalse(result.success);
            assertEquals("KUAISHOU_MEDIA_UNTRUSTED", result.errorCode);
            assertEquals(2, urls.size());
            assertEquals(KuaishouTestSupport.PC_URL, urls.get(0));
            assertTrue(urls.get(1).startsWith(KuaishouTestSupport.APP_URL + "?userId="));
        } finally {
            deadline.close();
        }
    }

    @Test
    public void pcNoMediaFallsBackToAppSingleImageWithExactTrustedHost() throws Exception {
        List<String> urls = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            urls.add(chain.request().url().toString());
            if (chain.request().url().host().equals("www.kuaishou.com")) {
                return KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.pcNoMediaHtml());
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.appSingleImageHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, PC_USER_URL, deadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals(1, result.data.images.size());
            assertEquals(KuaishouTestSupport.MEDIA_URL, result.data.images.get(0).url);
            assertEquals(2, urls.size());
            assertEquals(KuaishouTestSupport.PC_URL, urls.get(0));
            assertTrue(urls.get(1).startsWith(KuaishouTestSupport.APP_URL + "?userId="));
        } finally {
            deadline.close();
        }
    }

    @Test
    public void appLinkNoMediaFallsBackOnceToCanonicalPcPage() throws Exception {
        List<String> urls = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            urls.add(chain.request().url().toString());
            if (chain.request().url().host().equals("v.m.chenzhongtech.com")) {
                return KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.appNoMediaHtml());
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, KuaishouTestSupport.APP_URL, deadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals(2, urls.size());
            assertEquals(KuaishouTestSupport.APP_URL, urls.get(0));
            assertEquals(KuaishouTestSupport.PC_URL, urls.get(1));
        } finally {
            deadline.close();
        }
    }

    @Test
    public void transient5xxAndNetworkErrorRetryAtMostOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            if (calls.incrementAndGet() == 1) {
                return KuaishouTestSupport.errorHtml(chain.request(), 502, "bad gateway");
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, KuaishouTestSupport.PC_URL, deadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals("瞬时 5xx 只允许重试一次", 2, calls.get());
        } finally {
            deadline.close();
        }

        AtomicInteger networkCalls = new AtomicInteger();
        KuaishouNetworkClient networkRetry = client(chain -> {
            if (networkCalls.incrementAndGet() == 1) {
                throw new IOException("synthetic reset");
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter networkAdapter = new KuaishouParserAdapter(networkRetry, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline2 = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(networkAdapter, KuaishouTestSupport.PC_URL, deadline2);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals("网络瞬时错误只允许重试一次", 2, networkCalls.get());
        } finally {
            deadline2.close();
        }

        AtomicInteger exhaustedCalls = new AtomicInteger();
        KuaishouNetworkClient exhausted = client(chain -> {
            exhaustedCalls.incrementAndGet();
            return KuaishouTestSupport.errorHtml(chain.request(), 503, "unavailable");
        });
        KuaishouParserAdapter exhaustedAdapter = new KuaishouParserAdapter(exhausted, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline3 = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(exhaustedAdapter, KuaishouTestSupport.PC_URL, deadline3);
            assertFalse(result.success);
            assertEquals("KUAISHOU_NETWORK_ERROR", result.errorCode);
            assertEquals(503, result.httpStatus);
            assertEquals("重试后仍 5xx 不得继续重试或回退", 2, exhaustedCalls.get());
        } finally {
            deadline3.close();
        }
    }

    @Test
    public void missingExpiredOrCancelledDeadlineFailsClosedWithoutNetwork()
            throws Exception {
        AtomicInteger requests = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            requests.incrementAndGet();
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));

        Outcome noDeadline = new Outcome();
        adapter.parse(KuaishouTestSupport.PC_URL, noDeadline::onResult);
        ParserResult missing = noDeadline.await();
        assertFalse(missing.success);
        assertEquals("KUAISHOU_DEADLINE_MISSING", missing.errorCode);
        assertEquals("TIMEOUT", missing.errorCategory);

        RequestDeadline expired = new RequestDeadline(1L);
        TimeUnit.MILLISECONDS.sleep(30L);
        ParserResult timeout = parse(adapter, KuaishouTestSupport.PC_URL, expired);
        assertFalse(timeout.success);
        assertEquals("PARSE_TIMEOUT", timeout.errorCode);
        assertEquals("TIMEOUT", timeout.errorCategory);
        expired.close();

        RequestDeadline cancelled = new RequestDeadline(3000L);
        cancelled.cancel();
        ParserResult cancelResult = parse(adapter, KuaishouTestSupport.PC_URL, cancelled);
        assertFalse(cancelResult.success);
        assertEquals("PARSE_CANCELLED", cancelResult.errorCode);
        assertEquals("CANCELLED", cancelResult.errorCategory);
        cancelled.close();
        assertEquals("deadline 不可用时不得发起任何网络请求", 0, requests.get());
    }

    @Test
    public void cancellationDuringFirstTransientFailureBlocksRetryAndFallback()
            throws Exception {
        List<String> urls = new ArrayList<>();
        AtomicReference<RequestDeadline> deadlineRef = new AtomicReference<>();
        KuaishouNetworkClient network = client(chain -> {
            urls.add(chain.request().url().toString());
            RequestDeadline deadline = deadlineRef.get();
            if (deadline != null) {
                deadline.cancel();
            }
            return KuaishouTestSupport.errorHtml(chain.request(), 503, "unavailable");
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        deadlineRef.set(deadline);
        try {
            ParserResult result = parse(adapter, KuaishouTestSupport.PC_URL, deadline);
            assertFalse(result.success);
            assertEquals("PARSE_CANCELLED", result.errorCode);
            assertEquals("取消后不得重试或请求回退地址", 1, urls.size());
        } finally {
            deadline.close();
        }
    }

    @Test
    public void newerParseCancelsEarlierInFlightRequestAndOnlyLatestCallbacks() throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            if (calls.incrementAndGet() == 1) {
                firstEntered.countDown();
                try {
                    releaseFirst.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline firstDeadline = new RequestDeadline(5000L);
        RequestDeadline secondDeadline = new RequestDeadline(5000L);
        Outcome first = new Outcome();
        Outcome second = new Outcome();
        try {
            adapter.parse(KuaishouTestSupport.PC_URL, first::onResult, firstDeadline);
            assertTrue(firstEntered.await(3, TimeUnit.SECONDS));
            adapter.parse(KuaishouTestSupport.PC_URL, second::onResult, secondDeadline);
            ParserResult result = second.await();
            assertTrue("result=" + result.errorCode, result.success);
            assertFalse("旧请求取消后不得回调", first.latch.await(300, TimeUnit.MILLISECONDS));
            assertEquals(0, first.callbacks.get());
            assertEquals(1, second.callbacks.get());
            assertTrue("新请求必须实际执行", calls.get() >= 2);
        } finally {
            releaseFirst.countDown();
            firstDeadline.close();
            secondDeadline.close();
        }
    }

    @Test
    public void callbackRunsOutsideAdapterLockAndCancelDuringCallbackDoesNotBlock()
            throws Exception {
        AtomicInteger networkCalls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            networkCalls.incrementAndGet();
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        CountDownLatch callbackReturned = new CountDownLatch(1);
        AtomicInteger callbacks = new AtomicInteger();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            adapter.parse(KuaishouTestSupport.PC_URL, result -> {
                callbacks.incrementAndGet();
                callbackEntered.countDown();
                try {
                    releaseCallback.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                } finally {
                    callbackReturned.countDown();
                }
            }, deadline);
            assertTrue("回调应已开始", callbackEntered.await(3, TimeUnit.SECONDS));
            Future<?> cancelFuture = pool.submit(adapter::cancel);
            // 若回调仍在 Adapter 锁内执行，cancel() 会被阻塞并在此超时失败。
            cancelFuture.get(1, TimeUnit.SECONDS);
            assertTrue(deadline.isTerminated());
            releaseCallback.countDown();
            assertTrue(callbackReturned.await(2, TimeUnit.SECONDS));
            assertEquals(1, callbacks.get());
            assertEquals(1, networkCalls.get());
        } finally {
            releaseCallback.countDown();
            adapter.cancel();
            pool.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void callbackTriggeringNewParseOnSameWorkerDoesNotSelfInterrupt()
            throws Exception {
        AtomicInteger networkCalls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            networkCalls.incrementAndGet();
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline firstDeadline = new RequestDeadline(3000L);
        RequestDeadline secondDeadline = new RequestDeadline(3000L);
        Outcome second = new Outcome();
        AtomicInteger firstCallbacks = new AtomicInteger();
        CountDownLatch firstReturned = new CountDownLatch(1);
        try {
            adapter.parse(KuaishouTestSupport.PC_URL, result -> {
                firstCallbacks.incrementAndGet();
                adapter.parse(KuaishouTestSupport.PC_URL, second::onResult, secondDeadline);
                firstReturned.countDown();
            }, firstDeadline);
            assertTrue(firstReturned.await(3, TimeUnit.SECONDS));
            ParserResult secondResult = second.await();
            assertTrue("result=" + secondResult.errorCode, secondResult.success);
            assertTrue(firstDeadline.isTerminated());
            assertEquals(1, firstCallbacks.get());
            assertEquals(1, second.callbacks.get());
            assertEquals(2, networkCalls.get());
        } finally {
            adapter.cancel();
            firstDeadline.close();
            secondDeadline.close();
        }
    }

    @Test
    public void boundedQueueRejectsOverflowWithExplicitBusyError() throws Exception {
        AtomicInteger networkCalls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            networkCalls.incrementAndGet();
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        ThreadPoolExecutor executor = adapter.executorForTest();
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            executor.submit(() -> {
                blockerEntered.countDown();
                try {
                    releaseBlocker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });
            assertTrue(blockerEntered.await(2, TimeUnit.SECONDS));
            executor.submit(() -> {
            });
            assertEquals("测试前置：队列容量应为 1 且已填满", 1, executor.getQueue().size());
            assertEquals(0, executor.getQueue().remainingCapacity());

            Outcome outcome = new Outcome();
            adapter.parse(KuaishouTestSupport.PC_URL, outcome::onResult, deadline);
            ParserResult result = outcome.await();
            assertFalse(result.success);
            assertEquals(KuaishouParserAdapter.ERR_ADAPTER_QUEUE_FULL, result.errorCode);
            assertEquals("BUSY", result.errorCategory);
            assertEquals(1, outcome.callbacks.get());
            assertEquals("队列满载时不得发起任何网络请求", 0, networkCalls.get());
        } finally {
            releaseBlocker.countDown();
            adapter.cancel();
            deadline.close();
        }
    }

    @Test
    public void cancelRemovesQueuedTaskFromBoundedExecutorBeforeItRuns() throws Exception {
        AtomicInteger networkCalls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            networkCalls.incrementAndGet();
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        ThreadPoolExecutor executor = adapter.executorForTest();
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        CountDownLatch probeRan = new CountDownLatch(1);
        RequestDeadline deadline = new RequestDeadline(3000L);
        Outcome outcome = new Outcome();
        try {
            executor.submit(() -> {
                blockerEntered.countDown();
                try {
                    releaseBlocker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });
            assertTrue(blockerEntered.await(2, TimeUnit.SECONDS));
            adapter.parse(KuaishouTestSupport.PC_URL, outcome::onResult, deadline);
            assertEquals(1, executor.getQueue().size());
            adapter.cancel();
            assertTrue("取消后排队任务必须立即从队列移除", executor.getQueue().isEmpty());
            assertTrue(deadline.isTerminated());

            // 用探针任务保证 worker 已恢复运行并跳过被取消的排队任务。
            executor.submit(probeRan::countDown);
            releaseBlocker.countDown();
            assertTrue(probeRan.await(2, TimeUnit.SECONDS));
            assertEquals("被取消的排队任务不得发起网络请求", 0, networkCalls.get());
            assertEquals(0, outcome.callbacks.get());
        } finally {
            releaseBlocker.countDown();
            adapter.cancel();
            executor.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void generationReplacedAfterUnlockBeforeCallbackDropsStaleResult() throws Exception {
        KuaishouNetworkClient network = client(chain -> KuaishouTestSupport.html(
                chain.request(), 200, KuaishouTestSupport.pcVideoHtml()));
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        CountDownLatch hookEntered = new CountDownLatch(1);
        CountDownLatch releaseHook = new CountDownLatch(1);
        CountDownLatch hookReturned = new CountDownLatch(1);
        adapter.setBeforeCallbackHookForTest(() -> {
            hookEntered.countDown();
            try {
                releaseHook.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            } finally {
                hookReturned.countDown();
            }
        });
        RequestDeadline deadline = new RequestDeadline(3000L);
        Outcome outcome = new Outcome();
        try {
            adapter.parse(KuaishouTestSupport.PC_URL, outcome::onResult, deadline);
            assertTrue("回调前窗口应已到达", hookEntered.await(3, TimeUnit.SECONDS));
            // 释放 Adapter 锁后、实际回调前更新 generation：取消不得阻塞且结果必须丢弃。
            adapter.cancel();
            assertTrue(deadline.isTerminated());
            releaseHook.countDown();
            assertTrue(hookReturned.await(2, TimeUnit.SECONDS));
            CountDownLatch workerPassed = new CountDownLatch(1);
            adapter.executorForTest().submit(workerPassed::countDown);
            assertTrue(workerPassed.await(2, TimeUnit.SECONDS));
            assertEquals(0, outcome.callbacks.get());
            assertEquals(1, outcome.latch.getCount());
        } finally {
            releaseHook.countDown();
            adapter.setBeforeCallbackHookForTest(null);
            adapter.cancel();
            deadline.close();
        }
    }

    @Test
    public void queuedOldGenerationNeverInitiatesCallAfterReplacement() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            calls.incrementAndGet();
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        ThreadPoolExecutor executor = adapter.executorForTest();
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        RequestDeadline firstDeadline = new RequestDeadline(3000L);
        RequestDeadline secondDeadline = new RequestDeadline(3000L);
        Outcome first = new Outcome();
        Outcome second = new Outcome();
        try {
            executor.submit(() -> {
                blockerEntered.countDown();
                try {
                    releaseBlocker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });
            assertTrue(blockerEntered.await(2, TimeUnit.SECONDS));
            adapter.parse(KuaishouTestSupport.PC_URL, first::onResult, firstDeadline);
            assertEquals(1, executor.getQueue().size());
            adapter.parse(KuaishouTestSupport.PC_URL, second::onResult, secondDeadline);
            assertTrue(firstDeadline.isTerminated());
            assertTrue(firstDeadline.isCancelled());
            releaseBlocker.countDown();
            ParserResult result = second.await();
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals("旧排队任务不得发起网络 Call", 1, calls.get());
            assertEquals(0, first.callbacks.get());
            assertEquals(1, second.callbacks.get());
        } finally {
            releaseBlocker.countDown();
            adapter.cancel();
            executor.shutdownNow();
            firstDeadline.close();
            secondDeadline.close();
        }
    }

    @Test
    public void replacedGenerationCannotRetryOrFallbackAndOnlyLatestCallbacks()
            throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            if (calls.incrementAndGet() == 1) {
                firstEntered.countDown();
                while (releaseFirst.getCount() > 0) {
                    try {
                        releaseFirst.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        // 模拟旧页面响应不可被中断；仍必须由 generation/deadline 阻断重试与回退。
                    }
                }
                return KuaishouTestSupport.errorHtml(chain.request(), 503, "unavailable");
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline firstDeadline = new RequestDeadline(5000L);
        RequestDeadline secondDeadline = new RequestDeadline(5000L);
        Outcome first = new Outcome();
        Outcome second = new Outcome();
        try {
            adapter.parse(KuaishouTestSupport.PC_URL, first::onResult, firstDeadline);
            assertTrue(firstEntered.await(3, TimeUnit.SECONDS));
            adapter.parse(KuaishouTestSupport.PC_URL, second::onResult, secondDeadline);
            assertTrue("新 generation 必须终止旧 Deadline", firstDeadline.isTerminated());
            assertTrue(firstDeadline.isCancelled());
            releaseFirst.countDown();

            ParserResult latest = second.await();
            assertTrue("result=" + latest.errorCode, latest.success);
            assertEquals("旧请求不得重试或回退；只允许旧请求 + 新请求各一次", 2, calls.get());
            assertEquals(0, first.callbacks.get());
            assertEquals(1, second.callbacks.get());
        } finally {
            releaseFirst.countDown();
            adapter.cancel();
            firstDeadline.close();
            secondDeadline.close();
        }
    }

    @Test
    public void pcToAppFallbackSendsCookieOnlyToCookieHost() throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            requests.add(chain.request());
            if (chain.request().url().host().equals("www.kuaishou.com")) {
                return KuaishouTestSupport.html(chain.request(), 200,
                        KuaishouTestSupport.pcNoMediaHtml());
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.appSingleImageHtml());
        });
        String cookie = "did=web_secret; kuaishou.server.web_st=token_secret";
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> cookie,
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        try {
            ParserResult result = parse(adapter, PC_USER_URL, deadline);
            assertTrue("result=" + result.errorCode, result.success);
            assertEquals(2, requests.size());
            assertEquals("www.kuaishou.com", requests.get(0).url().host());
            assertEquals(cookie, requests.get(0).header("Cookie"));
            assertEquals("v.m.chenzhongtech.com", requests.get(1).url().host());
            assertNull("PC/App 回退重定向到 App Host 不得携带 PC Cookie",
                    requests.get(1).header("Cookie"));
        } finally {
            deadline.close();
        }
    }

    @Test
    public void cancellationDuringNoMediaPageBlocksPcToAppFallback() throws Exception {
        AtomicReference<RequestDeadline> deadlineRef = new AtomicReference<>();
        List<String> urls = new CopyOnWriteArrayList<>();
        KuaishouNetworkClient network = client(chain -> {
            urls.add(chain.request().url().toString());
            RequestDeadline deadline = deadlineRef.get();
            if (deadline != null) {
                deadline.cancel();
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcNoMediaHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        deadlineRef.set(deadline);
        try {
            ParserResult result = parse(adapter, PC_USER_URL, deadline);
            assertFalse(result.success);
            assertEquals("PARSE_CANCELLED", result.errorCode);
            assertEquals("取消后不得请求 PC/App 回退地址", 1, urls.size());
        } finally {
            deadline.close();
        }
    }

    @Test
    public void adapterCancelCancelsActiveCallAndDeliversNoSuccess() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        KuaishouNetworkClient network = client(chain -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
            return KuaishouTestSupport.html(chain.request(), 200,
                    KuaishouTestSupport.pcVideoHtml());
        });
        KuaishouParserAdapter adapter = new KuaishouParserAdapter(network, () -> "",
                Collections.singleton(KuaishouTestSupport.TRUSTED_MEDIA_HOST));
        RequestDeadline deadline = new RequestDeadline(3000L);
        Outcome outcome = new Outcome();
        try {
            adapter.parse(KuaishouTestSupport.PC_URL, outcome::onResult, deadline);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            adapter.cancel();
            assertFalse("取消后不得回调成功", outcome.latch.await(300, TimeUnit.MILLISECONDS));
            assertEquals(0, outcome.callbacks.get());
        } finally {
            release.countDown();
            deadline.close();
        }
    }
}
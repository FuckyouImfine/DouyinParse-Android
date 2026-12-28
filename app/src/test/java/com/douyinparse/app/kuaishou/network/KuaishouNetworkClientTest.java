package com.douyinparse.app.kuaishou.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.security.NetworkAddressPolicy;
import com.douyinparse.app.kuaishou.KuaishouTestSupport;
import com.douyinparse.app.kuaishou.parser.KuaishouException;

import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class KuaishouNetworkClientTest {

    private static KuaishouNetworkClient client(okhttp3.Interceptor interceptor) {
        return new KuaishouNetworkClient(KuaishouTestSupport.syntheticClient(interceptor),
                new KuaishouBoundedDns(), 0L);
    }

    @Test
    public void cookieOnlySentToExactSendHostsAndHeadersRebuiltPerHop() throws Exception {
        List<Request> requests = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        KuaishouNetworkClient network = client(chain -> {
            Request request = chain.request();
            requests.add(request);
            int index = calls.getAndIncrement();
            if (index == 0) {
                return KuaishouTestSupport.redirect(request, 302,
                        "https://v.m.chenzhongtech.com/fw/photo/"
                                + KuaishouTestSupport.WORK_ID + "?userId="
                                + KuaishouTestSupport.AUTHOR_ID);
            }
            return KuaishouTestSupport.html(request, 200, "<html>ok</html>");
        });
        RequestDeadline deadline = new RequestDeadline(5000);
        try {
            KuaishouNetworkClient.Page page = network.fetchPage(
                    KuaishouTestSupport.PC_URL, "did=secret; kpf=token", deadline);
            assertNotNull(page);
            assertEquals(2, requests.size());
            Request first = requests.get(0);
            assertEquals("www.kuaishou.com", first.url().host());
            assertEquals("did=secret; kpf=token", first.header("Cookie"));
            assertEquals("https://www.kuaishou.com/", first.header("Referer"));
            assertNotNull(first.header("User-Agent"));
            assertEquals("text/html,application/xhtml+xml", first.header("Accept"));
            assertEquals("zh-CN,zh;q=0.9", first.header("Accept-Language"));

            Request second = requests.get(1);
            assertEquals("v.m.chenzhongtech.com", second.url().host());
            assertNull("跨 host 重定向不得携带 Cookie", second.header("Cookie"));
            assertEquals("https://www.kuaishou.com/", second.header("Referer"));
            assertEquals("text/html,application/xhtml+xml,application/xml;q=0.9,"
                            + "image/avif,image/webp,image/apng,*/*;q=0.8,"
                            + "application/signed-exchange;v=b3;q=0.7",
                    second.header("Accept"));
        } finally {
            deadline.close();
        }

        List<Request> cnRequests = new ArrayList<>();
        KuaishouNetworkClient cnClient = client(chain -> {
            cnRequests.add(chain.request());
            return KuaishouTestSupport.html(chain.request(), 200, "<html>cn</html>");
        });
        RequestDeadline cnDeadline = new RequestDeadline(5000);
        try {
            cnClient.fetchPage("https://www.kuaishou.cn/short-video/"
                    + KuaishouTestSupport.WORK_ID, "did=secret", cnDeadline);
            assertEquals(1, cnRequests.size());
            assertEquals("www.kuaishou.cn", cnRequests.get(0).url().host());
            assertNull("kuaishou.cn 不在精确发送 Host 集合中，不得发送 Cookie",
                    cnRequests.get(0).header("Cookie"));
        } finally {
            cnDeadline.close();
        }
    }

    @Test
    public void rejectsUnconfirmedPageHostsAndUntrustedRedirectTargets() throws Exception {
        KuaishouNetworkClient noCallClient = client(chain -> {
            fail("未确认 Host 不应发起任何 Call");
            return KuaishouTestSupport.html(chain.request(), 500, "");
        });
        String[] hostileUrls = {
                "https://evil.kuaishou.com/short-video/" + KuaishouTestSupport.WORK_ID,
                "https://unknown.chenzhongtech.com/fw/photo/" + KuaishouTestSupport.WORK_ID,
                "https://kwimgs.com.evil.com/short-video/" + KuaishouTestSupport.WORK_ID,
                "https://evilkwimgs.com/short-video/" + KuaishouTestSupport.WORK_ID
        };
        for (String url : hostileUrls) {
            RequestDeadline deadline = new RequestDeadline(2000);
            try {
                noCallClient.fetchPage(url, "did=secret", deadline);
                fail("应拒绝未确认 Host: " + url);
            } catch (KuaishouException e) {
                assertEquals(KuaishouNetworkClient.ERR_UNTRUSTED_HOST, e.code);
            } finally {
                deadline.close();
            }
        }

        String[] redirects = {
                "https://evil.kuaishou.com/short-video/" + KuaishouTestSupport.WORK_ID,
                "https://unknown.chenzhongtech.com/fw/photo/" + KuaishouTestSupport.WORK_ID,
                "https://kwimgs.com.evil.com/short-video/" + KuaishouTestSupport.WORK_ID,
                "https://evilkwimgs.com/short-video/" + KuaishouTestSupport.WORK_ID,
                "https://www.kuaishou.com/profile/" + KuaishouTestSupport.WORK_ID,
                "https://www.kuaishou.com/short-video/223456789012345678",
                "https://v.kuaishou.com/abc123",
                "http://www.kuaishou.com/short-video/" + KuaishouTestSupport.WORK_ID
        };
        for (String location : redirects) {
            AtomicInteger requestCount = new AtomicInteger();
            KuaishouNetworkClient redirectClient = client(chain -> {
                requestCount.incrementAndGet();
                return KuaishouTestSupport.redirect(chain.request(), 302, location);
            });
            RequestDeadline deadline = new RequestDeadline(2000);
            try {
                redirectClient.fetchPage(KuaishouTestSupport.PC_URL, "did=secret", deadline);
                fail("应拒绝重定向目标: " + location);
            } catch (KuaishouException e) {
                assertEquals(KuaishouNetworkClient.ERR_REDIRECT_UNTRUSTED, e.code);
                assertEquals("不受信任跳转不得继续请求", 1, requestCount.get());
            } finally {
                deadline.close();
            }
        }
    }

    @Test
    public void redirectLoopAndInvalidLocationFailClosed() throws Exception {
        AtomicInteger loopCalls = new AtomicInteger();
        KuaishouNetworkClient loopClient = client(chain -> {
            loopCalls.incrementAndGet();
            return KuaishouTestSupport.redirect(chain.request(), 302,
                    KuaishouTestSupport.PC_URL);
        });
        RequestDeadline loopDeadline = new RequestDeadline(2000);
        try {
            loopClient.fetchPage(KuaishouTestSupport.PC_URL, "", loopDeadline);
            fail("应检测重定向循环");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_REDIRECT_LOOP, e.code);
            assertEquals(1, loopCalls.get());
        } finally {
            loopDeadline.close();
        }

        AtomicInteger invalidCalls = new AtomicInteger();
        KuaishouNetworkClient invalidClient = client(chain -> {
            invalidCalls.incrementAndGet();
            return KuaishouTestSupport.redirect(chain.request(), 302, "http://[::1");
        });
        RequestDeadline invalidDeadline = new RequestDeadline(2000);
        try {
            invalidClient.fetchPage(KuaishouTestSupport.PC_URL, "", invalidDeadline);
            fail("非法 Location 应失败");
        } catch (KuaishouException e) {
            assertTrue(KuaishouNetworkClient.ERR_REDIRECT_INVALID.equals(e.code)
                    || KuaishouNetworkClient.ERR_REDIRECT_UNTRUSTED.equals(e.code));
            assertEquals(1, invalidCalls.get());
        } finally {
            invalidDeadline.close();
        }
    }

    @Test
    public void responseBodyIsStreamedWithHardFourMiBLimit() throws Exception {
        KuaishouTestSupport.ChunkSource over = new KuaishouTestSupport.ChunkSource(
                KuaishouNetworkClient.MAX_RESPONSE_BYTES + 1024L * 1024L, 0L, null);
        KuaishouNetworkClient overClient = client(chain -> KuaishouTestSupport.streaming(
                chain.request(), 200, -1L, over));
        RequestDeadline overDeadline = new RequestDeadline(5000);
        try {
            overClient.fetchPage(KuaishouTestSupport.PC_URL, "", overDeadline);
            fail("超过 4 MiB 应中止");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_RESPONSE_TOO_LARGE, e.code);
            assertTrue("必须立即关闭响应体", over.closed);
            assertTrue("不得读完整个响应体，实际读取=" + over.emittedBytes,
                    over.emittedBytes < KuaishouNetworkClient.MAX_RESPONSE_BYTES + 64 * 1024);
            assertTrue("确实应读到上限附近，实际读取=" + over.emittedBytes,
                    over.emittedBytes >= KuaishouNetworkClient.MAX_RESPONSE_BYTES);
        } finally {
            overDeadline.close();
        }

        KuaishouTestSupport.ChunkSource declared = new KuaishouTestSupport.ChunkSource(
                KuaishouNetworkClient.MAX_RESPONSE_BYTES + 1L, 0L, null);
        KuaishouNetworkClient declaredClient = client(chain -> KuaishouTestSupport.streaming(
                chain.request(), 200, KuaishouNetworkClient.MAX_RESPONSE_BYTES + 1L, declared));
        RequestDeadline declaredDeadline = new RequestDeadline(5000);
        try {
            declaredClient.fetchPage(KuaishouTestSupport.PC_URL, "", declaredDeadline);
            fail("Content-Length 超过上限应提前拒绝");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_RESPONSE_TOO_LARGE, e.code);
            assertEquals("Content-Length 超限不得读取响应体", 0L, declared.emittedBytes);
            assertTrue(declared.closed);
        } finally {
            declaredDeadline.close();
        }

        KuaishouTestSupport.ChunkSource plusOne = new KuaishouTestSupport.ChunkSource(
                KuaishouNetworkClient.MAX_RESPONSE_BYTES + 1L, 0L, null);
        KuaishouNetworkClient plusOneClient = client(chain -> KuaishouTestSupport.streaming(
                chain.request(), 200, -1L, plusOne));
        RequestDeadline plusOneDeadline = new RequestDeadline(10000);
        try {
            plusOneClient.fetchPage(KuaishouTestSupport.PC_URL, "", plusOneDeadline);
            fail("超过 4 MiB 恰好 1 字节也应立即终止");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_RESPONSE_TOO_LARGE, e.code);
            assertEquals("必须只读到 4 MiB + 1 字节即终止",
                    KuaishouNetworkClient.MAX_RESPONSE_BYTES + 1L, plusOne.emittedBytes);
            assertTrue(plusOne.closed);
        } finally {
            plusOneDeadline.close();
        }

        KuaishouTestSupport.ChunkSource exact = new KuaishouTestSupport.ChunkSource(
                KuaishouNetworkClient.MAX_RESPONSE_BYTES, 0L, null);
        KuaishouNetworkClient exactClient = client(chain -> KuaishouTestSupport.streaming(
                chain.request(), 200, -1L, exact));
        RequestDeadline exactDeadline = new RequestDeadline(10000);
        try {
            KuaishouNetworkClient.Page page = exactClient.fetchPage(
                    KuaishouTestSupport.PC_URL, "", exactDeadline);
            assertEquals(KuaishouNetworkClient.MAX_RESPONSE_BYTES,
                    page.html.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            assertEquals(KuaishouNetworkClient.MAX_RESPONSE_BYTES, exact.emittedBytes);
            assertTrue(exact.closed);
        } finally {
            exactDeadline.close();
        }
    }

    @Test
    public void invalidContentTypeAndDeadlineDuringStreamingFailClosed() throws Exception {
        KuaishouTestSupport.ChunkSource notHtml = new KuaishouTestSupport.ChunkSource(
                1024L, 0L, null);
        KuaishouNetworkClient notHtmlClient = client(chain -> new Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200)
                .message("synthetic")
                .body(okhttp3.ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), -1L,
                        okio.Okio.buffer(notHtml)))
                .build());
        RequestDeadline notHtmlDeadline = new RequestDeadline(2000);
        try {
            notHtmlClient.fetchPage(KuaishouTestSupport.PC_URL, "", notHtmlDeadline);
            fail("非 HTML Content-Type 应失败");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_RESPONSE_INVALID, e.code);
            assertEquals("未通过 Content-Type 校验不得读取响应体", 0L, notHtml.emittedBytes);
            assertTrue(notHtml.closed);
        } finally {
            notHtmlDeadline.close();
        }

        KuaishouTestSupport.ChunkSource slow = new KuaishouTestSupport.ChunkSource(
                1024L * 1024L, 30L, null);
        KuaishouNetworkClient slowClient = client(chain -> KuaishouTestSupport.streaming(
                chain.request(), 200, -1L, slow));
        RequestDeadline shortDeadline = new RequestDeadline(150);
        long start = System.nanoTime();
        try {
            slowClient.fetchPage(KuaishouTestSupport.PC_URL, "", shortDeadline);
            fail("流式读取中 deadline 到期应中止");
        } catch (KuaishouException e) {
            assertTrue(KuaishouNetworkClient.ERR_TIMEOUT.equals(e.code)
                    || KuaishouNetworkClient.ERR_CANCELLED.equals(e.code));
            assertTrue("到期后不得读完剩余响应体", slow.emittedBytes < 1024L * 1024L);
            assertTrue(slow.closed);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue("应在 deadline 附近结束，实际=" + elapsedMs, elapsedMs < 1500);
        } finally {
            shortDeadline.close();
        }
    }

    @Test
    public void activeCallIsRegisteredAndCancelledOnDeadlineCancel() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Call> callRef = new AtomicReference<>();
        KuaishouNetworkClient network = client(chain -> {
            callRef.set(chain.call());
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new java.io.IOException("Canceled");
        });
        RequestDeadline deadline = new RequestDeadline(15000);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<KuaishouNetworkClient.Page> future = pool.submit(
                    () -> network.fetchPage(KuaishouTestSupport.PC_URL, "did=secret", deadline));
            assertTrue("请求应已进入 Call", entered.await(3, TimeUnit.SECONDS));
            Call call = callRef.get();
            assertNotNull(call);
            assertFalse(call.isCanceled());
            deadline.cancel();
            assertTrue("共享 deadline 取消必须取消已注册活动 Call", call.isCanceled());
            release.countDown();
            try {
                future.get(3, TimeUnit.SECONDS);
                fail("取消后不得返回成功或继续等待");
            } catch (java.util.concurrent.ExecutionException e) {
                assertTrue(e.getCause() instanceof KuaishouException);
                KuaishouException ke = (KuaishouException) e.getCause();
                assertEquals(KuaishouNetworkClient.ERR_CANCELLED, ke.code);
                assertEquals("CANCELLED", ke.category);
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void dnsBlockingIsBoundedAndDoesNotOccupyRequestThreadForever() throws Exception {
        CountDownLatch lookupEntered = new CountDownLatch(1);
        CountDownLatch releaseLookup = new CountDownLatch(1);
        NetworkAddressPolicy.Resolver blockingResolver = hostname -> {
            lookupEntered.countDown();
            try {
                releaseLookup.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new UnknownHostException("DNS_INTERRUPTED");
            }
            return new InetAddress[]{InetAddress.getByName("93.184.216.34")};
        };
        KuaishouBoundedDns boundedDns = new KuaishouBoundedDns(blockingResolver, 120L);
        // 不设置合成拦截器：让真实 OkHttp 在连接前调用被 per-call 绑定的 KuaishouBoundedDns。
        OkHttpClient bareClient = new OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .build();
        KuaishouNetworkClient network = new KuaishouNetworkClient(bareClient, boundedDns, 0L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        RequestDeadline first = new RequestDeadline(1500);
        RequestDeadline second = new RequestDeadline(1500);
        try {
            Future<KuaishouNetworkClient.Page> future = pool.submit(
                    () -> network.fetchPage(KuaishouTestSupport.PC_URL, "", first));
            assertTrue("OkHttp 应已调用有界 DNS", lookupEntered.await(3, TimeUnit.SECONDS));
            try {
                future.get(3, TimeUnit.SECONDS);
                fail("DNS 阻塞必须被有界超时中断等待");
            } catch (java.util.concurrent.ExecutionException e) {
                assertTrue(e.getCause() instanceof KuaishouException);
                KuaishouException ke = (KuaishouException) e.getCause();
                assertTrue("DNS 阻塞应映射为超时，实际=" + ke.code,
                        KuaishouNetworkClient.ERR_TIMEOUT.equals(ke.code)
                                || "TIMEOUT".equals(ke.category));
            }
            long secondStart = System.nanoTime();
            try {
                network.fetchPage(KuaishouTestSupport.PC_URL, "", second);
                fail("DNS worker 仍被占用时应 fail-fast");
            } catch (KuaishouException e) {
                assertTrue("DNS_BUSY 应 fail-fast 为超时，实际=" + e.code,
                        KuaishouNetworkClient.ERR_TIMEOUT.equals(e.code)
                                || "TIMEOUT".equals(e.category));
            }
            long secondMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - secondStart);
            assertTrue("DNS_BUSY 不得等待 15 秒或阻塞，实际=" + secondMs, secondMs < 800);
        } finally {
            releaseLookup.countDown();
            pool.shutdownNow();
            first.close();
            second.close();
            boundedDns.close();
        }
    }

    @Test
    public void rateSlotWaitConsumesDeadlineAndBlocksNextRequestAfterExpiry() throws Exception {
        assertEquals(1200L, KuaishouNetworkClient.MIN_REQUEST_INTERVAL_MS);
        AtomicInteger requestCount = new AtomicInteger();
        KuaishouNetworkClient network = new KuaishouNetworkClient(
                KuaishouTestSupport.syntheticClient(chain -> {
                    requestCount.incrementAndGet();
                    return KuaishouTestSupport.html(chain.request(), 200, "<html>ok</html>");
                }), new KuaishouBoundedDns(), 120L);
        RequestDeadline first = new RequestDeadline(2000);
        try {
            network.fetchPage(KuaishouTestSupport.PC_URL, "", first);
            assertEquals(1, requestCount.get());
        } finally {
            first.close();
        }
        RequestDeadline second = new RequestDeadline(60);
        long start = System.nanoTime();
        try {
            network.fetchPage(KuaishouTestSupport.PC_URL, "", second);
            fail("限速等待耗尽 deadline 后不得发起第二次请求");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_TIMEOUT, e.code);
            assertEquals("等待限速期间不得发起新请求", 1, requestCount.get());
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue("限速等待应受 deadline 约束，实际=" + elapsedMs, elapsedMs < 1000);
        } finally {
            second.close();
        }
    }

    @Test
    public void cancellationDuringStreamingReadStopsAndClosesBody() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        KuaishouTestSupport.ChunkSource body = new KuaishouTestSupport.ChunkSource(
                64L * 1024L, 0L, release, entered);
        AtomicReference<Call> callRef = new AtomicReference<>();
        KuaishouNetworkClient network = client(chain -> {
            callRef.set(chain.call());
            return KuaishouTestSupport.streaming(chain.request(), 200, -1L, body);
        });
        RequestDeadline deadline = new RequestDeadline(15_000L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<KuaishouNetworkClient.Page> future = pool.submit(
                    () -> network.fetchPage(KuaishouTestSupport.PC_URL, "", deadline));
            assertTrue("应进入响应体读取", entered.await(2, TimeUnit.SECONDS));
            Call call = callRef.get();
            assertNotNull(call);
            assertFalse(call.isCanceled());
            deadline.cancel();
            assertTrue(call.isCanceled());
            release.countDown();
            try {
                future.get(2, TimeUnit.SECONDS);
                fail("读取过程中取消不得成功");
            } catch (java.util.concurrent.ExecutionException e) {
                assertTrue(e.getCause() instanceof KuaishouException);
                KuaishouException ke = (KuaishouException) e.getCause();
                assertEquals(KuaishouNetworkClient.ERR_CANCELLED, ke.code);
                assertEquals("CANCELLED", ke.category);
            }
            assertTrue("取消后必须关闭响应体", body.closed);
            assertTrue("取消后不得继续读到响应末尾", body.emittedBytes < 64L * 1024L);
        } finally {
            release.countDown();
            pool.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void nonEmptyCookieNotSentForCurrentHostReturns401IsNotCookieInvalid()
            throws Exception {
        String[] noCookieHosts = {
                "https://www.kuaishou.cn/short-video/" + KuaishouTestSupport.WORK_ID,
                KuaishouTestSupport.APP_URL
        };
        for (String url : noCookieHosts) {
            List<Request> requests = new ArrayList<>();
            KuaishouNetworkClient network = client(chain -> {
                Request request = chain.request();
                requests.add(request);
                return KuaishouTestSupport.errorHtml(request, 401,
                        "<html>登录已过期，请重新登录</html>");
            });
            RequestDeadline deadline = new RequestDeadline(2000);
            try {
                network.fetchPage(url, "did=secret; kpf=token", deadline);
                fail("401 应失败");
            } catch (KuaishouException e) {
                assertEquals(1, requests.size());
                assertNull("当前 Host 不在 Cookie 发送集合中",
                        requests.get(0).header("Cookie"));
                assertEquals(KuaishouNetworkClient.ERR_ACCESS_RESTRICTED, e.code);
                assertEquals("ACCESS_RESTRICTED", e.category);
                assertFalse("当前请求未发送 Cookie，不得判定 Cookie 失效", e.cookieInvalid);
            } finally {
                deadline.close();
            }
        }
    }

    @Test
    public void classifiesRateLimitCookieInvalidNotFoundAndServerErrors() throws Exception {
        RequestDeadline d1 = new RequestDeadline(2000);
        KuaishouNetworkClient rateClient = client(chain -> new Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(429)
                .message("busy")
                .header("Retry-After", "3")
                .body(okhttp3.ResponseBody.create(
                        okhttp3.MediaType.parse("text/html"), "busy"))
                .build());
        try {
            rateClient.fetchPage(KuaishouTestSupport.PC_URL, "did=secret", d1);
            fail("429 应失败");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_RATE_LIMITED, e.code);
            assertEquals("RATE_LIMITED", e.category);
            assertEquals("3", e.retryAfter);
            assertTrue(e.rateLimited);
            assertEquals(429, e.httpStatus);
        } finally {
            d1.close();
        }

        RequestDeadline d2 = new RequestDeadline(2000);
        KuaishouNetworkClient authClient = client(chain -> KuaishouTestSupport.errorHtml(
                chain.request(), 401, "<html>登录已过期，请重新登录</html>"));
        try {
            authClient.fetchPage(KuaishouTestSupport.PC_URL, "did=secret", d2);
            fail("401 应失败");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_ACCESS_RESTRICTED, e.code);
            assertEquals("COOKIE_INVALID", e.category);
            assertTrue(e.cookieInvalid);
            assertEquals(401, e.httpStatus);
        } finally {
            d2.close();
        }

        RequestDeadline d3 = new RequestDeadline(2000);
        KuaishouNetworkClient captchaClient = client(chain -> KuaishouTestSupport.errorHtml(
                chain.request(), 403, "<html>请完成安全验证/滑块</html>"));
        try {
            captchaClient.fetchPage(KuaishouTestSupport.PC_URL, "did=secret", d3);
            fail("403 验证码应失败");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_ACCESS_RESTRICTED, e.code);
            assertEquals("ACCESS_RESTRICTED", e.category);
            assertFalse(e.cookieInvalid);
        } finally {
            d3.close();
        }

        RequestDeadline d4 = new RequestDeadline(2000);
        KuaishouNetworkClient notFoundClient = client(chain -> KuaishouTestSupport.errorHtml(
                chain.request(), 404, "not found"));
        try {
            notFoundClient.fetchPage(KuaishouTestSupport.PC_URL, "", d4);
            fail("404 应失败");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_HTTP_NOT_FOUND, e.code);
            assertEquals("HTTP_NOT_FOUND", e.category);
            assertEquals(404, e.httpStatus);
        } finally {
            d4.close();
        }

        RequestDeadline d5 = new RequestDeadline(2000);
        KuaishouNetworkClient serverErrorClient = client(chain -> KuaishouTestSupport.errorHtml(
                chain.request(), 502, "bad gateway"));
        try {
            serverErrorClient.fetchPage(KuaishouTestSupport.PC_URL, "", d5);
            fail("5xx 应失败");
        } catch (KuaishouException e) {
            assertEquals(KuaishouNetworkClient.ERR_NETWORK_ERROR, e.code);
            assertEquals("NETWORK", e.category);
            assertEquals(502, e.httpStatus);
        } finally {
            d5.close();
        }
    }
}
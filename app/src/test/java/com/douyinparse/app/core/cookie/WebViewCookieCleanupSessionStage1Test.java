package com.douyinparse.app.core.cookie;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Stage 1B：P1-02 清理状态机的显式状态、flush 竞态与监听器异常隔离。 */
public class WebViewCookieCleanupSessionStage1Test {

    private static List<WebViewCookieCleanupSession.Entry> oneEntry() {
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        entries.add(new WebViewCookieCleanupSession.Entry(
                "https://www.douyin.com/", "sessionid=; Path=/; Max-Age=0; Secure"));
        return entries;
    }

    @Test
    public void successfulCleanupReportsCompletedStatus() {
        List<WebViewCookieCleanupSession.Result> results = new ArrayList<>();
        AtomicInteger flushes = new AtomicInteger();
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(true);
                    }

                    @Override
                    public void flush() {
                        flushes.incrementAndGet();
                    }
                }, results::add);
        session.start(oneEntry());
        assertEquals(1, flushes.get());
        assertEquals(1, results.size());
        assertEquals(WebViewCookieCleanupSession.Status.COMPLETED, results.get(0).status);
        assertTrue(results.get(0).isCompleteSuccess());
        assertEquals("COOKIE_CLEANUP_COMPLETED", results.get(0).diagnostic);
    }

    @Test
    public void failureAndExceptionReportPartialFailureStatus() {
        List<WebViewCookieCleanupSession.Result> results = new ArrayList<>();
        WebViewCookieCleanupSession falseSession = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(false);
                    }

                    @Override
                    public void flush() {
                    }
                }, results::add);
        falseSession.start(oneEntry());
        assertEquals(WebViewCookieCleanupSession.Status.PARTIAL_FAILURE,
                results.get(0).status);
        assertEquals("COOKIE_CLEANUP_PARTIAL_FAILURE", results.get(0).diagnostic);
        assertFalse(results.get(0).isCompleteSuccess());

        results.clear();
        WebViewCookieCleanupSession exceptionSession = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        throw new IllegalStateException("webview unavailable");
                    }

                    @Override
                    public void flush() {
                    }
                }, results::add);
        exceptionSession.start(oneEntry());
        assertEquals(WebViewCookieCleanupSession.Status.PARTIAL_FAILURE,
                results.get(0).status);
        assertEquals(1, results.get(0).exceptions);
        assertFalse(results.get(0).isCompleteSuccess());
    }

    @Test
    public void flushExceptionReportsFlushFailedStatus() {
        List<WebViewCookieCleanupSession.Result> results = new ArrayList<>();
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(true);
                    }

                    @Override
                    public void flush() {
                        throw new IllegalStateException("flush failed");
                    }
                }, results::add);
        session.start(oneEntry());
        assertEquals(WebViewCookieCleanupSession.Status.FLUSH_FAILED, results.get(0).status);
        assertTrue(results.get(0).flushFailed);
        assertTrue(results.get(0).flushPerformed);
        assertEquals("COOKIE_FLUSH_EXCEPTION", results.get(0).diagnostic);
        assertFalse(results.get(0).isCompleteSuccess());
    }

    @Test
    public void timeoutReportsTimeoutStatusAndSkipsFlush() {
        List<WebViewCookieCleanupSession.Result> results = new ArrayList<>();
        AtomicInteger flushes = new AtomicInteger();
        List<WebViewCookieCleanupSession.Callback> callbacks = new ArrayList<>();
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callbacks.add(callback);
                    }

                    @Override
                    public void flush() {
                        flushes.incrementAndGet();
                    }
                }, results::add);
        session.start(oneEntry());
        session.onTimeout();
        assertEquals(WebViewCookieCleanupSession.Status.TIMEOUT, results.get(0).status);
        assertTrue(results.get(0).timedOut);
        assertTrue(results.get(0).flushSkipped);
        assertEquals(0, flushes.get());
        callbacks.get(0).onResult(true);
        assertEquals(0, flushes.get());
        assertEquals(1, results.size());
    }

    @Test
    public void timeoutDuringFlushDoesNotDeliverContradictorySkippedResult() throws Exception {
        CountDownLatch flushStarted = new CountDownLatch(1);
        CountDownLatch allowFlush = new CountDownLatch(1);
        List<WebViewCookieCleanupSession.Result> results =
                Collections.synchronizedList(new ArrayList<>());
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(true);
                    }

                    @Override
                    public void flush() {
                        flushStarted.countDown();
                        try {
                            allowFlush.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }, results::add);
        Thread worker = new Thread(() -> session.start(oneEntry()), "cookie-flush-test");
        worker.start();
        assertTrue(flushStarted.await(5, TimeUnit.SECONDS));
        // flush 已开始：此时超时不得先交付 timedOut=true / flushSkipped=true 的矛盾结果
        session.onTimeout();
        assertEquals("flush 进行中不应被超时抢先通知", 0, results.size());
        allowFlush.countDown();
        worker.join(5000);
        assertEquals(1, results.size());
        WebViewCookieCleanupSession.Result result = results.get(0);
        assertEquals(WebViewCookieCleanupSession.Status.COMPLETED, result.status);
        assertFalse(result.timedOut);
        assertFalse(result.flushSkipped);
        assertTrue(result.flushPerformed);
        assertTrue(result.isCompleteSuccess());
    }

    @Test
    public void listenerExceptionIsIsolated() {
        AtomicInteger flushes = new AtomicInteger();
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(true);
                    }

                    @Override
                    public void flush() {
                        flushes.incrementAndGet();
                    }
                }, result -> {
                    throw new IllegalStateException("listener boom");
                });
        session.start(oneEntry());
        assertEquals(1, flushes.get());
    }
}

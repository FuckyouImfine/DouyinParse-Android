package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.cookie.WebViewCookieCleanupSession;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.NetworkAddressPolicy;
import com.douyinparse.app.core.security.UrlValidationPolicy;
import com.douyinparse.app.download.DownloadRedirectPolicy;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.xhs.network.XhsNetworkClient;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** Phase 2 安全回归：对应 Phase 1.1 P1-01/P1-02/P1-03/P2-03 的自动化证据。 */
public class Phase2SecurityTest {

    // ---------- P1-01 DNS / 私有 IP / DNS rebinding ----------

    @Test
    public void p101_publicAddressAccepted_privateAndReservedRejected() throws Exception {
        assertTrue(NetworkAddressPolicy.isPublicAddress(
                InetAddress.getByName("93.184.216.34")));
        assertTrue(NetworkAddressPolicy.isPublicAddress(
                InetAddress.getByName("2606:2800:220:1:248:1893:25c8:1946")));
        String[] blocked = {
                "127.0.0.1", "10.0.0.1", "172.16.1.1", "192.168.1.1", "169.254.1.1",
                "100.64.0.1", "0.0.0.0", "224.0.0.1", "240.0.0.1", "192.0.2.1",
                "198.51.100.1", "203.0.113.1", "::1", "::", "fc00::1", "fe80::1",
                "::ffff:127.0.0.1", "::ffff:192.168.1.1", "2001:db8::1"
        };
        for (String ip : blocked) {
            assertFalse("必须拒绝非公网地址 " + ip,
                    NetworkAddressPolicy.isPublicAddress(InetAddress.getByName(ip)));
        }
    }

    @Test
    public void p101_safeDnsRejectsMixedPublicAndPrivateResultForRebinding() throws Exception {
        NetworkAddressPolicy.SafeDns rebinding = new NetworkAddressPolicy.SafeDns(host -> new InetAddress[]{
                InetAddress.getByName("93.184.216.34"),
                InetAddress.getByName("127.0.0.1")
        });
        try {
            rebinding.lookup("evil.example");
            fail("DNS rebinding 混合结果必须失败关闭");
        } catch (UnknownHostException expected) {
            assertTrue(expected.getMessage().contains("拒绝非公网地址"));
        }

        NetworkAddressPolicy.SafeDns publicOnly = new NetworkAddressPolicy.SafeDns(host ->
                new InetAddress[]{InetAddress.getByName("93.184.216.34")});
        assertEquals(1, publicOnly.lookup("good.example").size());

        NetworkAddressPolicy.SafeDns empty = new NetworkAddressPolicy.SafeDns(host -> new InetAddress[0]);
        try {
            empty.lookup("empty.example");
            fail("无解析结果必须失败关闭");
        } catch (UnknownHostException expected) {
            // expected
        }
    }

    // ---------- P1-03 下载逐跳重定向与请求头隔离 ----------

    @Test
    public void p103_downloadRedirectPolicyValidatesEveryHopAndPlatformIsolation() throws Exception {
        assertNotNull(DownloadRedirectPolicy.validateInitial(
                "https://sns-img-bd.xhscdn.com/abc.jpg", PlatformType.XHS));
        assertNotNull(DownloadRedirectPolicy.validateInitial(
                "https://sns-video-bd.xhscdn.com/abc.mp4", PlatformType.XHS));
        assertNotNull(DownloadRedirectPolicy.validateInitial(
                "https://v3-web.douyinvod.com/a.mp4", PlatformType.DOUYIN));

        assertInvalidInitial("https://evil.example/a.jpg", PlatformType.XHS);
        assertInvalidInitial("https://v3-web.douyinvod.com/a.mp4", PlatformType.XHS);
        assertInvalidInitial("https://sns-img-bd.xhscdn.com/a.jpg", PlatformType.DOUYIN);
        assertInvalidInitial("https://user:pass@www.xiaohongshu.com/a.jpg", PlatformType.XHS);
        assertInvalidInitial("https://www.xiaohongshu.com:8443/a.jpg", PlatformType.XHS);

        HttpUrl current = HttpUrl.parse("https://sns-img-bd.xhscdn.com/a.jpg");
        assertEquals("https://www.xiaohongshu.com/b.jpg",
                DownloadRedirectPolicy.resolveRedirect(current, "https://www.xiaohongshu.com/b.jpg",
                        PlatformType.XHS).toString());
        assertEquals("https://sns-img-bd.xhscdn.com/next/b.jpg",
                DownloadRedirectPolicy.resolveRedirect(current, "/next/b.jpg",
                        PlatformType.XHS).toString());
        for (String bad : new String[]{
                "https://evil.example/b.jpg",
                "https://v3-web.douyinvod.com/b.mp4",
                "https://user@www.xiaohongshu.com/b.jpg",
                "http://www.xiaohongshu.com:8080/b.jpg",
                "ftp://www.xiaohongshu.com/b.jpg"}) {
            try {
                DownloadRedirectPolicy.resolveRedirect(current, bad, PlatformType.XHS);
                fail("重定向跳必须逐跳校验: " + bad);
            } catch (IOException expected) {
                // expected
            }
        }

        assertTrue(DownloadRedirectPolicy.isPlatformOwnedHost(
                PlatformType.XHS, "www.xiaohongshu.com"));
        assertFalse(DownloadRedirectPolicy.isPlatformOwnedHost(
                PlatformType.XHS, "sns-img-bd.xhscdn.com"));
        assertTrue(DownloadRedirectPolicy.isPlatformOwnedHost(
                PlatformType.DOUYIN, "www.douyin.com"));
        assertFalse(DownloadRedirectPolicy.isPlatformOwnedHost(
                PlatformType.DOUYIN, "v3-web.douyinvod.com"));
    }

    @Test
    public void p103_downloadRequestHeadersNeverLeakCookieAuthorizationOrCdnReferer() throws Exception {
        Method build = DownloadCenter.class.getDeclaredMethod(
                "buildDownloadRequest", HttpUrl.class, PlatformType.class);
        build.setAccessible(true);
        Request own = (Request) build.invoke(null,
                HttpUrl.parse("https://www.xiaohongshu.com/explore/1"), PlatformType.XHS);
        Request cdn = (Request) build.invoke(null,
                HttpUrl.parse("https://sns-video-bd.xhscdn.com/a.mp4"), PlatformType.XHS);
        assertEquals("https://www.xiaohongshu.com/", own.header("Referer"));
        String cdnReferer = cdn.header("Referer");
        assertTrue(cdnReferer == null || cdnReferer.isEmpty());
        for (Request request : new Request[]{own, cdn}) {
            assertTrue(request.header("Cookie") == null);
            assertTrue(request.header("Authorization") == null);
            assertNotNull(request.header("User-Agent"));
        }
    }

    @Test
    public void p103_xhsNetworkRequestSendsCookieOnlyToXhsMainDomain() throws Exception {
        Method build = XhsNetworkClient.class.getDeclaredMethod(
                "buildRequest", String.class, String.class);
        build.setAccessible(true);
        String cookie = "a1=secret; web_session=abc";
        Request main = (Request) build.invoke(null,
                "https://www.xiaohongshu.com/explore/1", cookie);
        assertEquals(cookie, main.header("Cookie"));
        assertEquals(XhsNetworkClient.UA, main.header("User-Agent"));
        assertEquals(XhsNetworkClient.REFERER, main.header("Referer"));

        Request shortLink = (Request) build.invoke(null,
                "https://xhslink.com/a/abc", cookie);
        assertTrue(shortLink.header("Cookie") == null);

        Request douyin = (Request) build.invoke(null,
                "https://www.douyin.com/video/1", cookie);
        assertTrue(douyin.header("Cookie") == null);
    }

    // ---------- P1-02 WebView Cookie 异步清理状态机 ----------

    @Test
    public void p102_asyncCookieCleanupWaitsForAllCallbacksBeforeFlush() {
        List<WebViewCookieCleanupSession.Callback> callbacks = new ArrayList<>();
        AtomicInteger flushes = new AtomicInteger();
        WebViewCookieCleanupSession.Result[] holder = new WebViewCookieCleanupSession.Result[1];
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
                }, result -> holder[0] = result);
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        entries.add(new WebViewCookieCleanupSession.Entry("https://www.douyin.com/", "a=1"));
        entries.add(new WebViewCookieCleanupSession.Entry("https://v.douyin.com/", "b=2"));
        session.start(entries);

        assertEquals(2, callbacks.size());
        assertEquals(0, flushes.get());
        callbacks.get(0).onResult(true);
        assertEquals(0, flushes.get());
        callbacks.get(0).onResult(true); // 重复回调不得重复计数/触发
        assertEquals(0, flushes.get());
        callbacks.get(1).onResult(true);
        assertEquals(1, flushes.get());
        assertNotNull(holder[0]);
        assertTrue(holder[0].isCompleteSuccess());
        assertEquals(2, holder[0].completed);
        assertEquals(1, holder[0].lateCallbacks);
    }

    @Test
    public void p102_asyncCookieCleanupTimeoutSkipsFlushAndLateCallbackIsRecorded() {
        List<WebViewCookieCleanupSession.Callback> callbacks = new ArrayList<>();
        AtomicInteger flushes = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        WebViewCookieCleanupSession.Result[] holder = new WebViewCookieCleanupSession.Result[1];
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
                }, result -> {
                    holder[0] = result;
                    notifications.incrementAndGet();
                });
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        entries.add(new WebViewCookieCleanupSession.Entry("https://www.douyin.com/", "a=1"));
        session.start(entries);
        session.onTimeout();
        assertEquals(0, flushes.get());
        assertNotNull(holder[0]);
        assertTrue(holder[0].timedOut);
        assertTrue(holder[0].flushSkipped);
        assertFalse(holder[0].flushPerformed);
        assertFalse(holder[0].isCompleteSuccess());
        assertEquals(1, notifications.get());

        callbacks.get(0).onResult(true);
        assertEquals("超时后迟到回调不得触发 flush", 0, flushes.get());
        assertEquals("已交付的 Result 快照不得被迟到回调改变", 0, holder[0].lateCallbacks);
        assertEquals("会话应内部记录迟到回调数", 1, session.getLateCallbackCount());
        session.onTimeout();
        assertEquals(1, notifications.get());
    }

    @Test
    public void p102_asyncCookieCleanupFailureExceptionAndFlushExceptionFailClosed() {
        WebViewCookieCleanupSession.Result[] ok = new WebViewCookieCleanupSession.Result[1];
        // listener 验证 false 结果
        WebViewCookieCleanupSession sessionFalse = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(false);
                    }

                    @Override
                    public void flush() {
                    }
                }, r -> ok[0] = r);
        sessionFalse.start(singleEntry());
        assertNotNull(ok[0]);
        assertEquals(1, ok[0].failures);
        assertFalse(ok[0].isCompleteSuccess());

        WebViewCookieCleanupSession.Result[] exHolder = new WebViewCookieCleanupSession.Result[1];
        WebViewCookieCleanupSession throwing = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        throw new RuntimeException("webview detached");
                    }

                    @Override
                    public void flush() {
                    }
                }, r -> exHolder[0] = r);
        throwing.start(singleEntry());
        assertNotNull(exHolder[0]);
        assertEquals(1, exHolder[0].exceptions);
        assertFalse(exHolder[0].isCompleteSuccess());

        WebViewCookieCleanupSession.Result[] flushHolder = new WebViewCookieCleanupSession.Result[1];
        WebViewCookieCleanupSession flushThrows = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                        callback.onResult(true);
                    }

                    @Override
                    public void flush() {
                        throw new RuntimeException("flush failed");
                    }
                }, r -> flushHolder[0] = r);
        flushThrows.start(singleEntry());
        assertNotNull(flushHolder[0]);
        assertTrue(flushHolder[0].flushFailed);
        assertFalse(flushHolder[0].isCompleteSuccess());
    }

    @Test
    public void p102_emptyCleanupStillFlushesExactlyOnce() {
        AtomicInteger flushes = new AtomicInteger();
        WebViewCookieCleanupSession.Result[] holder = new WebViewCookieCleanupSession.Result[1];
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback callback) {
                    }

                    @Override
                    public void flush() {
                        flushes.incrementAndGet();
                    }
                }, r -> holder[0] = r);
        session.start(new ArrayList<>());
        assertEquals(1, flushes.get());
        assertNotNull(holder[0]);
        assertTrue(holder[0].isCompleteSuccess());
    }

    // ---------- P2 多链接、畸形 URL、尾随点、IDN ----------

    @Test
    public void p203_multiLinkAndMalformedUrlRejectedSafely() {
        assertRouteError(PlatformRouteResult.Error.MULTIPLE_URLS,
                "https://www.xiaohongshu.com/explore/a https://www.xiaohongshu.com/explore/b");
        assertRouteError(PlatformRouteResult.Error.MULTIPLE_URLS,
                "https://www.xiaohongshu.com/explore/a,https://www.xiaohongshu.com/explore/b");
        assertRouteError(PlatformRouteResult.Error.MULTIPLE_URLS,
                "https://www.xiaohongshu.com/explore/a/https://www.xiaohongshu.com/explore/b");
        assertRouteError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://evil.com/?url=https://www.xiaohongshu.com/explore/1");
        assertRouteError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://www.xiaohongshu.com.evil.com/explore/1");
        assertRouteError(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED,
                "https://www.xiaohongshu.com@evil.com/explore/1");
        assertRouteError(PlatformRouteResult.Error.INVALID_PORT,
                "https://www.xiaohongshu.com:8443/explore/1");
        assertRouteError(PlatformRouteResult.Error.INVALID_URL,
                "https://www.xiaohongshu.com./explore/1");
        assertRouteError(PlatformRouteResult.Error.UNSUPPORTED_SCHEME,
                "ftp://www.xiaohongshu.com/explore/1");
        assertTrue(PlatformDetector.detect("https://www.xiaohongshu.com/explore/1")
                .isSuccess());
    }

    @Test
    public void p203_shortLinkCrossPlatformRedirectRejected() {
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        hops.put("https://xhslink.com/a/abc", new PlatformRedirectResolver.Hop(302,
                "https://v.douyin.com/xyz/"));
        PlatformRouteResult result = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://xhslink.com/a/abc"), hops::get);
        assertFalse(result.isSuccess());
        assertEquals(PlatformRouteResult.Error.CROSS_PLATFORM_REDIRECT, result.error);
        assertEquals(PlatformType.XHS, result.platform);

        hops.clear();
        hops.put("https://xhslink.com/a/abc", new PlatformRedirectResolver.Hop(302,
                "https://www.xiaohongshu.com/explore/65a1"));
        PlatformRouteResult ok = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://xhslink.com/a/abc"), hops::get);
        assertTrue(ok.isSuccess());
        assertEquals(PlatformType.XHS, ok.platform);
        assertEquals("https://www.xiaohongshu.com/explore/65a1", ok.normalizedUrl);
    }

    private static List<WebViewCookieCleanupSession.Entry> singleEntry() {
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        entries.add(new WebViewCookieCleanupSession.Entry("https://www.douyin.com/", "a=1"));
        return entries;
    }

    private static void assertInvalidInitial(String url, PlatformType platform) {
        try {
            DownloadRedirectPolicy.validateInitial(url, platform);
            fail("应拒绝下载地址: " + url);
        } catch (IOException expected) {
            // expected
        }
    }

    private static void assertRouteError(PlatformRouteResult.Error error, String input) {
        PlatformRouteResult result = PlatformDetector.detect(input);
        assertFalse("input=" + input + " 应失败", result.isSuccess());
        assertEquals("input=" + input, error, result.error);
        assertEquals(PlatformType.UNKNOWN, result.platform);
    }
}
package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class PlatformRouteTest {

    @Test
    public void detectsOfficialDouyinAndXhsHosts() {
        assertPlatform(PlatformType.DOUYIN, "https://douyin.com/video/1");
        assertPlatform(PlatformType.DOUYIN, "https://www.douyin.com/video/1");
        assertPlatform(PlatformType.DOUYIN, "https://v.douyin.com/abc/");
        assertPlatform(PlatformType.XHS, "https://xiaohongshu.com/explore/1");
        assertPlatform(PlatformType.XHS, "http://www.xiaohongshu.com/explore/1");
        assertPlatform(PlatformType.XHS, "https://xhslink.com/a/abc");
        assertPlatform(PlatformType.XHS, "https://xhslink.cn/a/abc");
        assertPlatform(PlatformType.XHS, "分享文案 https://xhslink.com/a/abc 复制打开");
    }

    @Test
    public void rejectsUnknownForgedAndQueryEmbeddedHosts() {
        assertError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://www.bilibili.com/");
        assertError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://example.com/?url=https://www.douyin.com/video/1");
        assertError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://evil.douyin.com/video/1");
        assertError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://douyin.com.evil.com/video/1");
        assertError(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                "https://evil.com/douyin.com");
    }

    @Test
    public void rejectsUserInfoIllegalSchemeAndNonDefaultPort() {
        assertError(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED,
                "https://douyin.com@evil.com/video/1");
        assertError(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED,
                "https://user:pass@www.douyin.com/video/1");
        assertError(PlatformRouteResult.Error.UNSUPPORTED_SCHEME,
                "ftp://v.douyin.com/abc/");
        assertError(PlatformRouteResult.Error.INVALID_PORT,
                "https://www.douyin.com:8443/video/1");
        assertError(PlatformRouteResult.Error.INVALID_PORT,
                "http://www.xiaohongshu.com:8080/explore/1");
        PlatformRouteResult http80 = PlatformDetector.detect("http://www.xiaohongshu.com:80/explore/1");
        assertTrue(http80.isSuccess());
        PlatformRouteResult https443 = PlatformDetector.detect("https://www.douyin.com:443/video/1");
        assertTrue(https443.isSuccess());
    }

    @Test
    public void shortLinkRedirectVerifiedAndFinalPlatformReidentified() {
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        hops.put("https://v.douyin.com/abc/", new PlatformRedirectResolver.Hop(302,
                "https://www.douyin.com/video/7300000000000000001"));
        PlatformRedirectResolver.HopFetcher fetcher = hops::get;

        PlatformRouteResult initial = PlatformDetector.detect("https://v.douyin.com/abc/");
        PlatformRouteResult resolved = PlatformRedirectResolver.resolveIfNeeded(initial, fetcher);
        assertTrue(resolved.isSuccess());
        assertEquals(PlatformType.DOUYIN, resolved.platform);
        assertEquals("https://www.douyin.com/video/7300000000000000001", resolved.normalizedUrl);
        assertEquals(1, resolved.redirectCount);
    }

    @Test
    public void rejectsCrossPlatformRedirectAndLoopAndUnsafeTarget() {
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        hops.put("https://v.douyin.com/cross/", new PlatformRedirectResolver.Hop(302,
                "https://xhslink.com/a/abc"));
        PlatformRouteResult cross = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.douyin.com/cross/"), hops::get);
        assertFalse(cross.isSuccess());
        assertEquals(PlatformRouteResult.Error.CROSS_PLATFORM_REDIRECT, cross.error);
        assertEquals(PlatformType.DOUYIN, cross.platform);

        hops.clear();
        hops.put("https://v.douyin.com/loop/", new PlatformRedirectResolver.Hop(302,
                "https://v.douyin.com/loop/"));
        PlatformRouteResult loop = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.douyin.com/loop/"), hops::get);
        assertEquals(PlatformRouteResult.Error.REDIRECT_LOOP, loop.error);

        hops.clear();
        hops.put("https://xhslink.com/bad/", new PlatformRedirectResolver.Hop(302,
                "https://douyin.com@evil.com/"));
        PlatformRouteResult bad = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://xhslink.com/bad/"), hops::get);
        assertFalse(bad.isSuccess());
        assertEquals(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED, bad.error);

        hops.clear();
        hops.put("https://xhslink.com/unknown/", new PlatformRedirectResolver.Hop(302,
                "https://example.com/foo"));
        PlatformRouteResult unknown = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://xhslink.com/unknown/"), hops::get);
        assertEquals(PlatformRouteResult.Error.UNSUPPORTED_HOST, unknown.error);
    }

    @Test
    public void rejectsTooManyRedirects() {
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        for (int i = 0; i < PlatformRedirectResolver.MAX_REDIRECTS + 1; i++) {
            hops.put("https://v.douyin.com/" + i + "/", new PlatformRedirectResolver.Hop(302,
                    "https://v.douyin.com/" + (i + 1) + "/"));
        }
        PlatformRouteResult result = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.douyin.com/0/"), hops::get);
        assertEquals(PlatformRouteResult.Error.TOO_MANY_REDIRECTS, result.error);
    }

    private static void assertPlatform(PlatformType expected, String input) {
        PlatformRouteResult result = PlatformDetector.detect(input);
        assertTrue("input=" + input + " result=" + result, result.isSuccess());
        assertEquals("input=" + input, expected, result.platform);
    }

    private static void assertError(PlatformRouteResult.Error expected, String input) {
        PlatformRouteResult result = PlatformDetector.detect(input);
        assertFalse("input=" + input, result.isSuccess());
        assertEquals("input=" + input, expected, result.error);
        assertEquals(PlatformType.UNKNOWN, result.platform);
    }
}
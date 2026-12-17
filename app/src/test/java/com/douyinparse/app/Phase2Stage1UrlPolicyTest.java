package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ApplicationInfo;

import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.UrlValidationPolicy;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Stage 1B：HTTP 短链白名单升级、P2-04 英文逗号/分号多链接识别、明文流量策略。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase2Stage1UrlPolicyTest {

    @Test
    public void trustedHttpLinksAreUpgradedToHttpsWithoutOpeningCleartext() {
        PlatformRouteResult xhs = PlatformDetector.detect("http://www.xiaohongshu.com/explore/1");
        assertTrue(xhs.isSuccess());
        assertEquals(PlatformType.XHS, xhs.platform);
        assertEquals("https://www.xiaohongshu.com/explore/1", xhs.normalizedUrl);

        PlatformRouteResult shortLink = PlatformDetector.detect("http://xhslink.com/a/abc");
        assertTrue(shortLink.isSuccess());
        assertEquals(PlatformType.XHS, shortLink.platform);
        assertEquals("https://xhslink.com/a/abc", shortLink.normalizedUrl);

        PlatformRouteResult shortCn = PlatformDetector.detect("http://xhslink.cn/a/abc");
        assertTrue(shortCn.isSuccess());
        assertEquals("https://xhslink.cn/a/abc", shortCn.normalizedUrl);

        PlatformRouteResult douyin = PlatformDetector.detect("http://v.douyin.com/abc/");
        assertTrue(douyin.isSuccess());
        assertEquals("https://v.douyin.com/abc/", douyin.normalizedUrl);

        PlatformRouteResult http80 = PlatformDetector.detect("http://www.xiaohongshu.com:80/explore/1");
        assertTrue(http80.isSuccess());
        assertEquals("https://www.xiaohongshu.com/explore/1", http80.normalizedUrl);

        assertFalse("非 80 端口不得通过升级绕过",
                PlatformDetector.detect("http://www.xiaohongshu.com:8080/explore/1").isSuccess());
        assertEquals(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                PlatformDetector.detect("http://evil.example/explore/1").error);

        UrlValidationPolicy.Result validated = UrlValidationPolicy.validate("http://xhslink.com/a/abc");
        assertTrue(validated.isValid());
        assertEquals("https://xhslink.com/a/abc", validated.normalizedUrl);

        // 短链重定向解析前已完成升级：HopFetcher 只会收到 https 请求
        List<String> fetched = new ArrayList<>();
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        hops.put("https://xhslink.com/a/abc", new PlatformRedirectResolver.Hop(
                302, "https://www.xiaohongshu.com/explore/65a1"));
        PlatformRouteResult resolved = PlatformRedirectResolver.resolveIfNeeded(shortLink, url -> {
            fetched.add(url);
            return hops.get(url);
        });
        assertTrue(resolved.isSuccess());
        assertEquals(1, fetched.size());
        assertEquals("https://xhslink.com/a/abc", fetched.get(0));
        assertEquals("https://www.xiaohongshu.com/explore/65a1", resolved.normalizedUrl);
    }

    @Test
    public void manifestKeepsCleartextTrafficDisabled() {
        Context context = RuntimeEnvironment.getApplication();
        int flags = context.getApplicationInfo().flags;
        assertEquals("Manifest 必须保持 usesCleartextTraffic=false",
                0, flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC);
    }

    @Test
    public void englishCommaAndSemicolonMultiLinksAreRejected() {
        String[] inputs = {
                "https://www.xiaohongshu.com/explore/a,https://www.xiaohongshu.com/explore/b",
                "https://www.xiaohongshu.com/explore/a;https://www.xiaohongshu.com/explore/b",
                "https://www.xiaohongshu.com/explore/a, https://www.xiaohongshu.com/explore/b",
                "https://www.xiaohongshu.com/explore/a; https://www.xiaohongshu.com/explore/b",
                "https://www.xiaohongshu.com/explore/a,www.douyin.com/video/1",
                "www.xiaohongshu.com/explore/a;www.xiaohongshu.com/explore/b",
                "分享 https://v.douyin.com/a/;https://xhslink.com/a/b 复制打开",
                "https://www.xiaohongshu.com/explore/a,https://www.xiaohongshu.com/explore/b,"
                        + "https://www.xiaohongshu.com/explore/c",
                "https://www.xiaohongshu.com/explore/a，https://www.xiaohongshu.com/explore/b"
        };
        for (String input : inputs) {
            PlatformRouteResult result = PlatformDetector.detect(input);
            assertFalse("多链接必须拒绝: " + input, result.isSuccess());
            assertEquals("input=" + input, PlatformRouteResult.Error.MULTIPLE_URLS, result.error);
            assertEquals(PlatformType.UNKNOWN, result.platform);
        }
    }

    @Test
    public void singleUrlWithCommaOrSemicolonInQueryStillWorks() {
        for (String input : new String[]{
                "https://www.xiaohongshu.com/explore/a?x=1,2;3",
                "https://www.xiaohongshu.com/explore/a?x=1&y=2",
                "https://www.douyin.com/video/7300000000000000001"}) {
            PlatformRouteResult result = PlatformDetector.detect(input);
            assertTrue("单链接不得被误杀: " + input, result.isSuccess());
        }
    }
}

package com.douyinparse.app.cache;

import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class LinkIdentityResolverTest {

    @Test
    public void douyinCanonicalPathsAndQueryExtractSameWorkId() {
        for (String url : Arrays.asList(
                "https://www.douyin.com/video/7412345678901234567",
                "https://www.douyin.com/note/7412345678901234567",
                "https://www.iesdouyin.com/share/video/7412345678901234567/",
                "https://www.douyin.com/aweme/detail/7412345678901234567",
                "https://www.douyin.com/video?video_id=7412345678901234567",
                "https://www.douyin.com/discover?modal_id=7412345678901234567")) {
            assertEquals(url, "7412345678901234567",
                    LinkIdentityResolver.extractWorkId(PlatformType.DOUYIN, url));
        }
        assertEquals(ParseLinkIdentity.keyFor(PlatformType.DOUYIN, "7412345678901234567"),
                LinkIdentityResolver.fromRoute(PlatformDetector.detect(
                        "https://www.douyin.com/video/7412345678901234567")).cacheKey);
    }

    @Test
    public void xhsPathsExtractWorkIdAndKeepQueryTokenAsAlias() {
        for (String url : Arrays.asList(
                "https://www.xiaohongshu.com/explore/65a1b2c3d4e5f6a7b8c9d0e1",
                "https://www.xiaohongshu.com/discovery/item/65a1b2c3d4e5f6a7b8c9d0e1",
                "https://www.xiaohongshu.com/search_result/65a1b2c3d4e5f6a7b8c9d0e1?xsec_token=abc")) {
            assertEquals("65a1b2c3d4e5f6a7b8c9d0e1",
                    LinkIdentityResolver.extractWorkId(PlatformType.XHS, url));
        }
        String withFragment = "https://www.xiaohongshu.com/explore/65a1?xsec_token=abc#frag";
        assertEquals("https://www.xiaohongshu.com/explore/65a1?xsec_token=abc",
                LinkIdentityResolver.normalizeAlias(withFragment));
    }

    @Test
    public void shortLinksNeverGetWorkIdOffline() {
        PlatformRouteResult douyinShort = PlatformDetector.detect("https://v.douyin.com/iAbCdEf/");
        PlatformRouteResult xhsShort = PlatformDetector.detect("http://xhslink.com/a/AbCdEf");
        ParseLinkIdentity dy = LinkIdentityResolver.fromRoute(douyinShort);
        ParseLinkIdentity xhs = LinkIdentityResolver.fromRoute(xhsShort);
        assertTrue(dy.shortLink);
        assertTrue(xhs.shortLink);
        assertFalse(dy.hasWorkId());
        assertFalse(xhs.hasWorkId());
        assertEquals("", dy.cacheKey);
        assertEquals("", xhs.cacheKey);
    }

    @Test
    public void differentWorksAndPlatformsNeverShareKey() {
        String dy1 = LinkIdentityResolver.fromRoute(PlatformDetector.detect(
                "https://www.douyin.com/video/111")).cacheKey;
        String dy2 = LinkIdentityResolver.fromRoute(PlatformDetector.detect(
                "https://www.douyin.com/video/112")).cacheKey;
        String xhs1 = LinkIdentityResolver.fromRoute(PlatformDetector.detect(
                "https://www.xiaohongshu.com/explore/111")).cacheKey;
        assertNotEquals(dy1, dy2);
        assertNotEquals(dy1, xhs1);
        assertTrue(dy1.startsWith("douyin:"));
        assertTrue(xhs1.startsWith("xhs:"));
    }

    @Test
    public void explicitMediaExpirySupportsSecondsAndMillis() {
        assertEquals(1893456000000L, MediaUrlExpiry.explicitExpiry(
                "https://v26-web.douyinvod.com/a.mp4?expires=1893456000"));
        assertEquals(1893456000000L, MediaUrlExpiry.explicitExpiry(
                "https://v26-web.douyinvod.com/a.mp4?x-expires=1893456000000"));
        assertEquals(0L, MediaUrlExpiry.explicitExpiry(
                "https://v26-web.douyinvod.com/a.mp4?token=abc"));
        assertEquals(0L, MediaUrlExpiry.explicitExpiry(
                "https://v26-web.douyinvod.com/a.mp4?expires=not-a-number"));
    }
}
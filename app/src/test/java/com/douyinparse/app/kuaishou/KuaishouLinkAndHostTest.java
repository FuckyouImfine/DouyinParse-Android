package com.douyinparse.app.kuaishou;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.cache.LinkIdentityResolver;
import com.douyinparse.app.cache.ParseLinkIdentity;
import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.link.KuaishouLink;
import com.douyinparse.app.kuaishou.link.KuaishouLinkResolver;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class KuaishouLinkAndHostTest {

    private static final String WORK_ID = "123456789012345678";

    @Test
    public void pageHostWhitelistIsExactEightHosts() {
        Set<String> expected = new HashSet<>(Arrays.asList(
                "kuaishou.com", "www.kuaishou.com", "v.kuaishou.com",
                "kuaishou.cn", "www.kuaishou.cn", "v.kuaishou.cn",
                "v.m.chenzhongtech.com", "v.m.chenzhongtech.cn"));
        assertEquals(expected, KuaishouHostPolicy.PAGE_TRUSTED);
        for (String host : expected) {
            assertTrue(host, KuaishouHostPolicy.isPageTrustedHost(host));
            assertTrue(host, PlatformDetector.isKuaishouPageTrustedHost(host));
            assertFalse(host, PlatformDetector.isKuaishouMediaTrustedHost(host));
        }
        assertRoute(PlatformType.KUAISHOU,
                "https://kuaishou.com/short-video/" + WORK_ID);
        assertRoute(PlatformType.KUAISHOU,
                "https://www.kuaishou.com/short-video/" + WORK_ID);
        assertRoute(PlatformType.KUAISHOU, "https://v.kuaishou.com/Abcd1234");
        assertRoute(PlatformType.KUAISHOU,
                "https://kuaishou.cn/fw/photo/" + WORK_ID + "?photoId=" + WORK_ID);
        assertRoute(PlatformType.KUAISHOU,
                "https://www.kuaishou.cn/fw/photo/" + WORK_ID);
        assertRoute(PlatformType.KUAISHOU, "https://v.kuaishou.cn/Abcd1234");
        assertRoute(PlatformType.KUAISHOU,
                "https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID);
        assertRoute(PlatformType.KUAISHOU,
                "https://v.m.chenzhongtech.cn/fw/photo/" + WORK_ID);
    }

    @Test
    public void rejectsUnlistedSubdomainsAndSuffixAttacks() {
        String[] attacks = {
                "https://evil.kuaishou.com/short-video/" + WORK_ID,
                "https://unknown.chenzhongtech.com/fw/photo/" + WORK_ID,
                "https://kwimgs.com.evil.com/video.mp4",
                "https://evilkwimgs.com/video.mp4",
                "https://evilwww.kuaishou.com/short-video/" + WORK_ID,
                "https://v.kuaishou.com.evil.com/Abcd1234",
                "https://www.kuaishou.com@evil.com/short-video/" + WORK_ID,
                "https://kuaishou.com.evil.com/short-video/" + WORK_ID
        };
        for (String url : attacks) {
            PlatformRouteResult route = PlatformDetector.detect(url);
            assertFalse(url, route.isSuccess());
            assertFalse(url, route.platform == PlatformType.KUAISHOU);
        }
        SharedBoolean acceptedUnknown = new SharedBoolean();
        for (String host : new String[]{"evil.kuaishou.com", "unknown.chenzhongtech.com",
                "kwimgs.com.evil.com", "evilkwimgs.com", "evilwww.kuaishou.com"}) {
            acceptedUnknown.value |= KuaishouHostPolicy.isPageTrustedHost(host);
            acceptedUnknown.value |= KuaishouHostPolicy.isMediaTrustedHost(host);
        }
        assertFalse(acceptedUnknown.value);
    }

    @Test
    public void appShareLinksOnlyAcceptExactCanonicalHostsAndRejectLandingSubdomains() {
        String token = "3xbrvyvx9tc925y";
        String exact = "https://v.m.chenzhongtech.com/fw/photo/" + token
                + "?photoId=" + token + "&userId=3x4rr2tuikyzc82";
        PlatformRouteResult route = PlatformDetector.detect(exact);
        assertTrue(route.isSuccess());
        assertEquals(PlatformType.KUAISHOU, route.platform);
        KuaishouLink.Result link = KuaishouLinkResolver.resolve(exact);
        assertTrue(link.isSuccess());
        assertTrue(link.link.isAppSharePage());
        assertEquals(token, link.link.workId);
        assertEquals("3x4rr2tuikyzc82", link.link.authorId);
        assertEquals("https://v.m.chenzhongtech.com/fw/photo/" + token + "?photoId=" + token,
                link.link.canonicalUrl);
        assertFalse(PlatformDetector.requiresRedirectVerification(route));

        ParseLinkIdentity identity = LinkIdentityResolver.fromRoute(route);
        assertFalse(identity.shortLink);
        assertEquals(token, identity.workId);
        assertEquals("kuaishou:" + token, identity.cacheKey);

        // http 形态先升级为 https，再按精确 host 识别。
        PlatformRouteResult upgraded = PlatformDetector.detect(
                "http://v.m.chenzhongtech.com/fw/photo/" + token);
        assertTrue(upgraded.isSuccess());
        assertTrue(upgraded.normalizedUrl.startsWith("https://v.m.chenzhongtech.com/fw/photo/"));

        String[] rejected = {
                "https://kphm5nf3.m.chenzhongtech.com/fw/photo/" + token,
                "https://kphm5nf3.m.chenzhongtech.cn/fw/photo/" + token,
                "http://kphm5nf3.m.chenzhongtech.com/fw/photo/" + token,
                "https://a.b.m.chenzhongtech.com/fw/photo/" + token,
                "https://-bad.m.chenzhongtech.com/fw/photo/" + token,
                "https://bad-.m.chenzhongtech.com/fw/photo/" + token,
                "https://kphm5nf3.m.chenzhongtech.com.evil.com/fw/photo/" + token,
                "https://kphm5nf3.m.chenzhongtech.cn.evil.com/fw/photo/" + token,
                "https://sub.v.m.chenzhongtech.com/fw/photo/" + token
        };
        for (String url : rejected) {
            assertFalse(url, PlatformDetector.detect(url).isSuccess());
            assertFalse(url, KuaishouHostPolicy.isPageTrustedHost(
                    okhttp3.HttpUrl.parse(url).host()));
        }
        assertFalse(KuaishouHostPolicy.isPageTrustedHost("kphm5nf3.m.chenzhongtech.com"));
        assertFalse(KuaishouHostPolicy.isPageTrustedHost("kphm5nf3.m.chenzhongtech.cn"));
        assertFalse(KuaishouHostPolicy.isAppLandingHost("kphm5nf3.m.chenzhongtech.com"));
        assertTrue(KuaishouHostPolicy.isAppLandingHost("v.m.chenzhongtech.com"));
        assertTrue(KuaishouHostPolicy.isAppLandingHost("v.m.chenzhongtech.cn"));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("v.m.chenzhongtech.com"));
    }

    @Test
    public void mediaTrustUsesExactPurposeScopedProductionHostsAndRejectsUnknownHosts() {
        assertFalse("生产媒体信任集合不得为空", KuaishouHostPolicy.MEDIA_TRUSTED.isEmpty());
        assertEquals(4, KuaishouHostPolicy.VIDEO_MEDIA_TRUSTED.size());
        assertEquals(2, KuaishouHostPolicy.IMAGE_MEDIA_TRUSTED.size());
        assertEquals(2, KuaishouHostPolicy.COVER_MEDIA_TRUSTED.size());

        // 真实已验证的视频精确 Host：只允许 VIDEO，不得当图片/封面 Host。
        for (String host : new String[]{
                "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com",
                "k0u3by39ycy16zw240ex964xea00x71bxx16z.djvod.ndcimgs.com",
                "v1.kwaicdn.com", "v23-3.kwaicdn.com"}) {
            assertTrue(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    KuaishouHostPolicy.MediaPurpose.VIDEO));
            assertFalse(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    KuaishouHostPolicy.MediaPurpose.IMAGE));
            assertFalse(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    KuaishouHostPolicy.MediaPurpose.COVER));
            assertFalse(host, KuaishouHostPolicy.isPageTrustedHost(host));
        }
        // 真实已验证的图片/封面精确 Host：只允许 IMAGE/COVER，不得当视频 Host。
        for (String host : new String[]{"p2.a.yximgs.com", "p23.a.yximgs.com"}) {
            assertTrue(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    KuaishouHostPolicy.MediaPurpose.IMAGE));
            assertTrue(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    KuaishouHostPolicy.MediaPurpose.COVER));
            assertFalse(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    KuaishouHostPolicy.MediaPurpose.VIDEO));
            assertFalse(host, KuaishouHostPolicy.isPageTrustedHost(host));
        }
        // 未取证或用途不符的 Host 必须继续拒绝。
        for (String host : new String[]{
                "p3.a.yximgs.com", "p4.a.yximgs.com", "p5.a.yximgs.com",
                "p5-pro.a.yximgs.com", "txmov2.a.kwimgs.com", "tymov2.a.kwimgs.com",
                "p66.a.kwimgs.com", "evil.v1.kwaicdn.com", "kwimgs.com",
                "yximgs.com", "kwaicdn.com", "www.kuaishou.com"}) {
            for (KuaishouHostPolicy.MediaPurpose purpose : KuaishouHostPolicy.MediaPurpose.values()) {
                assertFalse(host + "/" + purpose,
                        KuaishouHostPolicy.isMediaTrustedHost(host, purpose));
            }
        }

        Set<String> exactTrusted = new HashSet<>(Arrays.asList(
                "v1.kwimgs.com", "img.kwaicdn.com"));
        assertTrue(KuaishouHostPolicy.isMediaTrustedHost("v1.kwimgs.com", exactTrusted));
        assertTrue(KuaishouHostPolicy.isMediaTrustedHost("img.kwaicdn.com", exactTrusted));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("evil.v1.kwimgs.com", exactTrusted));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("kwimgs.com", exactTrusted));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("other.kwimgs.com", exactTrusted));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("www.kuaishou.com", exactTrusted));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("v1.kwimgs.com", (Set<String>) null));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("v1.kwimgs.com",
                Collections.emptySet()));

        for (String candidate : KuaishouHostPolicy.CDN_CANDIDATES) {
            for (KuaishouHostPolicy.MediaPurpose purpose : KuaishouHostPolicy.MediaPurpose.values()) {
                assertFalse(candidate, KuaishouHostPolicy.isMediaTrustedHost(candidate, purpose));
            }
            assertFalse(candidate, KuaishouHostPolicy.isMediaTrustedHost(candidate,
                    Collections.singleton(candidate)));
        }
        String[] unknownHosts = {
                "a.p2.a.yximgs.com", "a.yximgs.com", "p2.a.yximgs.com.evil.com",
                "v.l.kwaicdn.com", "k0u3by39ycy99zw240ex964xea00x71bxx99z.djvod.ndcimgs.com",
                "djvod.ndcimgs.com", "a.b.djvod.ndcimgs.com",
                "x.djvod.ndcimgs.com.evil.com", "x.djvod.ndcimgs.com.cn"
        };
        for (String host : unknownHosts) {
            for (KuaishouHostPolicy.MediaPurpose purpose : KuaishouHostPolicy.MediaPurpose.values()) {
                assertFalse(host + "/" + purpose,
                        KuaishouHostPolicy.isMediaTrustedHost(host, purpose));
            }
            assertFalse(host, KuaishouHostPolicy.isMediaTrustedHost(host,
                    new HashSet<>(KuaishouHostPolicy.MEDIA_TRUSTED)));
        }
        // 只有调用方显式提供精确 host 时才放行，且不继承任何页面/通配规则。
        assertTrue(KuaishouHostPolicy.isMediaTrustedHost("www.kuaishou.com",
                Collections.singleton("www.kuaishou.com")));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost("v.kuaishou.com",
                Collections.singleton("www.kuaishou.com")));
        String explicitPcHost = "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com";
        assertTrue(KuaishouHostPolicy.isMediaTrustedHost(explicitPcHost,
                Collections.singleton(explicitPcHost)));
        assertFalse(KuaishouHostPolicy.isMediaTrustedHost(
                "another.djvod.ndcimgs.com", Collections.singleton(explicitPcHost)));
    }

    @Test
    public void linkResolverRecognizesShortAndDetailLinksAndRejectsUnsafePaths() {
        KuaishouLink.Result shortLink = KuaishouLinkResolver.resolve(
                "https://v.kuaishou.com/Abcd1234?fid=1");
        assertTrue(shortLink.isSuccess());
        assertEquals(KuaishouLink.Type.SHORT_V_CODE, shortLink.link.type);
        assertEquals("Abcd1234", shortLink.link.shareCode);
        assertTrue(shortLink.link.isShortLink());

        KuaishouLink.Result fShort = KuaishouLinkResolver.resolve(
                "https://www.kuaishou.com/f/Abcd1234");
        assertTrue(fShort.isSuccess());
        assertEquals(KuaishouLink.Type.SHORT_F_CODE, fShort.link.type);

        KuaishouLink.Result detail = KuaishouLinkResolver.resolve(
                "https://www.kuaishou.com/short-video/" + WORK_ID + "?foo=bar");
        assertTrue(detail.isSuccess());
        assertEquals(WORK_ID, detail.link.workId);
        assertTrue(detail.link.isDetailLink());
        assertEquals("https://www.kuaishou.com/short-video/" + WORK_ID,
                detail.link.canonicalUrl);

        KuaishouLink.Result appPhoto = KuaishouLinkResolver.resolve(
                "https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID + "?photoId=" + WORK_ID
                        + "&userId=123456");
        assertTrue(appPhoto.isSuccess());
        assertEquals("123456", appPhoto.link.authorId);
        assertTrue(appPhoto.link.isAppSharePage());

        KuaishouLink.Result mismatch = KuaishouLinkResolver.resolve(
                "https://www.kuaishou.com/fw/photo/" + WORK_ID + "?photoId=999999999999999999");
        assertFalse(mismatch.isSuccess());
        assertEquals(PlatformRouteResult.Error.KUAISHOU_ID_MISMATCH, mismatch.error);

        String[] rejected = {
                "http://www.kuaishou.com/short-video/" + WORK_ID,
                "https://user@www.kuaishou.com/short-video/" + WORK_ID,
                "https://www.kuaishou.com:8443/short-video/" + WORK_ID,
                "https://www.kuaishou.com/short-video/123",
                "https://www.kuaishou.com/short-video/" + WORK_ID + "%2F..%2Ffoo",
                "https://www.kuaishou.com/short-video/../" + WORK_ID,
                "https://www.kuaishou.com/short-video/" + WORK_ID + "/extra",
                "https://v.kuaishou.com/ab",
                "https://www.kuaishou.com/fw/photo/" + WORK_ID + "?photoId=bad"
        };
        for (String url : rejected) {
            KuaishouLink.Result result = KuaishouLinkResolver.resolve(url);
            assertFalse(url, result.isSuccess());
        }
    }

    @Test
    public void routesAndIdentityTreatShortLinksAsUnresolvedAndDetailsAsWorkIds() {
        PlatformRouteResult shortRoute = PlatformDetector.detect(
                "https://v.kuaishou.com/Abcd1234");
        assertTrue(shortRoute.isSuccess());
        assertTrue(PlatformDetector.requiresRedirectVerification(shortRoute));
        ParseLinkIdentity shortIdentity = LinkIdentityResolver.fromRoute(shortRoute);
        assertTrue(shortIdentity.shortLink);
        assertEquals("", shortIdentity.workId);

        PlatformRouteResult detailRoute = PlatformDetector.detect(
                "https://www.kuaishou.com/short-video/" + WORK_ID);
        assertTrue(detailRoute.isSuccess());
        assertFalse(PlatformDetector.requiresRedirectVerification(detailRoute));
        ParseLinkIdentity detailIdentity = LinkIdentityResolver.fromRoute(detailRoute);
        assertFalse(detailIdentity.shortLink);
        assertEquals(WORK_ID, detailIdentity.workId);
        assertEquals("kuaishou:" + WORK_ID, detailIdentity.cacheKey);
    }

    @Test
    public void redirectsUseRouteAwareValidationAndSharedDeadline() {
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        hops.put("https://v.kuaishou.com/Abcd1234", new PlatformRedirectResolver.Hop(302,
                "https://www.kuaishou.com/short-video/" + WORK_ID));
        PlatformRedirectResolver.HopFetcher fetcher = hops::get;
        RequestDeadline deadline = new RequestDeadline(5_000L);
        try {
            PlatformRouteResult resolved = PlatformRedirectResolver.resolveIfNeeded(
                    PlatformDetector.detect("https://v.kuaishou.com/Abcd1234"), fetcher, deadline);
            assertTrue(resolved.isSuccess());
            assertEquals(PlatformType.KUAISHOU, resolved.platform);
            assertEquals("https://www.kuaishou.com/short-video/" + WORK_ID,
                    resolved.normalizedUrl);
            assertEquals(1, resolved.redirectCount);
        } finally {
            deadline.close();
        }

        hops.clear();
        hops.put("https://v.kuaishou.com/Cross123", new PlatformRedirectResolver.Hop(302,
                "https://www.douyin.com/video/7300000000000000001"));
        PlatformRouteResult cross = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.kuaishou.com/Cross123"), hops::get);
        assertFalse(cross.isSuccess());
        assertEquals(PlatformRouteResult.Error.CROSS_PLATFORM_REDIRECT, cross.error);

        hops.clear();
        hops.put("https://v.kuaishou.com/TwoHund", new PlatformRedirectResolver.Hop(200, ""));
        PlatformRouteResult notResolved = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.kuaishou.com/TwoHund"), hops::get);
        assertFalse(notResolved.isSuccess());
        assertEquals(PlatformRouteResult.Error.REDIRECT_NOT_RESOLVED, notResolved.error);

        hops.clear();
        hops.put("https://v.kuaishou.com/Unsafe12", new PlatformRedirectResolver.Hop(302,
                "https://evil.kuaishou.com/short-video/" + WORK_ID));
        PlatformRouteResult unsafe = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.kuaishou.com/Unsafe12"), hops::get);
        assertFalse(unsafe.isSuccess());
        assertEquals(PlatformRouteResult.Error.UNSUPPORTED_HOST, unsafe.error);
    }

    @Test
    public void expiredDeadlineFailsBeforeNewRedirectHop() {
        Map<String, PlatformRedirectResolver.Hop> hops = new HashMap<>();
        hops.put("https://v.kuaishou.com/Abcd1234", new PlatformRedirectResolver.Hop(302,
                "https://www.kuaishou.com/short-video/" + WORK_ID));
        RequestDeadline expired = new RequestDeadline(1L);
        try {
            Thread.sleep(5L);
            PlatformRouteResult result = PlatformRedirectResolver.resolveIfNeeded(
                    PlatformDetector.detect("https://v.kuaishou.com/Abcd1234"),
                    hops::get, expired);
            assertFalse(result.isSuccess());
            assertEquals(PlatformRouteResult.Error.REDIRECT_TIMEOUT, result.error);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            expired.close();
        }
    }

    @Test
    public void dnsTimeoutDuringRedirectMapsToRedirectTimeout() {
        PlatformRouteResult shortRoute = PlatformDetector.detect("https://v.kuaishou.com/Abcd1234");
        assertTrue(shortRoute.isSuccess());
        PlatformRedirectResolver.HopFetcher timedOut = new PlatformRedirectResolver.HopFetcher() {
            @Override
            public PlatformRedirectResolver.Hop fetch(String url) throws IOException {
                throw new IOException("DNS_TIMEOUT");
            }

            @Override
            public PlatformRedirectResolver.Hop fetch(String url, RequestDeadline deadline)
                    throws IOException {
                throw new IOException("DNS_TIMEOUT");
            }
        };
        RequestDeadline deadline = new RequestDeadline(5_000L);
        try {
            PlatformRouteResult result = PlatformRedirectResolver.resolveIfNeeded(
                    shortRoute, timedOut, deadline);
            assertFalse(result.isSuccess());
            assertEquals(PlatformRouteResult.Error.REDIRECT_TIMEOUT, result.error);
        } finally {
            deadline.close();
        }
    }

    @Test
    public void redirectCancelledMidHopStopsAndUsesTerminalDeadlineSemantics() throws Exception {
        PlatformRouteResult shortRoute = PlatformDetector.detect("https://v.kuaishou.com/Abcd1234");
        assertTrue(shortRoute.isSuccess());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger hops = new AtomicInteger();
        PlatformRedirectResolver.HopFetcher blockingFetcher = new PlatformRedirectResolver.HopFetcher() {
            @Override
            public PlatformRedirectResolver.Hop fetch(String url) {
                return new PlatformRedirectResolver.Hop(302,
                        "https://www.kuaishou.com/short-video/" + WORK_ID);
            }

            @Override
            public PlatformRedirectResolver.Hop fetch(String url, RequestDeadline deadline) {
                hops.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return new PlatformRedirectResolver.Hop(302,
                        "https://www.kuaishou.com/short-video/" + WORK_ID);
            }
        };
        RequestDeadline deadline = new RequestDeadline(5_000L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<PlatformRouteResult> future = pool.submit(() ->
                    PlatformRedirectResolver.resolveIfNeeded(shortRoute, blockingFetcher, deadline));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            deadline.cancel();
            assertTrue(deadline.isTerminated());
            release.countDown();
            PlatformRouteResult result = future.get(2, TimeUnit.SECONDS);
            assertFalse(result.isSuccess());
            assertEquals(PlatformRouteResult.Error.REDIRECT_TIMEOUT, result.error);
            assertEquals("取消后不得继续下一跳", 1, hops.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
            deadline.close();
        }
    }

    private static void assertRoute(PlatformType expected, String url) {
        PlatformRouteResult route = PlatformDetector.detect(url);
        assertTrue(url + " -> " + route.error, route.isSuccess());
        assertEquals(url, expected, route.platform);
        assertNotNull(route.normalizedUrl);
    }

    private static final class SharedBoolean {
        boolean value;
    }
}
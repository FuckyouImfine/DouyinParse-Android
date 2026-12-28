package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.core.Album;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.model.XhsIntegrationStatus;
import com.douyinparse.app.xhs.network.XhsPage;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class UnifiedParserTest {

    private static final String XHS_HTML = "<html><head></head><body><script>"
            + "window.__INITIAL_STATE__ = {\"note\":{\"noteDetailMap\":{\"65a1\":{\"note\":{"
            + "\"noteId\":\"65a1\",\"title\":\"测试标题\",\"desc\":\"正文 #旅行\","
            + "\"type\":\"normal\",\"user\":{\"userId\":\"u1\",\"nickname\":\"用户甲\"},"
            + "\"tagList\":[{\"name\":\"旅行\"}],"
            + "\"imageList\":[{\"urlDefault\":"
            + "\"https://sns-img-bd.xhscdn.com/1040g2sg31abc\"}]}}}}}</script></body></html>";

    private static XhsParserAdapter integratedXhs() {
        return new XhsParserAdapter(
                (url, cookie) -> new XhsPage(XHS_HTML, url, 200),
                () -> "web_session=xhs-only");
    }

    private static ParserResult awaitLatch(CountDownLatch latch,
                                           AtomicReference<ParserResult> holder) throws Exception {
        assertTrue("等待异步解析回调超时", latch.await(5, TimeUnit.SECONDS));
        assertNotNull(holder.get());
        return holder.get();
    }

    @Test
    public void xhsIntegratedAdapterParsesProductionPathWithoutFakeData() throws Exception {
        AtomicReference<String> seenCookie = new AtomicReference<>();
        XhsParserAdapter adapter = new XhsParserAdapter(
                (url, cookie) -> {
                    seenCookie.set(cookie);
                    return new XhsPage(XHS_HTML, url, 200);
                },
                () -> "web_session=xhs-only");
        assertEquals(XhsIntegrationStatus.INTEGRATED, adapter.getStatus());
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ParserResult> holder = new AtomicReference<>();
        adapter.parse("https://www.xiaohongshu.com/explore/65a1", result -> {
            holder.set(result);
            latch.countDown();
        });
        ParserResult result = awaitLatch(latch, holder);
        assertTrue(result.success);
        assertEquals(PlatformType.XHS, result.platformType);
        assertEquals("web_session=xhs-only", seenCookie.get());
        assertNotNull(result.data);
        assertNotNull(result.data.xhsData);
        assertEquals("65a1", result.data.xhsData.workId);
        assertEquals("测试标题", result.data.title);
        assertNull(result.data.douyinAweme);
    }

    @Test
    public void unifiedParserDispatchesByDetectedPlatform() throws Exception {
        final String[] routed = {""};
        ParserAdapter douyinFake = new ParserAdapter() {
            @Override
            public boolean supports(String normalizedUrl) {
                return PlatformDetector.detectDirect(normalizedUrl).platform == PlatformType.DOUYIN;
            }

            @Override
            public void parse(String normalizedUrl, Callback callback) {
                routed[0] = normalizedUrl;
                callback.onResult(ParserResult.success(PlatformType.DOUYIN,
                        new UnifiedParseResult()));
            }

            @Override
            public void cancel() {
            }

            @Override
            public PlatformType getPlatformType() {
                return PlatformType.DOUYIN;
            }
        };
        AtomicReference<String> fetchedXhsUrl = new AtomicReference<>();
        XhsParserAdapter integratedXhs = new XhsParserAdapter(
                (url, cookie) -> {
                    fetchedXhsUrl.set(url);
                    return new XhsPage(XHS_HTML, url, 200);
                },
                () -> "web_session=xhs-only");
        UnifiedParser parser = new UnifiedParser(douyinFake, integratedXhs);
        final ParserResult[] result = {null};
        parser.parse("https://www.douyin.com/video/123", r -> result[0] = r);
        assertNotNull(result[0]);
        assertTrue(result[0].success);
        assertEquals("https://www.douyin.com/video/123", routed[0]);

        CountDownLatch xhsLatch = new CountDownLatch(1);
        AtomicReference<ParserResult> xhs = new AtomicReference<>();
        parser.parse("https://www.xiaohongshu.com/explore/65a1", r -> {
            xhs.set(r);
            xhsLatch.countDown();
        });
        ParserResult xhsResult = awaitLatch(xhsLatch, xhs);
        assertTrue("生产集成适配器应解析成功", xhsResult.success);
        assertEquals("https://www.xiaohongshu.com/explore/65a1", fetchedXhsUrl.get());
        assertNotNull(xhsResult.data);
        assertNotNull(xhsResult.data.xhsData);

        final ParserResult[] unknown = {null};
        parser.parse("https://example.com/?url=douyin.com", r -> unknown[0] = r);
        assertNotNull(unknown[0]);
        assertFalse(unknown[0].success);
        assertEquals("UNSUPPORTED_HOST", unknown[0].errorCode);
    }

    @Test
    public void unifiedParserReportsXhsCookieMissingWithoutCallingFetcher() throws Exception {
        AtomicInteger fetched = new AtomicInteger();
        XhsParserAdapter adapter = new XhsParserAdapter(
                (url, cookie) -> {
                    fetched.incrementAndGet();
                    return new XhsPage(XHS_HTML, url, 200);
                }, () -> "   ");
        UnifiedParser parser = new UnifiedParser(adapter);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ParserResult> holder = new AtomicReference<>();
        parser.parse("https://www.xiaohongshu.com/explore/65a1", r -> {
            holder.set(r);
            latch.countDown();
        });
        ParserResult result = awaitLatch(latch, holder);
        assertFalse(result.success);
        assertEquals(XhsParserAdapter.ERROR_COOKIE_MISSING, result.errorCode);
        assertNull(result.data);
        assertEquals(0, fetched.get());
    }

    @Test
    public void legacyDouyinAndXhsAdaptersUnaffectedByDeadlineTerminationChanges() throws Exception {
        AtomicInteger parsed = new AtomicInteger();
        AtomicInteger cancelled = new AtomicInteger();
        ParserAdapter douyinFake = new ParserAdapter() {
            @Override
            public boolean supports(String normalizedUrl) {
                return PlatformDetector.detectDirect(normalizedUrl).platform == PlatformType.DOUYIN;
            }

            @Override
            public void parse(String normalizedUrl, Callback callback) {
                parsed.incrementAndGet();
                callback.onResult(ParserResult.success(PlatformType.DOUYIN,
                        new UnifiedParseResult()));
            }

            @Override
            public void cancel() {
                cancelled.incrementAndGet();
            }

            @Override
            public PlatformType getPlatformType() {
                return PlatformType.DOUYIN;
            }
        };
        XhsParserAdapter xhs = integratedXhs();
        UnifiedParser parser = new UnifiedParser(douyinFake, xhs);
        AtomicReference<ParserResult> douyin = new AtomicReference<>();
        parser.parse("https://www.douyin.com/video/123", douyin::set);
        assertNotNull(douyin.get());
        assertTrue(douyin.get().success);
        assertEquals(1, parsed.get());
        parser.cancel();
        assertEquals(1, cancelled.get());

        CountDownLatch xhsLatch = new CountDownLatch(1);
        AtomicReference<ParserResult> xhsResult = new AtomicReference<>();
        parser.parse("https://www.xiaohongshu.com/explore/65a1", r -> {
            xhsResult.set(r);
            xhsLatch.countDown();
        });
        ParserResult result = awaitLatch(xhsLatch, xhsResult);
        assertTrue(result.success);
        assertEquals(XhsIntegrationStatus.INTEGRATED, xhs.getStatus());
        assertNotNull(result.data.xhsData);
        assertEquals("65a1", result.data.xhsData.workId);
    }

    @Test
    public void unifiedResultPreservesDouyinFieldsQualitiesAlbumAndLive() {
        Aweme aweme = new Aweme();
        aweme.awemeId = "7300000000000000001";
        aweme.desc = "测试标题";
        aweme.authorName = "测试作者";
        aweme.coverUrl = "https://p3.douyinpic.com/cover.jpeg";
        aweme.contentType = "image";
        aweme.qualities.add(new Quality("https://v3.douyinvod.com/1080.mp4",
                "1080p", 3000000, "1080P", "normal_1080_0"));
        Album album = new Album();
        album.live = true;
        album.urls.add("https://v3.douyinvod.com/live.mp4");
        album.coverUrls.add("https://p3.douyinpic.com/a.png");
        aweme.album = album;

        UnifiedParseResult result = UnifiedParseResult.fromDouyin(
                "https://v.douyin.com/abc/",
                "https://www.douyin.com/note/7300000000000000001", aweme);
        assertEquals(PlatformType.DOUYIN, result.platformType);
        assertEquals(aweme, result.douyinAweme);
        assertEquals("测试标题", result.title);
        assertEquals("测试作者", result.author);
        assertEquals("image", result.mediaType);
        assertEquals(1, result.images.size());
        assertEquals(1, result.imageCount);
        assertEquals(".png", result.images.get(0).extension);
        assertEquals("https://v3.douyinvod.com/live.mp4", result.images.get(0).liveVideoUrl);
        assertEquals(2, result.videos.size());
        assertEquals("1080P", result.videos.get(0).quality);
        assertEquals(".mp4", result.videos.get(1).extension);
        assertEquals(2, result.videoCount);
        assertTrue(result.videoQualities.contains("1080p"));
        assertNotNull(result.extras.get("aweme"));
    }
}
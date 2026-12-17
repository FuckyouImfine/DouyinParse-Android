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

import org.junit.Test;

public class UnifiedParserTest {

    @Test
    public void xhsAdapterReturnsExplicitNotIntegratedWithoutFakeData() {
        XhsParserAdapter adapter = new XhsParserAdapter();
        assertEquals(XhsIntegrationStatus.NOT_INTEGRATED, adapter.getStatus());
        final ParserResult[] holder = {null};
        adapter.parse("https://www.xiaohongshu.com/explore/abc", result -> holder[0] = result);
        assertNotNull(holder[0]);
        assertFalse(holder[0].success);
        assertNull("未接入时绝不能返回伪造数据", holder[0].data);
        assertEquals(XhsParserAdapter.ERROR_NOT_INTEGRATED, holder[0].errorCode);
        assertEquals("小红书解析模块尚未完成合法来源接入，请稍后使用。", holder[0].errorMessage);
        assertEquals(PlatformType.XHS, holder[0].platformType);
    }

    @Test
    public void unifiedParserDispatchesByDetectedPlatform() {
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
        UnifiedParser parser = new UnifiedParser(douyinFake, new XhsParserAdapter());
        final ParserResult[] result = {null};
        parser.parse("https://www.douyin.com/video/123", r -> result[0] = r);
        assertNotNull(result[0]);
        assertTrue(result[0].success);
        assertEquals("https://www.douyin.com/video/123", routed[0]);

        final ParserResult[] xhs = {null};
        parser.parse("https://www.xiaohongshu.com/explore/abc", r -> xhs[0] = r);
        assertNotNull(xhs[0]);
        assertFalse(xhs[0].success);
        assertEquals(XhsParserAdapter.ERROR_NOT_INTEGRATED, xhs[0].errorCode);

        final ParserResult[] unknown = {null};
        parser.parse("https://example.com/?url=douyin.com", r -> unknown[0] = r);
        assertNotNull(unknown[0]);
        assertFalse(unknown[0].success);
        assertEquals("UNSUPPORTED_HOST", unknown[0].errorCode);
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
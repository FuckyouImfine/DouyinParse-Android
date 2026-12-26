package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.model.XhsWorkData;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ParseCacheCodecTest {

    @Test
    public void roundTripDouyinPreservesQualityAlbumAndLivePairing() {
        ParseCacheEntry source = ParseCacheFixtures.douyinLiveAlbumEntry("7300000000000000001",
                1000L, 2000000000000L);
        String json = ParseCacheCodec.encode(source);
        ParseCacheEntry decoded = ParseCacheCodec.decode(json);
        assertNotNull(decoded);
        assertTrue(ParseCacheValidator.isValid(decoded));
        assertEquals(PlatformType.DOUYIN, decoded.platform);
        assertEquals("7300000000000000001", decoded.result.douyinAweme.awemeId);
        assertTrue(decoded.result.douyinAweme.album.live);
        assertEquals(2, decoded.result.douyinAweme.album.urls.size());
        assertEquals(2, decoded.result.douyinAweme.album.coverUrls.size());
        assertEquals(2, decoded.result.images.size());
        assertEquals("https://v26-web.douyinvod.com/live-1.mp4?expires=2000000000",
                decoded.result.images.get(0).liveVideoUrl);
        assertTrue(decoded.result.videos.size() >= 1);
        assertEquals("live_video", decoded.result.videos.get(0).mediaType);
        assertEquals(decoded.result.images.get(0).url,
                decoded.result.videos.get(0).extras.get("pairedImageUrl"));
        assertEquals(2, decoded.result.imageCount);
        assertEquals(2000000000000L, MediaUrlExpiry.earliestExpiry(source.result));
    }

    @Test
    public void roundTripDouyinVideoPreservesAllQualities() {
        ParseCacheEntry source = ParseCacheFixtures.douyinVideoEntry("7300000000000000002", 5000L);
        ParseCacheEntry decoded = ParseCacheCodec.decode(ParseCacheCodec.encode(source));
        assertNotNull(decoded);
        assertTrue(ParseCacheValidator.isValid(decoded));
        assertEquals(2, decoded.result.douyinAweme.qualities.size());
        Quality first = decoded.result.douyinAweme.qualities.get(0);
        assertEquals("1080p", first.ratio);
        assertEquals(2400, first.bitRate);
        assertEquals("高清", first.label);
        assertEquals("normal_1", first.gearName);
        assertEquals(2, decoded.result.videos.size());
        assertEquals("1080P", decoded.result.videos.get(0).quality);
        assertEquals("720P", decoded.result.videos.get(1).quality);
        assertEquals(100, decoded.result.douyinAweme.diggCount);
        assertEquals("MS4wLjABAAAA", decoded.result.douyinAweme.authorSecUid);
    }

    @Test
    public void roundTripXhsPreservesWorkDetailResourcesTagsAndDetailJson() {
        ParseCacheEntry source = ParseCacheFixtures.xhsEntry("65a1b2c3d4e5f6a7b8c9d0e1", 9000L);
        String json = ParseCacheCodec.encode(source);
        assertTrue(json.contains("\"workDetailText\""));
        ParseCacheEntry decoded = ParseCacheCodec.decode(json);
        assertNotNull(decoded);
        assertTrue(ParseCacheValidator.isValid(decoded));
        XhsWorkData data = decoded.result.xhsData;
        assertNotNull(data.workDetail);
        assertTrue(data.workDetail instanceof String);
        assertTrue(String.valueOf(data.workDetail).contains("65a1b2c3d4e5f6a7b8c9d0e1"));
        assertEquals("{\"raw\":true,\"workId\":\"65a1b2c3d4e5f6a7b8c9d0e1\"}", data.detailJson);
        assertEquals(2, data.mediaResources.size());
        UnifiedMediaItem image = data.mediaResources.get(0);
        assertEquals("https://sns-img-qc.xhscdn.com/img-1-original.jpg", image.originalUrl);
        assertEquals("https://sns-video-qc.xhscdn.com/live-1.mp4", image.liveVideoUrl);
        assertEquals(Boolean.TRUE, image.extras.get("liveImage"));
        assertEquals(image.url, image.extras.get("pairedImageUrl"));
        assertEquals("HD", data.mediaResources.get(1).quality);
        assertEquals(1800, data.mediaResources.get(1).bitRate);
        assertEquals(12000, ((Number) data.mediaResources.get(1).extras.get("durationMs")).intValue());
        assertEquals(2, data.tags.size());
        assertEquals("旅行", data.tags.get(0));
        assertEquals(12, data.collectedCount);
        assertEquals(34, data.likedCount);
        assertEquals(1, decoded.result.images.size());
        assertEquals(1, decoded.result.videos.size());
        assertEquals("{\"raw\":true,\"workId\":\"65a1b2c3d4e5f6a7b8c9d0e1\"}",
                decoded.result.detailJson);
    }

    @Test
    public void validatorRejectsEmptyOrMismatchedEntries() {
        ParseCacheEntry valid = ParseCacheFixtures.xhsEntry("65a100000000000000000001", 1000L);
        assertTrue(ParseCacheValidator.isValid(valid));

        ParseCacheEntry wrongKey = ParseCacheFixtures.xhsEntry("65a100000000000000000002", 1000L);
        wrongKey.cacheKey = "xhs:other";
        assertFalse(ParseCacheValidator.isValid(wrongKey));

        ParseCacheEntry empty = ParseCacheFixtures.xhsEntry("65a100000000000000000003", 1000L);
        empty.result.xhsData.mediaResources.clear();
        empty.result.images.clear();
        empty.result.videos.clear();
        assertFalse(ParseCacheValidator.isValid(empty));

        ParseCacheEntry crossPlatform = ParseCacheFixtures.douyinVideoEntry(
                "7300000000000000003", 1000L);
        crossPlatform.platform = PlatformType.XHS;
        crossPlatform.cacheKey = ParseLinkIdentity.keyFor(PlatformType.XHS,
                crossPlatform.workId);
        assertFalse(ParseCacheValidator.isValid(crossPlatform));

        ParseCacheEntry failure = ParseCacheFixtures.douyinVideoEntry(
                "7300000000000000004", 1000L);
        failure.result = null;
        assertFalse(ParseCacheValidator.isValid(failure));
    }
}
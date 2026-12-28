package com.douyinparse.app.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadRedirectPolicy;
import com.douyinparse.app.download.DownloadTaskFactory;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.util.DownloadCenter;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouCacheAndHistoryTest {

    private static final String WORK_ID = "123456789012345678";
    private static final String MEDIA_HOST = "v1.kwimgs.com";

    @Test
    public void codecRoundTripsKuaishouVideoAndValidatorUsesExactTrustedMediaHosts() {
        ParseCacheEntry source = kuaishouEntry(mockVideo());
        String json = ParseCacheCodec.encode(source);
        assertTrue(json.contains("\"codecVersion\":\"parse-cache-codec-2\""));
        assertTrue(json.contains("\"kuaishouData\""));
        assertFalse(json.toLowerCase().contains("\"original\""));

        ParseCacheEntry decoded = ParseCacheCodec.decode(json);
        assertNotNull(decoded);
        assertEquals(PlatformType.KUAISHOU, decoded.platform);
        assertEquals(WORK_ID, decoded.workId);
        assertEquals("kuaishou:" + WORK_ID, decoded.cacheKey);
        KuaishouWorkData data = decoded.result.kuaishouData;
        assertNotNull(data);
        assertEquals("video", data.mediaType);
        assertEquals("合成视频文案", data.caption);
        assertEquals("合成作者", data.authorName);
        assertEquals("pc-html", data.parserVariant);
        assertEquals(1, data.mediaResources.size());
        assertEquals("", data.mediaResources.get(0).quality);
        assertEquals(".mp4", data.mediaResources.get(0).extension);
        assertTrue(decoded.result.imageQualities.isEmpty());
        assertTrue(decoded.result.videoQualities.isEmpty());

        Set<String> trusted = Collections.singleton(MEDIA_HOST);
        assertTrue(ParseCacheValidator.isValid(decoded, trusted));
        // 生产入口媒体信任集合当前为空：未确认媒体 Host 的快手条目必须 fail-closed。
        assertFalse(ParseCacheValidator.isValid(decoded));
        assertFalse(ParseCacheValidator.isValid(decoded,
                Collections.singleton("evil.v1.kwimgs.com")));
        assertFalse(ParseCacheValidator.isValid(decoded,
                Collections.singleton("kwimgs.com")));
        assertFalse(ParseCacheValidator.isValid(decoded,
                Collections.singleton("www.kuaishou.com")));
    }

    @Test
    public void codecRoundTripsKuaishouGalleryAndRejectsUntrustedMedia() {
        KuaishouWorkData gallery = mockGallery();
        ParseCacheEntry source = kuaishouEntry(gallery);
        ParseCacheEntry decoded = ParseCacheCodec.decode(ParseCacheCodec.encode(source));
        assertNotNull(decoded);
        KuaishouWorkData data = decoded.result.kuaishouData;
        assertEquals("gallery", data.mediaType);
        assertEquals(2, data.mediaResources.size());
        assertEquals(2, decoded.result.imageCount);
        assertEquals(0, decoded.result.videoCount);
        assertEquals("https://v1.kwimgs.com/atlas/1.jpg", decoded.result.images.get(0).url);
        assertEquals("", decoded.result.images.get(0).quality);
        assertTrue(decoded.result.imageQualities.isEmpty());
        Set<String> trusted = new HashSet<>(Arrays.asList(MEDIA_HOST));
        assertTrue(ParseCacheValidator.isValid(decoded, trusted));
        assertFalse(ParseCacheValidator.isValid(decoded));

        // 一项未确认媒体 host 即使同集合有其它可信 host 也必须整条拒绝。
        Set<String> partial = new HashSet<>(Arrays.asList(MEDIA_HOST, "cdn.example.com"));
        KuaishouWorkData mixed = mockGallery();
        mixed.mediaResources.get(1).url = "https://evil.v1.kwimgs.com/atlas/2.jpg";
        assertFalse(ParseCacheValidator.isValid(kuaishouEntry(mixed), partial));
    }

    @Test
    public void legacyCodecVersionStillDecodesAndUnknownVersionIsRejected() {
        ParseCacheEntry douyin = ParseCacheFixtures.douyinVideoEntry("7300000000000000009", 1000L);
        String json = ParseCacheCodec.encode(douyin);
        assertTrue(json.contains("\"codecVersion\":\"parse-cache-codec-2\""));
        String legacy = json.replace("\"codecVersion\":\"parse-cache-codec-2\"",
                "\"codecVersion\":\"parse-cache-codec-1\"");
        ParseCacheEntry decodedLegacy = ParseCacheCodec.decode(legacy);
        assertNotNull(decodedLegacy);
        assertEquals(PlatformType.DOUYIN, decodedLegacy.platform);
        assertTrue(ParseCacheValidator.isValid(decodedLegacy));

        String unknown = json.replace("\"codecVersion\":\"parse-cache-codec-2\"",
                "\"codecVersion\":\"parse-cache-codec-99\"");
        assertNull(ParseCacheCodec.decode(unknown));
    }

    @Test
    public void downloadPolicySeparatesPageAndMediaHostsAndFailsClosed() {
        // 生产媒体信任集合当前为空：媒体下载域名一律拒绝。
        assertFalse(DownloadRedirectPolicy.isTrusted(PlatformType.KUAISHOU, "v1.kwimgs.com"));
        assertFalse(DownloadRedirectPolicy.isTrusted(PlatformType.KUAISHOU, "kwimgs.com"));
        assertFalse(DownloadRedirectPolicy.isTrusted(PlatformType.KUAISHOU, "www.kuaishou.com"));
        assertFalse(DownloadRedirectPolicy.isTrusted(PlatformType.KUAISHOU, "evil.kuaishou.com"));
        // 页面作用域只用于 Referer 判定，按精确页面 Host 白名单匹配。
        assertTrue(DownloadRedirectPolicy.isPlatformOwnedHost(PlatformType.KUAISHOU,
                "www.kuaishou.com"));
        assertTrue(DownloadRedirectPolicy.isPlatformOwnedHost(PlatformType.KUAISHOU,
                "v.m.chenzhongtech.com"));
        assertFalse(DownloadRedirectPolicy.isPlatformOwnedHost(PlatformType.KUAISHOU,
                "evil.kuaishou.com"));
        assertFalse(DownloadRedirectPolicy.isPlatformOwnedHost(PlatformType.KUAISHOU,
                "unknown.chenzhongtech.com"));
        assertFalse(DownloadRedirectPolicy.isPlatformOwnedHost(PlatformType.KUAISHOU,
                "v1.kwimgs.com"));
        assertEquals("https://www.kuaishou.com/",
                DownloadRedirectPolicy.referer(PlatformType.KUAISHOU));
    }

    @Test
    public void historyRecordPersistsKuaishouPlatformAndDownloadFactoryBuildsTasks() {
        try {
            JSONObject json = new JSONObject();
            json.put("aweme_id", WORK_ID);
            json.put("url", "https://www.kuaishou.com/short-video/" + WORK_ID);
            json.put("title", "合成视频文案");
            json.put("author", "合成作者");
            json.put("cover", "https://v1.kwimgs.com/cover.jpg");
            json.put("type", "video");
            json.put("quality", "");
            json.put("count", 0);
            json.put("time", 1700000000000L);
            json.put("platform", "kuaishou");
            HistoryRecord record = HistoryRecord.fromJson(json);
            assertEquals("kuaishou", record.platform);
            assertEquals(WORK_ID, record.awemeId);
            assertEquals("kuaishou", record.toJson().getString("platform"));

            UnifiedParseResult result = kuaishouEntry(mockVideo()).result;
            List<DownloadCenter.Task> selected = DownloadTaskFactory.createForSelected(
                    result, 0, false, Collections.emptySet(), "kuaishou:" + WORK_ID);
            assertEquals(1, selected.size());
            DownloadCenter.Task videoTask = selected.get(0);
            assertEquals(DownloadCenter.Kind.VIDEO, videoTask.kind);
            assertEquals(PlatformType.KUAISHOU, videoTask.platformType);
            assertEquals(result.videos.get(0).url, videoTask.url);
            assertEquals("猫の梦", videoTask.targetDirectory);
            assertEquals("kuaishou:" + WORK_ID, videoTask.cacheKey);

            UnifiedParseResult gallery = kuaishouEntry(mockGallery()).result;
            List<DownloadCenter.Task> all = DownloadTaskFactory.createForSelected(
                    gallery, 0, false, Collections.emptySet(), "kuaishou:" + WORK_ID);
            assertEquals(2, all.size());
            assertEquals(DownloadCenter.Kind.IMAGE, all.get(0).kind);
            assertEquals(PlatformType.KUAISHOU, all.get(0).platformType);
            assertEquals(gallery.images.get(0).url, all.get(0).url);
            assertEquals(gallery.images.get(1).url, all.get(1).url);
            assertEquals("猫の梦", all.get(0).targetDirectory);

            List<DownloadCenter.Task> picked = DownloadTaskFactory.createForSelected(
                    gallery, 0, true, Collections.singleton(1), "kuaishou:" + WORK_ID);
            assertEquals(1, picked.size());
            assertEquals(gallery.images.get(1).url, picked.get(0).url);

            List<DownloadCenter.Task> preview = DownloadTaskFactory.createForPreview(
                    gallery, gallery.images.get(1).url, 1, "kuaishou:" + WORK_ID);
            assertEquals(1, preview.size());
            assertEquals(DownloadCenter.Kind.IMAGE, preview.get(0).kind);
            assertEquals(gallery.images.get(1).url, preview.get(0).url);
            assertEquals("猫の梦", preview.get(0).targetDirectory);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static ParseCacheEntry kuaishouEntry(KuaishouWorkData data) {
        ParseCacheEntry entry = new ParseCacheEntry();
        entry.platform = PlatformType.KUAISHOU;
        entry.workId = data.workId;
        entry.cacheKey = ParseLinkIdentity.keyFor(PlatformType.KUAISHOU, data.workId);
        entry.originalUrl = "https://v.kuaishou.com/Abcd1234";
        entry.normalizedUrl = "https://v.kuaishou.com/Abcd1234";
        entry.resolvedUrl = data.resolvedUrl;
        entry.resolvedHost = "www.kuaishou.com";
        entry.redirectCount = 1;
        entry.fetchedAt = 1700000000000L;
        entry.expiresAt = entry.fetchedAt + ParseCachePolicy.CACHE_TTL_MS;
        entry.lastAccessAt = entry.fetchedAt;
        entry.status = ParseCachePolicy.STATUS_SUCCESS;
        entry.result = UnifiedParseResult.fromKuaishou(entry.originalUrl, data.resolvedUrl, data);
        return entry;
    }

    private static KuaishouWorkData mockVideo() {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = WORK_ID;
        data.sourceUrl = "https://www.kuaishou.com/short-video/" + WORK_ID;
        data.resolvedUrl = data.sourceUrl;
        data.canonicalUrl = data.sourceUrl;
        data.authorId = "123";
        data.authorName = "合成作者";
        data.title = "合成视频文案";
        data.caption = "合成视频文案";
        data.coverUrl = "https://" + MEDIA_HOST + "/cover.jpg";
        data.mediaType = "video";
        data.parserVariant = "pc-html";
        data.publishTimestampMillis = 1700000000000L;
        data.likeCount = 7;
        data.viewCount = 99;
        data.detailJson = "{\"workId\":\"" + WORK_ID + "\"}";
        UnifiedMediaItem video = new UnifiedMediaItem();
        video.url = "https://" + MEDIA_HOST + "/video.mp4";
        video.originalUrl = video.url;
        video.mediaType = "video";
        video.quality = "";
        video.extension = ".mp4";
        video.index = 0;
        video.title = data.title;
        video.coverUrl = data.coverUrl;
        video.thumbnailUrl = data.coverUrl;
        data.mediaResources.add(video);
        return data;
    }

    private static KuaishouWorkData mockGallery() {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = WORK_ID;
        data.sourceUrl = "https://www.kuaishou.com/fw/photo/" + WORK_ID;
        data.resolvedUrl = data.sourceUrl;
        data.canonicalUrl = "https://www.kuaishou.com/short-video/" + WORK_ID;
        data.authorId = "5566";
        data.authorName = "图集作者";
        data.title = "合订图集";
        data.caption = "合订图集";
        data.coverUrl = "https://" + MEDIA_HOST + "/cover.jpg";
        data.mediaType = "gallery";
        data.parserVariant = "app-html";
        data.detailJson = "{\"workId\":\"" + WORK_ID + "\"}";
        for (int i = 1; i <= 2; i++) {
            UnifiedMediaItem image = new UnifiedMediaItem();
            image.url = "https://" + MEDIA_HOST + "/atlas/" + i + ".jpg";
            image.originalUrl = image.url;
            image.mediaType = "image";
            image.quality = "";
            image.extension = ".jpg";
            image.index = i - 1;
            image.title = data.title;
            image.coverUrl = data.coverUrl;
            image.thumbnailUrl = data.coverUrl;
            data.mediaResources.add(image);
        }
        return data;
    }
}
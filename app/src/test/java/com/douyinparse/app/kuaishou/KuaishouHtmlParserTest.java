package com.douyinparse.app.kuaishou;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.kuaishou.parser.KuaishouException;
import com.douyinparse.app.kuaishou.parser.KuaishouHtmlParser;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouHtmlParserTest {

    private static final String WORK_ID = "123456789012345678";
    private static final String TRUSTED_MEDIA = "v1.kwimgs.com";

    @Test
    public void parsesPcApolloVideoWithTrustedExactMediaHost() throws Exception {
        String html = "<html><script>window.__APOLLO_STATE__ = {"
                + "\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + WORK_ID + "\": {"
                + "\"id\": \"" + WORK_ID + "\","
                + "\"caption\": \"合成视频文案\","
                + "\"coverUrl\": \"https://v1.kwimgs.com/cover.jpg?sign=abc\","
                + "\"photoUrl\": \"https://v1.kwimgs.com/video.mp4?sign=abc\","
                + "\"duration\": 12000,"
                + "\"realLikeCount\": 7,"
                + "\"viewCount\": 99,"
                + "\"timestamp\": 1700000000000,"
                + "\"photoType\": \"video\","
                + "\"width\": 720,"
                + "\"height\": 1280"
                + "},"
                + "\"VisionVideoDetailAuthor:123\": {\"id\": \"123\", \"name\": \"合成作者\"}"
                + "}};</script></html>";
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID,
                Collections.singleton(TRUSTED_MEDIA));
        assertEquals(WORK_ID, data.workId);
        assertEquals("pc-html", data.parserVariant);
        assertEquals("video", data.mediaType);
        assertFalse(data.singleImage);
        assertEquals("合成视频文案", data.title);
        assertEquals("合成视频文案", data.caption);
        assertEquals("123", data.authorId);
        assertEquals("合成作者", data.authorName);
        assertEquals("https://v1.kwimgs.com/cover.jpg?sign=abc", data.coverUrl);
        assertEquals(7, data.likeCount);
        assertEquals(99, data.viewCount);
        assertEquals(-1, data.commentCount);
        assertEquals(-1, data.shareCount);
        assertEquals(12000L, data.durationMs);
        assertEquals(1700000000000L, data.publishTimestampMillis);
        assertEquals(1, data.mediaResources.size());
        UnifiedMediaItem media = data.mediaResources.get(0);
        assertEquals("https://v1.kwimgs.com/video.mp4?sign=abc", media.url);
        assertEquals("video", media.mediaType);
        assertEquals("", media.quality);
        assertEquals(".mp4", media.extension);
        assertEquals("合成视频文案", media.title);
        assertEquals("https://v1.kwimgs.com/cover.jpg?sign=abc", media.coverUrl);
        assertEquals(720, ((Number) media.extras.get("width")).intValue());
        assertEquals(1280, ((Number) media.extras.get("height")).intValue());
        assertEquals(12000L, ((Number) media.extras.get("durationMs")).longValue());
        assertTrue(Boolean.TRUE.equals(data.detailJson.contains(WORK_ID)));

        UnifiedParseResult result = UnifiedParseResult.fromKuaishou(
                "https://www.kuaishou.com/short-video/" + WORK_ID,
                "https://www.kuaishou.com/short-video/" + WORK_ID, data);
        assertEquals(PlatformType.KUAISHOU, result.platformType);
        assertNotNull(result.kuaishouData);
        assertEquals("video", result.mediaType);
        assertEquals(1, result.videoCount);
        assertEquals(0, result.imageCount);
        assertEquals(1, result.videos.size());
        assertTrue(result.images.isEmpty());
        assertTrue(result.imageQualities.isEmpty());
        assertTrue(result.videoQualities.isEmpty());
        assertEquals(WORK_ID, result.extras.get("kuaishouWorkId"));
        assertEquals("合成作者", result.author);
        assertEquals("合成视频文案", result.description);
        assertFalse(String.valueOf(result.extras).toLowerCase().contains("original"));
        assertFalse(data.detailJson.toLowerCase().contains("original"));
    }

    @Test
    public void productionMediaPolicyMatchesVerifiedExactHostsAndStillFailsClosedOnUnknownHosts()
            throws Exception {
        String verifiedPcHost = "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com";
        KuaishouWorkData realHostData = KuaishouHtmlParser.parse(pcVideoHtml(verifiedPcHost),
                "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID);
        assertEquals(verifiedPcHost, java.net.URI.create(
                realHostData.mediaResources.get(0).url).getHost());
        assertEquals("p23.a.yximgs.com", java.net.URI.create(realHostData.coverUrl).getHost());

        String[] untrustedHosts = {
                "p3.a.yximgs.com", "p4.a.yximgs.com", "p5.a.yximgs.com",
                "p5-pro.a.yximgs.com", "txmov2.a.kwimgs.com", "tymov2.a.kwimgs.com",
                "p66.a.kwimgs.com", "www.kuaishou.com",
                "another-label.djvod.ndcimgs.com"
        };
        for (String host : untrustedHosts) {
            try {
                KuaishouHtmlParser.parse(pcVideoHtml(host),
                        "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID);
                fail("生产策略必须拒绝未确认 Host: " + host);
            } catch (KuaishouException e) {
                assertEquals("KUAISHOU_MEDIA_UNTRUSTED", e.code);
            }
        }
    }

    @Test
    public void explicitExactMediaHostSetParsesPcVideoWithoutAnyWildcardRule() throws Exception {
        String pcHost = "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com";
        Set<String> explicitHosts = new java.util.HashSet<>(
                Arrays.asList(pcHost, "p23.a.yximgs.com"));
        KuaishouWorkData data = KuaishouHtmlParser.parse(pcVideoHtml(pcHost),
                "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID, explicitHosts);
        assertEquals("pc-html", data.parserVariant);
        assertEquals("video", data.mediaType);
        assertEquals(1, data.mediaResources.size());
        assertEquals("https://" + pcHost + "/upic/video.mp4?tt=b",
                data.mediaResources.get(0).url);
        assertEquals("https://p23.a.yximgs.com/cover.jpg", data.coverUrl);
        assertEquals(20631, data.likeCount);
        assertEquals(7033L, data.durationMs);
        assertEquals(1583499239363L, data.publishTimestampMillis);

        // 显式集合只按精确 Host 匹配：同后缀的其他 label 仍必须拒绝。
        String siblingHost = "other-label.djvod.ndcimgs.com";
        try {
            KuaishouHtmlParser.parse(pcVideoHtml(siblingHost),
                    "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID, explicitHosts);
            fail("通配/后缀推导必须禁止: " + siblingHost);
        } catch (KuaishouException e) {
            assertEquals("KUAISHOU_MEDIA_UNTRUSTED", e.code);
        }
    }

    private static String pcVideoHtml(String videoHost) {
        return "<html><script>window.__APOLLO_STATE__={\"defaultClient\":{"
                + "\"VisionVideoDetailPhoto:" + WORK_ID + "\":{"
                + "\"id\":\"" + WORK_ID + "\","
                + "\"caption\":\"真实PC页视频\","
                + "\"coverUrl\":\"https://p23.a.yximgs.com/cover.jpg\","
                + "\"photoUrl\":\"https://" + videoHost + "/upic/video.mp4?tt=b\","
                + "\"duration\":7033,"
                + "\"realLikeCount\":20631,"
                + "\"timestamp\":1583499239363,"
                + "\"photoType\":\"VIDEO\""
                + "}}};</script></html>";
    }

    @Test
    public void parsesAppSingleImageAndRequiresExactMediaHost() throws Exception {
        String html = appHtml("{\"photo\": {"
                + "\"photoId\": \"" + WORK_ID + "\","
                + "\"caption\": \"合订单图\","
                + "\"coverUrls\": [{\"url\": \"https://img.kwaicdn.com/single.jpg?token=x\"}],"
                + "\"userName\": \"单图作者\","
                + "\"userEid\": \"223344\","
                + "\"likeCount\": 3,"
                + "\"viewCount\": 4,"
                + "\"commentCount\": 5,"
                + "\"shareCount\": 6,"
                + "\"timestamp\": 1700000000000,"
                + "\"photoType\": \"photo\","
                + "\"width\": 1080,"
                + "\"height\": 1440,"
                + "\"ext_params\": {\"single\": true}"
                + "}}");
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                "https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID, WORK_ID,
                Collections.singleton("img.kwaicdn.com"));
        assertEquals("app-html", data.parserVariant);
        assertEquals("image", data.mediaType);
        assertTrue(data.singleImage);
        assertEquals("单图作者", data.authorName);
        assertEquals("223344", data.authorId);
        assertEquals(3, data.likeCount);
        assertEquals(4, data.viewCount);
        assertEquals(5, data.commentCount);
        assertEquals(6, data.shareCount);
        assertEquals(1, data.mediaResources.size());
        UnifiedMediaItem media = data.mediaResources.get(0);
        assertEquals("https://img.kwaicdn.com/single.jpg?token=x", media.url);
        assertEquals("image", media.mediaType);
        assertEquals("", media.quality);
        assertEquals(".jpg", media.extension);
        assertEquals("https://img.kwaicdn.com/single.jpg?token=x", data.coverUrl);

        UnifiedParseResult result = UnifiedParseResult.fromKuaishou("https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID,
                "https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID, data);
        assertEquals(1, result.imageCount);
        assertEquals(0, result.videoCount);
        assertEquals(1, result.images.size());
        assertEquals("image", result.mediaType);

        // 使用另一精确 host 集合时，img.kwaicdn.com 不在集合内必须拒绝。
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", html,
                Collections.singleton("v1.kwimgs.com"));
        // 页面 host 不得自动成为媒体信任 host。
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", html,
                Collections.singleton("v.m.chenzhongtech.com"));
        // 生产入口默认空媒体信任集，必须 fail-closed。
        try {
            KuaishouHtmlParser.parse(html,
                    "https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID, WORK_ID);
            fail("expected KUAISHOU_MEDIA_UNTRUSTED");
        } catch (KuaishouException e) {
            assertEquals("KUAISHOU_MEDIA_UNTRUSTED", e.code);
        }
    }

    @Test
    public void parsesAppAtlasDeduplicatesAndKeepsOrder() throws Exception {
        StringBuilder list = new StringBuilder();
        list.append("\"1.jpg\", \"2.jpg\", \"2.jpg\", \"/3.jpg\"");
        String html = appHtml("{\"photo\": {"
                + "\"photoId\": \"" + WORK_ID + "\","
                + "\"caption\": \"合订图集\","
                + "\"coverUrls\": [{\"url\": \"https://v1.kwimgs.com/cover.jpg\"}],"
                + "\"userName\": \"图集作者\","
                + "\"userEid\": \"5566\","
                + "\"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": [\"https://v1.kwimgs.com/atlas/\"],"
                + "\"list\": [" + list + "]"
                + "}}}}");
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                "https://www.kuaishou.com/fw/photo/" + WORK_ID, WORK_ID,
                Collections.singleton(TRUSTED_MEDIA));
        assertEquals("gallery", data.mediaType);
        assertFalse(data.singleImage);
        assertEquals(3, data.mediaResources.size());
        assertEquals("https://v1.kwimgs.com/atlas/1.jpg", data.mediaResources.get(0).url);
        assertEquals("https://v1.kwimgs.com/atlas/2.jpg", data.mediaResources.get(1).url);
        assertEquals("https://v1.kwimgs.com/atlas/3.jpg", data.mediaResources.get(2).url);
        for (int i = 0; i < data.mediaResources.size(); i++) {
            UnifiedMediaItem item = data.mediaResources.get(i);
            assertEquals(i, item.index);
            assertEquals("image", item.mediaType);
            assertEquals("", item.quality);
            assertEquals(".jpg", item.extension);
            assertEquals("合订图集", item.title);
            assertEquals("https://v1.kwimgs.com/cover.jpg", item.thumbnailUrl);
        }
        UnifiedParseResult result = UnifiedParseResult.fromKuaishou(
                "https://www.kuaishou.com/fw/photo/" + WORK_ID,
                "https://www.kuaishou.com/fw/photo/" + WORK_ID, data);
        assertEquals("gallery", result.mediaType);
        assertEquals(3, result.imageCount);
        assertEquals(0, result.videoCount);
        assertEquals(3, result.images.size());
        assertTrue(result.videoQualities.isEmpty());
        assertTrue(result.imageQualities.isEmpty());
    }

    @Test
    public void atlasFailsClosedWhenAnyItemUnsafeOrUntrustedInsteadOfReturningPartialGallery() {
        // 任意一张图片路径非法时，不得静默跳过并返回不完整图集。
        String unsafeItem = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": [\"https://v1.kwimgs.com/atlas/\"], "
                + "\"list\": [\"1.jpg\", \"../evil.jpg\", \"3.jpg\"]}}}}");
        assertParseError("KUAISHOU_NO_MEDIA", unsafeItem,
                Collections.singleton(TRUSTED_MEDIA));

        // 任意一张图片 Host 不可信时，整条图集必须拒绝，不能只返回可信子集。
        String mixedHosts = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": [\"https://v1.kwimgs.com/atlas/\"], "
                + "\"list\": [\"1.jpg\", \"https://evil.v1.kwimgs.com/atlas/2.jpg\", \"3.jpg\"]}}}}");
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", mixedHosts,
                Collections.singleton(TRUSTED_MEDIA));
    }

    @Test
    public void atlasRejectsMoreThanOneHundredAndAllUntrustedHosts() {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < 101; i++) {
            if (i > 0) {
                list.append(',');
            }
            list.append('"').append(i).append(".jpg\"");
        }
        String tooMany = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": \"https://v1.kwimgs.com/atlas/\", "
                + "\"list\": [" + list + "]}}}}");
        assertParseError("KUAISHOU_MEDIA_LIMIT_EXCEEDED", tooMany,
                Collections.singleton(TRUSTED_MEDIA));

        String untrusted = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": \"https://evil.v1.kwimgs.com/atlas/\", "
                + "\"list\": [\"1.jpg\", \"2.jpg\"]}}}}");
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", untrusted,
                Collections.singleton(TRUSTED_MEDIA));

        String candidatesOnly = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": \"https://kwimgs.com/atlas/\", "
                + "\"list\": [\"1.jpg\"]}}}}");
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", candidatesOnly,
                Collections.singleton("kwimgs.com"));
    }

    @Test
    public void rejectsMissingMarkerMalformedJsonWrongIdAndNoMedia() {
        assertParseError("KUAISHOU_HTML_PARSE_ERROR", "", Collections.singleton(TRUSTED_MEDIA));
        assertParseError("KUAISHOU_HTML_PARSE_ERROR",
                "<html><body>no state marker</body></html>", Collections.singleton(TRUSTED_MEDIA));
        assertParseError("KUAISHOU_HTML_PARSE_ERROR",
                "<script>window.INIT_STATE = {not-json};</script>",
                Collections.singleton(TRUSTED_MEDIA));
        assertParseError("KUAISHOU_HTML_PARSE_ERROR",
                "<script>window.INIT_STATE = null;</script>",
                Collections.singleton(TRUSTED_MEDIA));

        String wrongId = appHtml("{\"photo\": {\"photoId\": \"999999999999999999\", "
                + "\"ext_params\": {\"single\": true}, "
                + "\"coverUrl\": \"https://v1.kwimgs.com/a.jpg\"}}");
        assertParseError("KUAISHOU_ID_MISMATCH", wrongId, Collections.singleton(TRUSTED_MEDIA));

        String noMedia = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"caption\": \"no media\", \"ext_params\": {\"single\": false}}}");
        assertParseError("KUAISHOU_NO_MEDIA", noMedia, Collections.singleton(TRUSTED_MEDIA));

        String pcNoUrl = "<script>window.__APOLLO_STATE__ = {\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + WORK_ID + "\": {\"id\": \"" + WORK_ID
                + "\", \"caption\": \"no url\"}}};</script>";
        assertParseError("KUAISHOU_NO_MEDIA", pcNoUrl, Collections.singleton(TRUSTED_MEDIA));
    }

    @Test
    public void rejectsPageHostMediaCandidateRootAndOversizedHtml() {
        String pageHostMedia = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": true}, "
                + "\"coverUrl\": \"https://www.kuaishou.com/media/video.jpg\"}}");
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", pageHostMedia,
                Collections.singleton(TRUSTED_MEDIA));
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", pageHostMedia,
                Collections.singleton("v1.kwimgs.com"));
        try {
            KuaishouHtmlParser.parse(pageHostMedia,
                    "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID);
            fail("expected production fail-closed");
        } catch (KuaishouException e) {
            assertEquals("KUAISHOU_MEDIA_UNTRUSTED", e.code);
        }

        String httpMedia = appHtml("{\"photo\": {\"photoId\": \"" + WORK_ID
                + "\", \"ext_params\": {\"single\": true}, "
                + "\"coverUrl\": \"http://v1.kwimgs.com/a.jpg\"}}");
        assertParseError("KUAISHOU_NO_MEDIA", httpMedia, Collections.singleton(TRUSTED_MEDIA));

        char[] padding = new char[KuaishouHtmlParser.MAX_HTML_BYTES + 16];
        Arrays.fill(padding, ' ');
        String huge = "<script>window.INIT_STATE = {}</script>" + new String(padding);
        assertParseError("KUAISHOU_HTML_PARSE_ERROR", huge,
                Collections.singleton(TRUSTED_MEDIA));
    }

    private static final String TOKEN = "3xbrvyvx9tc925y";

    @Test
    public void parsesRealAppVideoFromWrappedInitStateWithShareInfoToken() throws Exception {
        String state = "{\"3xbrvyvx9tc925yabc\": {"
                + "\"result\": 1, \"counts\": \"abc\", \"serialInfo\": {},"
                + "\"photo\": {"
                + "\"photoId\": \"5190398593148509793\","
                + "\"share_info\": \"userId=3x4rr2tuikyzc82&photoId=" + TOKEN + "\","
                + "\"photoType\": \"VIDEO\","
                + "\"caption\": \"真实结构视频文案\","
                + "\"userName\": \"快手作者\","
                + "\"userEid\": \"3x4rr2tuikyzc82\","
                + "\"likeCount\": 1876, \"viewCount\": 5200, \"commentCount\": 1142,"
                + "\"forwardCount\": 339,"
                + "\"timestamp\": 1700000000000, \"duration\": 7033,"
                + "\"width\": 720, \"height\": 1280,"
                + "\"mainMvUrls\": ["
                + "{\"cdn\": \"txmov2.a.kwimgs.com\", \"url\": \"https://txmov2.a.kwimgs.com/upic/video.mp4\"},"
                + "{\"cdn\": \"tymov2.a.kwimgs.com\", \"url\": \"https://tymov2.a.kwimgs.com/upic/video.mp4\"}],"
                + "\"coverUrls\": [{\"cdn\": \"p3.a.yximgs.com\", \"url\": \"https://p3.a.yximgs.com/upic/cover.jpg\"}],"
                + "\"headUrls\": [{\"cdn\": \"p66.a.kwimgs.com\", \"url\": \"https://p66.a.kwimgs.com/upic/head.jpg\"}],"
                + "\"ext_params\": {\"video\": {\"duration\": 7033}}"
                + "}}}";
        String url = "https://v.m.chenzhongtech.com/fw/photo/" + TOKEN + "?photoId=" + TOKEN;
        Set<String> explicitHosts = new java.util.HashSet<>(Arrays.asList(
                "txmov2.a.kwimgs.com", "p3.a.yximgs.com", "p66.a.kwimgs.com"));
        KuaishouWorkData data = KuaishouHtmlParser.parse(appHtml(state), url, TOKEN, explicitHosts);
        assertEquals(TOKEN, data.workId);
        assertEquals("app-html", data.parserVariant);
        assertEquals("VIDEO", data.rawPhotoType);
        assertEquals("video", data.mediaType);
        assertFalse(data.singleImage);
        assertEquals("真实结构视频文案", data.caption);
        assertEquals("快手作者", data.authorName);
        assertEquals("3x4rr2tuikyzc82", data.authorId);
        assertEquals("https://p3.a.yximgs.com/upic/cover.jpg", data.coverUrl);
        assertEquals(1876, data.likeCount);
        assertEquals(5200, data.viewCount);
        assertEquals(1142, data.commentCount);
        assertEquals(-1, data.shareCount);
        assertEquals(7033L, data.durationMs);
        assertEquals(1, data.mediaResources.size());
        UnifiedMediaItem media = data.mediaResources.get(0);
        assertEquals("video", media.mediaType);
        assertEquals("https://txmov2.a.kwimgs.com/upic/video.mp4", media.url);
        assertEquals(".mp4", media.extension);
        assertEquals(7033L, ((Number) media.extras.get("durationMs")).longValue());
        assertEquals(720, ((Number) media.extras.get("width")).intValue());
        assertEquals(1280, ((Number) media.extras.get("height")).intValue());
    }

    @Test
    public void parsesRealAppSingleImageWithObjectSingleAndObservedCdn() throws Exception {
        String state = "{\"wrapper\": {\"result\": 1, \"counts\": \"abc\", \"photo\": {"
                + "\"photoId\": \"5171071594146187557\","
                + "\"share_info\": \"userId=3x4rr2tuikyzc82&photoId=3xxkqegxgaex5aw\","
                + "\"photoType\": \"SINGLE_PICTURE\","
                + "\"singlePicture\": true,"
                + "\"caption\": \"真实结构单图\","
                + "\"userName\": \"单图作者\", \"userEid\": \"3x4rr2tuikyzc82\","
                + "\"likeCount\": 257, \"viewCount\": 1800, \"commentCount\": 27,"
                + "\"shareCount\": 12, \"forwardCount\": 3,"
                + "\"timestamp\": 1700000000000, \"width\": 3024, \"height\": 4032,"
                + "\"coverUrls\": ["
                + "{\"cdn\": \"p2.a.yximgs.com\", \"url\": \"https://p2.a.yximgs.com/upic/single.jpg\"},"
                + "{\"cdn\": \"p23.a.yximgs.com\", \"url\": \"https://p23.a.yximgs.com/upic/single.jpg\"}],"
                + "\"headUrls\": [{\"cdn\": \"p66.a.kwimgs.com\", \"url\": \"https://p66.a.kwimgs.com/upic/head.jpg\"}],"
                + "\"ext_params\": {\"single\": {\"cdnList\": [{\"cdn\": \"p5.a.yximgs.com\"},"
                + " {\"cdn\": \"p2.a.yximgs.com\"}]}}"
                + "}}}";
        Set<String> explicitHosts = new java.util.HashSet<>(Arrays.asList(
                "p2.a.yximgs.com", "p23.a.yximgs.com", "p66.a.kwimgs.com"));
        KuaishouWorkData data = KuaishouHtmlParser.parse(appHtml(state),
                "https://v.m.chenzhongtech.com/fw/photo/3xxkqegxgaex5aw?photoId=3xxkqegxgaex5aw",
                "3xxkqegxgaex5aw", explicitHosts);
        assertEquals("image", data.mediaType);
        assertTrue(data.singleImage);
        assertEquals("https://p2.a.yximgs.com/upic/single.jpg", data.coverUrl);
        assertEquals(1, data.mediaResources.size());
        UnifiedMediaItem media = data.mediaResources.get(0);
        assertEquals("image", media.mediaType);
        assertEquals("https://p2.a.yximgs.com/upic/single.jpg", media.url);
        assertEquals(".jpg", media.extension);
        assertEquals(257, data.likeCount);
        assertEquals(12, data.shareCount);
        assertEquals(27, data.commentCount);
    }

    @Test
    public void parsesAppAtlasWithRealCdnHostArrayAndShareInfoToken() throws Exception {
        String token = "3xatlas123456789";
        String state = "{\"wrapper\": {\"photo\": {"
                + "\"photoId\": \"7000000000000000001\","
                + "\"share_info\": \"userId=3x4rr2tuikyzc82&photoId=" + token + "\","
                + "\"photoType\": \"VERTICAL_ATLAS\","
                + "\"caption\": \"图集\", \"userName\": \"图集作者\","
                + "\"coverUrls\": [{\"url\": \"https://p2.a.yximgs.com/upic/cover.jpg\"}],"
                + "\"ext_params\": {\"atlas\": {\"cdn\": [\"p2.a.yximgs.com\", \"p23.a.yximgs.com\"],"
                + "\"list\": [\"/upic/1.jpg\", \"/upic/2.jpg\"]}}}}}";
        Set<String> explicitHosts = new java.util.HashSet<>(Arrays.asList(
                "p2.a.yximgs.com", "p23.a.yximgs.com"));
        KuaishouWorkData data = KuaishouHtmlParser.parse(appHtml(state),
                "https://v.m.chenzhongtech.com/fw/photo/" + token, token, explicitHosts);
        assertEquals("gallery", data.mediaType);
        assertEquals(2, data.mediaResources.size());
        assertEquals("https://p2.a.yximgs.com/upic/1.jpg", data.mediaResources.get(0).url);
        assertEquals("https://p2.a.yximgs.com/upic/2.jpg", data.mediaResources.get(1).url);
    }

    @Test
    public void parsesRealHorizontalAtlasSiblingStructureInsteadOfTreatingAsSingle() throws Exception {
        String token = "3xatlas123456789";
        String state = "{\"tusjoh.0sftu0abc\": {\"result\": 1, \"atlas\": {"
                + "\"cdn\": [\"evil.example\", \"p2.a.yximgs.com\"],"
                + "\"list\": [\"/ufile/atlas/0.jpg\", \"/ufile/atlas/1.jpg\", \"/ufile/atlas/2.jpg\"],"
                + "\"size\": [{\"w\": 1080, \"h\": 1620}, {\"w\": 1080, \"h\": 720}, {\"w\": 1080, \"h\": 1620}]"
                + "}, \"photo\": {"
                + "\"photoId\": \"7000000000000000002\","
                + "\"share_info\": \"userId=3x4rr2tuikyzc82&photoId=" + token + "\","
                + "\"photoType\": \"HORIZONTAL_ATLAS\","
                + "\"singlePicture\": true,"
                + "\"caption\": \"真实图集结构\", \"userName\": \"图集作者\","
                + "\"coverUrls\": [{\"url\": \"https://p2.a.yximgs.com/upic/cover.jpg\"}],"
                + "\"ext_params\": {\"mtype\": 6, \"atlas\": {"
                + "\"cdnList\": [{\"cdn\": \"p2.a.yximgs.com\"}, {\"cdn\": \"p23.a.yximgs.com\"}],"
                + "\"list\": [\"/ufile/atlas/0.jpg\", \"/ufile/atlas/1.jpg\", \"/ufile/atlas/2.jpg\"],"
                + "\"size\": [{\"w\": 1080, \"h\": 1620}, {\"w\": 1080, \"h\": 720}, {\"w\": 1080, \"h\": 1620}]"
                + "}}}}}";
        Set<String> explicitHosts = new java.util.HashSet<>(Arrays.asList(
                "p2.a.yximgs.com", "p23.a.yximgs.com"));
        KuaishouWorkData data = KuaishouHtmlParser.parse(appHtml(state),
                "https://v.m.chenzhongtech.com/fw/photo/" + token, token, explicitHosts);
        assertEquals("gallery", data.mediaType);
        assertFalse(data.singleImage);
        assertEquals(3, data.mediaResources.size());
        assertEquals("https://p2.a.yximgs.com/ufile/atlas/0.jpg", data.mediaResources.get(0).url);
        assertEquals("https://p2.a.yximgs.com/ufile/atlas/1.jpg", data.mediaResources.get(1).url);
        assertEquals("https://p2.a.yximgs.com/ufile/atlas/2.jpg", data.mediaResources.get(2).url);
        assertEquals(1080, data.mediaResources.get(0).extras.get("width"));
        assertEquals(1620, data.mediaResources.get(0).extras.get("height"));
        assertEquals(720, data.mediaResources.get(1).extras.get("height"));
    }

    @Test
    public void realAppPageRejectsShareInfoTokenMismatchAndUntrustedVideoHost() {
        String mismatch = appHtml("{\"wrapper\": {\"photo\": {"
                + "\"photoId\": \"5190398593148509793\","
                + "\"share_info\": \"userId=3x4rr2tuikyzc82&photoId=3xother0000000000\","
                + "\"photoType\": \"VIDEO\","
                + "\"mainMvUrls\": [{\"url\": \"https://txmov2.a.kwimgs.com/upic/v.mp4\"}]}}}");
        try {
            KuaishouHtmlParser.parse(mismatch,
                    "https://v.m.chenzhongtech.com/fw/photo/" + TOKEN, TOKEN,
                    Collections.singleton("txmov2.a.kwimgs.com"));
            fail("expected KUAISHOU_ID_MISMATCH");
        } catch (KuaishouException e) {
            assertEquals("KUAISHOU_ID_MISMATCH", e.code);
        }

        String untrusted = appHtml("{\"wrapper\": {\"photo\": {"
                + "\"photoId\": \"5190398593148509793\","
                + "\"share_info\": \"photoId=" + TOKEN + "\","
                + "\"photoType\": \"VIDEO\","
                + "\"mainMvUrls\": [{\"url\": \"https://unknown-cdn.example/upic/v.mp4\"}]}}}");
        try {
            KuaishouHtmlParser.parse(untrusted,
                    "https://v.m.chenzhongtech.com/fw/photo/" + TOKEN, TOKEN);
            fail("expected KUAISHOU_MEDIA_UNTRUSTED");
        } catch (KuaishouException e) {
            assertEquals("KUAISHOU_MEDIA_UNTRUSTED", e.code);
        }
    }

    private static String appHtml(String stateJson) {
        return "<html><script>window.INIT_STATE = " + stateJson + ";</script></html>";
    }

    private static void assertParseError(String expectedCode, String html, Set<String> hosts) {
        try {
            KuaishouHtmlParser.parse(html, "https://www.kuaishou.com/short-video/" + WORK_ID,
                    WORK_ID, hosts);
            fail("expected " + expectedCode);
        } catch (KuaishouException e) {
            assertEquals(expectedCode, e.code);
        }
    }
}
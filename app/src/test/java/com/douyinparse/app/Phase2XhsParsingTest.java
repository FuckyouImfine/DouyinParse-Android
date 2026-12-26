package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.model.XhsWorkData;
import com.douyinparse.app.xhs.network.XhsPage;
import com.douyinparse.app.xhs.network.XhsPageFetcher;
import com.douyinparse.app.xhs.parser.XhsException;
import com.douyinparse.app.xhs.parser.XhsHtmlParser;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Phase 2 小红书解析能力、统一入口、Cookie 缺失/失效与历史兼容测试。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase2XhsParsingTest {

    // ---------- URL 识别 ----------

    @Test
    public void recognizesXhsNoteUrlsAndShortLinksButRejectsIllegalDomains() {
        assertXhs("https://www.xiaohongshu.com/explore/65a1");
        assertXhs("https://www.xiaohongshu.com/discovery/item/65a2");
        assertXhs("https://xiaohongshu.com/explore/65a3");
        assertXhs("https://xhslink.com/a/abc");
        assertXhs("https://xhslink.cn/a/abc");
        assertXhs("分享 https://xhslink.com/a/abc 复制打开");

        PlatformRouteResult forged = PlatformDetector.detect(
                "https://www.xiaohongshu.com.evil.com/explore/65a1");
        assertFalse(forged.isSuccess());
        assertEquals(PlatformRouteResult.Error.UNSUPPORTED_HOST, forged.error);

        assertFalse(PlatformDetector.detect("https://example.com/explore/65a1").isSuccess());
        assertFalse(PlatformDetector.detect("https://www.xiaohongshu.com@evil.com/explore/65a1")
                .isSuccess());
    }

    // ---------- HTML 初始状态解析 ----------

    @Test
    public void parsesImageNoteFieldsTagsCountsAndOriginalImageUrls() throws Exception {
        XhsWorkData data = XhsHtmlParser.parse(imageNoteHtml("65a1"), 
                "https://www.xiaohongshu.com/explore/65a1", "65a1");
        assertEquals("65a1", data.workId);
        assertEquals("测试标题", data.title);
        assertEquals("正文 #旅行", data.description);
        assertEquals("u1", data.authorId);
        assertEquals("用户甲", data.authorName);
        assertEquals("https://sns-avatar-qc.xhscdn.com/avatar.jpg", data.authorAvatar);
        assertEquals(2, data.tags.size());
        assertEquals("旅行", data.tags.get(0));
        assertEquals("摄影", data.tags.get(1));
        assertEquals(12000, data.likedCount);
        assertEquals(345, data.collectedCount);
        assertEquals(12, data.commentCount);
        assertEquals(3, data.shareCount);
        assertEquals("image", data.mediaType);
        assertEquals(2, data.mediaResources.size());
        assertFalse(data.coverUrl.isEmpty());
        assertNotNull(data.detailJson);
        assertTrue(data.detailJson.contains("65a1"));

        UnifiedMediaItem first = data.mediaResources.get(0);
        assertEquals("https://sns-img-bd.xhscdn.com/1040g2sg31abc", first.url);
        assertEquals(first.url, first.originalUrl);
        assertEquals("image", first.mediaType);
        assertEquals(".jpg", first.extension);
        assertNotEquals("不得把 urlPre 缩略图冒充原图",
                "https://sns-webpic-qc.xhscdn.com/pre.jpg", first.originalUrl);
        assertEquals("https://sns-webpic-qc.xhscdn.com/pre.jpg", first.thumbnailUrl);

        UnifiedMediaItem second = data.mediaResources.get(1);
        assertEquals("https://sns-img-bd.xhscdn.com/1040g2sg31def", second.url);
        assertEquals("https://pre2.jpg", second.thumbnailUrl);
    }

    @Test
    public void parsesVideoNoteUsingOriginVideoKeyAndStreamFallback() throws Exception {
        XhsWorkData origin = XhsHtmlParser.parse(videoNoteHtml(true, 1),
                "https://www.xiaohongshu.com/explore/v1", "v1");
        assertEquals("video", origin.mediaType);
        assertEquals("https://sns-video-bd.xhscdn.com/spectrum/abc", origin.videoUrl);
        assertEquals(1, origin.mediaResources.size());
        UnifiedMediaItem video = origin.mediaResources.get(0);
        assertEquals("video", video.mediaType);
        assertEquals("original", video.quality);
        assertEquals(".mp4", video.extension);
        assertEquals("https://sns-video-bd.xhscdn.com/spectrum/abc", video.originalUrl);

        XhsWorkData fallback = XhsHtmlParser.parse(videoNoteHtml(false, 1),
                "https://www.xiaohongshu.com/explore/v2", "v2");
        assertEquals("video", fallback.mediaType);
        assertEquals("https://sns-video-hw.xhscdn.com/1080backup.mp4",
                fallback.videoUrl);
    }

    @Test
    public void parsesGalleryNoteWithImagesAndLiveVideo() throws Exception {
        String html = galleryWithLiveHtml("g1");
        XhsWorkData data = XhsHtmlParser.parse(html,
                "https://www.xiaohongshu.com/explore/g1", "g1");
        assertEquals("gallery", data.mediaType);
        int images = 0;
        int videos = 0;
        boolean livePaired = false;
        for (UnifiedMediaItem item : data.mediaResources) {
            if ("image".equals(item.mediaType)) {
                images++;
                if (!item.liveVideoUrl.isEmpty()) {
                    livePaired = "https://sns-video-hw.xhscdn.com/live1.mp4".equals(item.liveVideoUrl);
                }
            } else if ("video".equals(item.mediaType) || "live_video".equals(item.mediaType)) {
                videos++;
            }
        }
        assertEquals(2, images);
        assertEquals(2, videos);
        assertTrue(livePaired);
    }

    @Test
    public void parsesLivePhotoNestedMediaStreamAndDirectFallback() throws Exception {
        String html = galleryWithNestedLiveHtml("g2");
        XhsWorkData data = XhsHtmlParser.parse(html,
                "https://www.xiaohongshu.com/explore/g2", "g2");
        assertEquals("image", data.mediaType);
        int images = 0;
        boolean nested = false;
        boolean direct = false;
        boolean tiered = false;
        for (UnifiedMediaItem item : data.mediaResources) {
            if ("image".equals(item.mediaType)) {
                images++;
                if ("https://sns-video-hw.xhscdn.com/nested-live.mp4".equals(item.liveVideoUrl)) {
                    nested = true;
                }
                if ("https://sns-video-hw.xhscdn.com/direct-live.mp4".equals(item.liveVideoUrl)) {
                    direct = true;
                }
                if ("https://sns-video-qc.xhscdn.com/ef4-live.mp4".equals(item.liveVideoUrl)) {
                    tiered = true;
                }
            }
        }
        assertEquals(3, images);
        assertTrue(nested);
        assertTrue(direct);
        assertTrue(tiered);
    }

    @Test
    public void jsLiteralNormalizationHandlesUndefinedSingleQuoteTrailingCommaAndSet() throws Exception {
        String script = "window.__INITIAL_STATE__ = {"
                + "a: undefined, b: NaN, c: 'it\\'s ok', d: [1,2,], "
                + "e: new Set(['x','y']), f: -Infinity, g: {h: 'v',}, };";
        JSONObject state = XhsHtmlParser.parseState(script);
        assertTrue(state.isNull("a"));
        assertTrue(state.isNull("b"));
        assertEquals("it's ok", state.getString("c"));
        assertEquals(2, state.getJSONArray("d").length());
        assertEquals(2, state.getJSONArray("e").length());
        assertTrue(state.isNull("f"));
        assertEquals("v", state.getJSONObject("g").getString("h"));
    }

    @Test
    public void missingFieldsStayEmptyAndMissingMediaFailsExplicitly() throws Exception {
        String sparse = "<html><script>window.__INITIAL_STATE__ = "
                + "{\"note\":{\"noteDetailMap\":{\"s1\":{\"note\":{"
                + "\"noteId\":\"s1\",\"type\":\"normal\",\"imageList\":["
                + "{\"urlDefault\":\"https://ci.xiaohongshu.com/1040g2sg31sparse\"}]}}}}}"
                + "</script></html>";
        XhsWorkData data = XhsHtmlParser.parse(sparse,
                "https://www.xiaohongshu.com/explore/s1", "s1");
        assertEquals("", data.title);
        assertEquals("", data.description);
        assertEquals("", data.authorName);
        assertEquals("", data.authorAvatar);
        assertEquals(0, data.likedCount);
        assertTrue(data.tags.isEmpty());

        String noMedia = "<html><script>window.__INITIAL_STATE__ = "
                + "{\"note\":{\"noteDetailMap\":{\"n1\":{\"note\":{"
                + "\"noteId\":\"n1\",\"type\":\"normal\",\"imageList\":[]}}}}}"
                + "</script></html>";
        try {
            XhsHtmlParser.parse(noMedia, "https://www.xiaohongshu.com/explore/n1", "n1");
            fail("没有可解析媒体时不得伪造结果");
        } catch (XhsException e) {
            assertEquals("XHS_NO_MEDIA", e.code);
        }
    }

    @Test
    public void nonOfficialImageUrlNotRewrittenIntoTrustedDomain() throws Exception {
        String html = "<html><script>window.__INITIAL_STATE__ = "
                + "{\"note\":{\"noteDetailMap\":{\"e1\":{\"note\":{"
                + "\"noteId\":\"e1\",\"type\":\"normal\",\"imageList\":["
                + "{\"urlDefault\":\"https://evil.example/\\u002Ffoo!style\"}]}}}}}"
                + "</script></html>";
        // 解析器只取 path 并重建为官方 sns-img-bd 域名，不保留外部 host，防止伪造域名；
        // 不会把 urlPre 作为原图。实际路径为空/异常时跳过而不是伪造。
        try {
            XhsWorkData data = XhsHtmlParser.parse(html,
                    "https://www.xiaohongshu.com/explore/e1", "e1");
            for (UnifiedMediaItem item : data.mediaResources) {
                assertTrue(item.originalUrl.startsWith("https://sns-img-bd.xhscdn.com/"));
            }
        } catch (XhsException expected) {
            assertEquals("XHS_NO_MEDIA", expected.code);
        }
    }

    // ---------- Adapter / 统一入口 ----------

    @Test
    public void adapterFailsFastWhenCookieMissingWithoutCallingFetcher() throws Exception {
        AtomicInteger fetchCalls = new AtomicInteger();
        XhsParserAdapter adapter = new XhsParserAdapter(
                (url, cookie) -> {
                    fetchCalls.incrementAndGet();
                    return new XhsPage(imageNoteHtml("65a1"), url, 200);
                }, () -> "  ");
        ParserResult result = awaitParse(adapter, "https://www.xiaohongshu.com/explore/65a1");
        assertFalse(result.success);
        assertEquals(XhsParserAdapter.ERROR_COOKIE_MISSING, result.errorCode);
        assertNull(result.data);
        assertEquals(0, fetchCalls.get());
    }

    @Test
    public void adapterDistinguishesCookieExpiredAndLoginRedirect() throws Exception {
        XhsParserAdapter expired = new XhsParserAdapter(
                (url, cookie) -> new XhsPage("<html>login</html>",
                        "https://www.xiaohongshu.com/website-login/error", 200),
                () -> "web_session=old");
        ParserResult r1 = awaitParse(expired, "https://www.xiaohongshu.com/explore/65a1");
        assertFalse(r1.success);
        assertEquals(XhsParserAdapter.ERROR_COOKIE_EXPIRED, r1.errorCode);
        assertNull(r1.data);

        XhsParserAdapter htmlLogin = new XhsParserAdapter(
                (url, cookie) -> new XhsPage("<html><body>请登录后查看</body></html>", url, 200),
                () -> "web_session=old");
        ParserResult r2 = awaitParse(htmlLogin, "https://www.xiaohongshu.com/explore/65a1");
        assertFalse(r2.success);
        assertEquals(XhsParserAdapter.ERROR_COOKIE_EXPIRED, r2.errorCode);

        XhsParserAdapter http403 = new XhsParserAdapter(
                (url, cookie) -> {
                    throw new XhsException("XHS_COOKIE_EXPIRED", "HTTP 403");
                }, () -> "web_session=old");
        ParserResult r3 = awaitParse(http403, "https://www.xiaohongshu.com/explore/65a1");
        assertFalse(r3.success);
        assertEquals(XhsParserAdapter.ERROR_COOKIE_EXPIRED, r3.errorCode);

        XhsParserAdapter network = new XhsParserAdapter(
                (url, cookie) -> {
                    throw new XhsException("XHS_NETWORK_ERROR", "timeout");
                }, () -> "web_session=old");
        ParserResult r4 = awaitParse(network, "https://www.xiaohongshu.com/explore/65a1");
        assertFalse(r4.success);
        assertEquals("XHS_NETWORK_ERROR", r4.errorCode);
        assertNull(r4.data);
    }

    @Test
    public void adapterSuccessMapsToUnifiedResultWithoutFakeFields() throws Exception {
        AtomicInteger fetchCalls = new AtomicInteger();
        String[] seenCookie = {""};
        XhsParserAdapter adapter = new XhsParserAdapter(
                (url, cookie) -> {
                    fetchCalls.incrementAndGet();
                    seenCookie[0] = cookie;
                    return new XhsPage(imageNoteHtml("65a1"), url, 200);
                }, () -> "web_session=xhs-only");
        ParserResult result = awaitParse(adapter,
                "https://www.xiaohongshu.com/explore/65a1");
        assertTrue(result.success);
        assertEquals(PlatformType.XHS, result.platformType);
        assertEquals(1, fetchCalls.get());
        assertEquals("web_session=xhs-only", seenCookie[0]);
        UnifiedParseResult data = result.data;
        assertNotNull(data);
        assertEquals(PlatformType.XHS, data.platformType);
        assertEquals("测试标题", data.title);
        assertEquals("正文 #旅行", data.description);
        assertEquals("用户甲", data.author);
        assertEquals(345, data.collectedCount);
        assertEquals(2, data.images.size());
        assertEquals(0, data.videos.size());
        assertEquals("image", data.mediaType);
        assertNull(data.douyinAweme);
        assertNotNull(data.xhsData);
        assertEquals("65a1", data.extras.get("xhsWorkId"));
        assertEquals("https://www.xiaohongshu.com/explore/65a1", data.resolvedUrl);
    }

    @Test
    public void unifiedParserSuccessWithIntegratedXhsAdapter() throws Exception {
        XhsParserAdapter adapter = new XhsParserAdapter(
                (url, cookie) -> new XhsPage(imageNoteHtml("65a1"), url, 200),
                () -> "web_session=xhs-only");
        UnifiedParser parser = new UnifiedParser(
                new com.douyinparse.app.douyin.adapter.DouyinParserAdapter(
                        new com.douyinparse.app.core.DouyinApi()),
                adapter);
        CountDownLatch latch = new CountDownLatch(1);
        ParserResult[] holder = new ParserResult[1];
        parser.parse("https://www.xiaohongshu.com/explore/65a1", r -> {
            holder[0] = r;
            latch.countDown();
        });
        assertTrue("统一入口应异步返回小红书结果", latch.await(5, TimeUnit.SECONDS));
        assertTrue(holder[0].success);
        assertEquals(PlatformType.XHS, holder[0].platformType);
        assertNotNull(holder[0].data.xhsData);
    }

    @Test
    public void adapterCancelsStaleRequestAndDoesNotDeliverOldResult() throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        XhsPageFetcher fetcher = (url, cookie) -> {
            if (url.endsWith("/first")) {
                firstEntered.countDown();
                try {
                    releaseFirst.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return new XhsPage(imageNoteHtml("first"), url, 200);
            }
            return new XhsPage(imageNoteHtml("second"), url, 200);
        };
        XhsParserAdapter adapter = new XhsParserAdapter(fetcher, () -> "web_session=xhs");
        List<String> callbacks = new CopyOnWriteArrayList<>();
        adapter.parse("https://www.xiaohongshu.com/explore/first",
                r -> callbacks.add("first:" + r.errorCode));
        assertTrue(firstEntered.await(3, TimeUnit.SECONDS));
        adapter.parse("https://www.xiaohongshu.com/explore/second",
                r -> callbacks.add("second:" + r.success));
        releaseFirst.countDown();
        long deadline = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < deadline && callbacks.isEmpty()) {
            Thread.sleep(20);
        }
        Thread.sleep(150);
        assertEquals("旧请求结果不得覆盖/回调给新请求", 1, callbacks.size());
        assertEquals("second:true", callbacks.get(0));
    }

    @Test
    public void unifiedParserSuppressesStaleGenerationAndWrapsAdapterException() throws Exception {
        List<ParserAdapter.Callback> pending = new ArrayList<>();
        ParserAdapter asyncFake = new ParserAdapter() {
            @Override
            public boolean supports(String normalizedUrl) {
                return PlatformDetector.detectDirect(normalizedUrl).platform == PlatformType.XHS;
            }

            @Override
            public void parse(String normalizedUrl, Callback callback) {
                pending.add(callback);
            }

            @Override
            public void cancel() {
            }

            @Override
            public PlatformType getPlatformType() {
                return PlatformType.XHS;
            }
        };
        UnifiedParser parser = new UnifiedParser(asyncFake);
        List<String> results = new ArrayList<>();
        parser.parse("https://www.xiaohongshu.com/explore/a",
                r -> results.add("a:" + (r.data == null ? "" : r.data.title)));
        parser.parse("https://www.xiaohongshu.com/explore/b", r -> results.add("b"));
        // 旧请求迟到回调必须被 UnifiedParser generation 丢弃
        pending.get(0).onResult(ParserResult.success(PlatformType.XHS, new UnifiedParseResult()));
        assertEquals(0, results.size());
        pending.get(1).onResult(ParserResult.success(PlatformType.XHS, new UnifiedParseResult()));
        assertEquals(1, results.size());
        assertEquals("b", results.get(0));

        ParserAdapter throwing = new ParserAdapter() {
            @Override
            public boolean supports(String normalizedUrl) {
                return true;
            }

            @Override
            public void parse(String normalizedUrl, Callback callback) {
                throw new IllegalStateException("adapter boom");
            }

            @Override
            public void cancel() {
            }

            @Override
            public PlatformType getPlatformType() {
                return PlatformType.XHS;
            }
        };
        UnifiedParser p2 = new UnifiedParser(throwing);
        ParserResult[] holder = new ParserResult[1];
        p2.parse("https://www.xiaohongshu.com/explore/x", r -> holder[0] = r);
        assertNotNull(holder[0]);
        assertFalse(holder[0].success);
        assertEquals("ADAPTER_EXCEPTION", holder[0].errorCode);
    }

    // ---------- 历史平台兼容 ----------

    @Test
    public void historyRoundTripKeepsXhsPlatformAndOldRecordsDefaultToDouyin() throws Exception {
        HistoryRecord xhs = new HistoryRecord();
        xhs.awemeId = "xhs_65a1";
        xhs.url = "https://www.xiaohongshu.com/explore/65a1";
        xhs.title = "测试标题";
        xhs.author = "用户甲";
        xhs.coverUrl = "https://sns-img-bd.xhscdn.com/cover";
        xhs.type = "image";
        xhs.imageCount = 2;
        xhs.time = 123456789L;
        xhs.platform = PlatformType.XHS.id;
        HistoryRecord restored = HistoryRecord.fromJson(new JSONObject(xhs.toJson().toString()));
        assertEquals(PlatformType.XHS.id, restored.platform);
        assertEquals("xhs_65a1", restored.awemeId);
        assertEquals("image", restored.type);
        assertEquals(2, restored.imageCount);
        assertEquals(xhs.url, restored.url);

        JSONObject legacy = new JSONObject();
        legacy.put("aweme_id", "7300000000000000001");
        legacy.put("url", "https://www.douyin.com/video/7300000000000000001");
        legacy.put("type", "video");
        HistoryRecord old = HistoryRecord.fromJson(legacy);
        assertEquals(PlatformType.DOUYIN.id, old.platform);
        assertEquals("7300000000000000001", old.awemeId);
    }

    // ---------- helpers ----------

    private static void assertXhs(String input) {
        PlatformRouteResult result = PlatformDetector.detect(input);
        assertTrue("应识别为小红书: " + input + " -> " + result.error, result.isSuccess());
        assertEquals(PlatformType.XHS, result.platform);
    }

    private static ParserResult awaitParse(ParserAdapter adapter, String url) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        ParserResult[] holder = new ParserResult[1];
        adapter.parse(url, r -> {
            holder[0] = r;
            latch.countDown();
        });
        assertTrue("等待解析回调超时", latch.await(5, TimeUnit.SECONDS));
        assertNotNull(holder[0]);
        return holder[0];
    }

    private static String imageNoteHtml(String workId) {
        return "<html><head></head><body><script>window.__INITIAL_STATE__ = "
                + "{\"note\":{\"noteDetailMap\":{\"" + workId + "\":{\"note\":{"
                + "\"noteId\":\"" + workId + "\","
                + "\"title\":\"测试标题\","
                + "\"desc\":\"正文 #旅行\","
                + "\"type\":\"normal\","
                + "\"user\":{\"userId\":\"u1\",\"nickname\":\"用户甲\","
                + "\"avatar\":\"https://sns-avatar-qc.xhscdn.com/avatar.jpg\"},"
                + "\"interactInfo\":{\"likedCount\":\"1.2万\",\"collectedCount\":\"345\","
                + "\"commentCount\":\"12\",\"shareCount\":\"3\"},"
                + "\"tagList\":[{\"name\":\"旅行\"},{\"name\":\"摄影\"},{\"name\":\"旅行\"}],"
                + "\"imageList\":["
                + "{\"urlDefault\":\"http://sns-webpic-qc.xhscdn.com/202312011234/"
                + "0123456789abcdef0123456789abcdef/1040g2sg31abc!nd_dft_wlteh_webp_3\","
                + "\"urlPre\":\"https://sns-webpic-qc.xhscdn.com/pre.jpg\"},"
                + "{\"url\":\"https://ci.xiaohongshu.com/1040g2sg31def?imageView2/2/w/1080\","
                + "\"urlPre\":\"https://pre2.jpg\"}"
                + "]}}}}}"
                + "</script></body></html>";
    }

    private static String videoNoteHtml(boolean withOriginKey, int imageCount) {
        StringBuilder images = new StringBuilder("[");
        for (int i = 0; i < imageCount; i++) {
            if (i > 0) {
                images.append(',');
            }
            images.append("{\"urlPre\":\"https://pre-cover.jpg\",\"urlDefault\":\""
                    + "https://ci.xiaohongshu.com/1040g2sgcover").append(i).append("\"}");
        }
        images.append(']');
        String video;
        if (withOriginKey) {
            video = "\"video\":{\"consumer\":{\"originVideoKey\":\"spectrum/abc\"}}";
        } else {
            video = "\"video\":{\"media\":{\"stream\":{\"h264\":["
                    + "{\"height\":720,\"videoBitrate\":1000,\"masterUrl\":\"https://sns-video-hw.xhscdn.com/720.mp4\"},"
                    + "{\"height\":1080,\"videoBitrate\":2000,"
                    + "\"masterUrl\":\"https://sns-video-hw.xhscdn.com/1080.mp4\","
                    + "\"backupUrls\":[\"https://sns-video-hw.xhscdn.com/1080backup.mp4\","
                    + "\"https://sns-video-hw.xhscdn.com/1080backup2.mp4\"]}"
                    + "]}}}";
        }
        return "<html><script>window.__INITIAL_STATE__ = {\"note\":{\"noteDetailMap\":{\"v\":{"
                + "\"note\":{\"noteId\":\"v\",\"title\":\"视频标题\",\"desc\":\"视频正文\","
                + "\"type\":\"video\"," + video + ",\"imageList\":" + images + "}"
                + "}}}}</script></html>";
    }

    private static String galleryWithLiveHtml(String workId) {
        return "<html><script>window.__INITIAL_STATE__ = {\"note\":{\"noteDetailMap\":{\""
                + workId + "\":{\"note\":{\"noteId\":\"" + workId + "\","
                + "\"type\":\"video\",\"video\":{\"consumer\":{\"originVideoKey\":\"main/video.mp4\"}},"
                + "\"imageList\":["
                + "{\"urlDefault\":\"https://ci.xiaohongshu.com/1040g2sg1\","
                + "\"stream\":{\"h264\":[{\"masterUrl\":\"https://sns-video-hw.xhscdn.com/live1.mp4\"}]}},"
                + "{\"urlDefault\":\"https://ci.xiaohongshu.com/1040g2sg2\"}"
                + "]}}}}}"
                + "</script></html>";
    }

    private static String galleryWithNestedLiveHtml(String workId) {
        return "<html><script>window.__INITIAL_STATE__ = {\"note\":{\"noteDetailMap\":{\""
                + workId + "\":{\"note\":{\"noteId\":\"" + workId + "\","
                + "\"type\":\"normal\","
                + "\"imageList\":["
                + "{\"urlDefault\":\"https://ci.xiaohongshu.com/1040g2sg3\","
                + "\"livePhoto\":{\"media\":{\"stream\":{\"h264\":["
                + "{\"masterUrl\":\"https://sns-video-hw.xhscdn.com/nested-live.mp4\"}]}}}},"
                + "{\"urlDefault\":\"https://ci.xiaohongshu.com/1040g2sg4\","
                + "\"liveUrl\":\"https://sns-video-hw.xhscdn.com/direct-live.mp4\"},"
                + "{\"urlDefault\":\"https://ci.xiaohongshu.com/1040g2sg5\",\"livePhoto\":true,"
                + "\"stream\":{\"EF4\":[{\"masterUrl\":\"http://sns-video-qc.xhscdn.com/ef4-live.mp4\"}],"
                + "\"EF5\":[]}}"
                + "]}}}}}"
                + "</script></html>";
    }
}
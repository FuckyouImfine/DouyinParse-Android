package com.douyinparse.app.kuaishou;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.kuaishou.parser.KuaishouException;
import com.douyinparse.app.kuaishou.parser.KuaishouHtmlParser;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * G4-P1.5 快手 P1 恢复专项测试（T01-T07/T19 解析子集）。
 * 夹具依据真实公开样本结构脱敏重建；真实图集样本已于 2026-12-29 取得（HORIZONTAL_ATLAS），
 * 本类只验证结构/安全逻辑，真机结果另见设备测试报告。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouP1RecoveryTest {

    private static final String VIDEO_HOST_A =
            "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com";
    private static final String VIDEO_HOST_B =
            "k0u3by39ycy16zw240ex964xea00x71bxx16z.djvod.ndcimgs.com";
    private static final String VIDEO_BACKUP_A = "v1.kwaicdn.com";
    private static final String VIDEO_BACKUP_B = "v23-3.kwaicdn.com";

    @Test
    public void t01ProductionPcVideoRealStructureParsesAfterP1Fix() throws Exception {
        KuaishouWorkData data = KuaishouHtmlParser.parse(
                KuaishouTestSupport.pcVideoRealStructureHtml(),
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        assertEquals("pc-html", data.parserVariant);
        assertEquals("video", data.mediaType);
        assertEquals(1, data.mediaResources.size());
        UnifiedMediaItem item = data.mediaResources.get(0);
        assertEquals(VIDEO_HOST_A, hostOf(item.url));
        assertEquals("video", item.mediaType);
        assertEquals("h264", String.valueOf(item.extras.get("codec")));
        assertEquals("高清", String.valueOf(item.extras.get("qualityLabel")));
        assertTrue(item.url.contains("/sample_h264.mp4"));
        assertEquals("p2.a.yximgs.com", hostOf(data.coverUrl));
        assertEquals(7, data.likeCount);
        assertEquals(99, data.viewCount);
        // 真实响应 URL 含签名参数，但持久化的 detailJson 不得包含签名/查询参数。
        assertFalse(data.detailJson.contains("TOP_SECRET"));
        assertFalse(data.detailJson.contains("tt=1"));
        assertFalse(data.detailJson.contains("did="));
    }

    @Test
    public void t02ProductionSingleImageParsesAndRequiresImagePurposeTrustedCandidate() throws Exception {
        String url = KuaishouTestSupport.REAL_SINGLE_URL;
        String workId = KuaishouTestSupport.REAL_SINGLE_WORK_ID;
        KuaishouWorkData data = KuaishouHtmlParser.parse(
                KuaishouTestSupport.appSingleRealStructureHtml(), url, workId);
        assertEquals("image", data.mediaType);
        assertTrue(data.singleImage);
        assertEquals(1, data.mediaResources.size());
        assertEquals("p2.a.yximgs.com", hostOf(data.mediaResources.get(0).url));
        assertEquals("p2.a.yximgs.com", hostOf(data.coverUrl));
        assertFalse(data.detailJson.contains("TOP_SECRET"));

        // 第一候选 Host 未确认，第二候选 p23 已确认：必须按顺序跳过不可信候选并选择可信候选。
        String secondCandidate = appSingleHtml(workId,
                "[\"https://p5.a.yximgs.com/upic/single.jpg\","
                        + "\"https://p23.a.yximgs.com/upic/single.jpg\"]");
        KuaishouWorkData fallback = KuaishouHtmlParser.parse(secondCandidate, url, workId);
        assertEquals("p23.a.yximgs.com", hostOf(fallback.mediaResources.get(0).url));

        // 全部图片候选 Host 未确认：必须 fail-closed。
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", appSingleHtml(workId,
                "[\"https://p5.a.yximgs.com/upic/single.jpg\"]"), url, workId);

        // 视频 Host 即使已确认，也不得作为图片 Host 使用（用途隔离）。
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", appSingleHtml(workId,
                "[\"https://" + VIDEO_BACKUP_A + "/upic/single.jpg\"]"), url, workId);
    }

    @Test
    public void t03ProductionGalleryRealStructurePreservesOrderAndFailsClosedOnAnyBadItem()
            throws Exception {
        String url = KuaishouTestSupport.REAL_GALLERY_URL;
        String workId = KuaishouTestSupport.REAL_GALLERY_WORK_ID;
        KuaishouWorkData data = KuaishouHtmlParser.parse(
                KuaishouTestSupport.appGalleryRealStructureHtml(), url, workId);
        assertEquals("gallery", data.mediaType);
        assertFalse(data.singleImage);
        assertEquals(3, data.mediaResources.size());
        for (int i = 0; i < 3; i++) {
            UnifiedMediaItem item = data.mediaResources.get(i);
            assertEquals(i, item.index);
            assertEquals("image", item.mediaType);
            assertEquals("p2.a.yximgs.com", hostOf(item.url));
            assertTrue(item.url.endsWith("/upic/gallery/" + (i + 1) + ".jpg"));
        }
        assertEquals("p2.a.yximgs.com", hostOf(data.coverUrl));
        assertFalse(data.detailJson.contains("TOP_SECRET"));

        // 任意一张图片 Host 不可信：整条图集拒绝，不返回部分结果。
        String mixed = appGalleryHtml(workId, "[\"p2.a.yximgs.com\"]",
                "[\"/upic/gallery/1.jpg\","
                        + "\"https://p3.a.yximgs.com/upic/gallery/2.jpg\","
                        + "\"/upic/gallery/3.jpg\"]");
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", mixed, url, workId);

        // 视频 Host 不得作为图集图片 Host。
        assertParseError("KUAISHOU_MEDIA_UNTRUSTED", appGalleryHtml(workId,
                "[\"" + VIDEO_BACKUP_A + "\"]",
                "[\"/upic/gallery/1.jpg\"]"), url, workId);

        // 任意一张图片路径非法：整条图集拒绝。
        assertParseError("KUAISHOU_NO_MEDIA", appGalleryHtml(workId,
                "[\"p2.a.yximgs.com\"]",
                "[\"/upic/gallery/1.jpg\", \"../evil.jpg\"]"), url, workId);
    }

    @Test
    public void t04H264PrimarySelectedBeforeHevcWhenBothTrusted() throws Exception {
        String html = pcVideoHtml("https://" + VIDEO_HOST_A + "/upic/h264.mp4?tt=1",
                "https://" + VIDEO_BACKUP_A + "/ksc2/backup_h264.mp4?tt=1",
                "https://" + VIDEO_HOST_B + "/upic/hevc.mp4?tt=1",
                "https://" + VIDEO_BACKUP_B + "/upic/backup_hevc.mp4?tt=1");
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        UnifiedMediaItem item = data.mediaResources.get(0);
        assertEquals("h264", String.valueOf(item.extras.get("codec")));
        assertTrue(item.url.contains("/upic/h264.mp4"));
        assertEquals(VIDEO_HOST_A, hostOf(item.url));
    }

    @Test
    public void t05HevcSelectedWhenNoTrustedH264CandidateExists() throws Exception {
        // H264 主链和备用链均不可信；HEVC 主链命中已确认精确 Host -> 回退 HEVC。
        String html = pcVideoHtml("https://txmov2.a.kwimgs.com/upic/h264.mp4?tt=1",
                "https://txmov2.a.kwimgs.com/upic/backup_h264.mp4?tt=1",
                "https://" + VIDEO_HOST_B + "/upic/hevc.mp4?tt=1",
                "https://" + VIDEO_BACKUP_B + "/upic/backup_hevc.mp4?tt=1");
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        UnifiedMediaItem item = data.mediaResources.get(0);
        assertEquals("hevc", String.valueOf(item.extras.get("codec")));
        assertTrue(item.url.contains("/upic/hevc.mp4"));
        assertEquals(VIDEO_HOST_B, hostOf(item.url));
    }

    @Test
    public void t06BackupUrlFallbackWhenPrimaryHostUntrusted() throws Exception {
        String html = pcVideoHtml(
                "https://unknown-forward.example/upic/h264.mp4?tt=1",
                "https://" + VIDEO_BACKUP_A + "/ksc2/backup_h264.mp4?tt=1",
                VIDEO_HOST_B + "/upic/hevc.mp4?tt=1",
                "https://" + VIDEO_BACKUP_B + "/upic/backup_hevc.mp4?tt=1");
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        UnifiedMediaItem item = data.mediaResources.get(0);
        // H264 备用链仍优先于 HEVC 主链。
        assertEquals("h264", String.valueOf(item.extras.get("codec")));
        assertEquals(VIDEO_BACKUP_A, hostOf(item.url));
        assertTrue(item.url.contains("/ksc2/backup_h264.mp4"));
    }

    @Test
    public void t07MultipleCandidatesChooseFirstTrustedWithoutHostInference() throws Exception {
        // 多表示多候选：第一个表示主/备均不可信，第二个 H264 表示主链可信 -> 选择第二个表示。
        String html = "<html><script>window.__APOLLO_STATE__ = {\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + KuaishouTestSupport.REAL_PC_WORK_ID + "\": {"
                + "\"id\":\"" + KuaishouTestSupport.REAL_PC_WORK_ID + "\","
                + "\"caption\":\"多候选\",\"photoType\":\"VIDEO\","
                + "\"coverUrl\":\"https://p2.a.yximgs.com/upic/cover.jpg\","
                + "\"videoResource\":{\"type\":\"json\",\"json\":{\"h264\":{\"adaptationSet\":["
                + "{\"representation\":[{\"url\":\"https://txmov2.a.kwimgs.com/upic/bad.mp4\","
                + "\"backupUrl\":[\"https://unknown.example/backup.mp4\"],\"qualityLabel\":\"低清\"}]},"
                + "{\"representation\":[{\"url\":\"https://" + VIDEO_HOST_B
                + "/upic/good.mp4\",\"qualityLabel\":\"高清\"}]}"
                + "]}}}}}};</script></html>";
        KuaishouWorkData data = KuaishouHtmlParser.parse(html,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        assertEquals(VIDEO_HOST_B, hostOf(data.mediaResources.get(0).url));
        assertTrue(data.mediaResources.get(0).url.contains("/upic/good.mp4"));

        // App 视频 mainMvUrls 多候选：第一个未知 Host 被跳过，第二个精确 Host 通过。
        String app = KuaishouTestSupport.appHtml("{\"photo\": {"
                + "\"photoId\":\"9876543210123456789\","
                + "\"caption\":\"多候选 App 视频\","
                + "\"photoType\":\"VIDEO\","
                + "\"coverUrls\":[\"https://p2.a.yximgs.com/upic/cover.jpg\"],"
                + "\"share_info\":\"userId=1&photoId=" + KuaishouTestSupport.REAL_PC_WORK_ID + "\","
                + "\"mainMvUrls\":["
                + "{\"url\":\"https://txmov2.a.kwimgs.com/upic/bad.mp4\"},"
                + "{\"url\":\"https://" + VIDEO_HOST_A + "/upic/good_app.mp4\"}"
                + "]}}");
        KuaishouWorkData appData = KuaishouHtmlParser.parse(app,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        assertEquals(VIDEO_HOST_A, hostOf(appData.mediaResources.get(0).url));
        assertTrue(appData.mediaResources.get(0).url.contains("/upic/good_app.mp4"));

        // App mainMvUrls 对象形式 backupUrl 回退：主链 Host 未确认，备用链精确可信。
        String appBackup = KuaishouTestSupport.appHtml("{\"photo\": {"
                + "\"photoId\":\"9876543210123456789\","
                + "\"caption\":\"App 备用链\","
                + "\"photoType\":\"VIDEO\","
                + "\"coverUrls\":[\"https://p2.a.yximgs.com/upic/cover.jpg\"],"
                + "\"share_info\":\"userId=1&photoId=" + KuaishouTestSupport.REAL_PC_WORK_ID + "\","
                + "\"mainMvUrls\":[{\"url\":\"https://txmov2.a.kwimgs.com/upic/bad.mp4\","
                + "\"backupUrl\":[\"https://" + VIDEO_BACKUP_A + "/ksc2/app_backup.mp4?tt=1\"],"
                + "\"qualityLabel\":\"高清\"}]}}");
        KuaishouWorkData backupData = KuaishouHtmlParser.parse(appBackup,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        assertEquals(VIDEO_BACKUP_A, hostOf(backupData.mediaResources.get(0).url));
        assertTrue(backupData.mediaResources.get(0).url.contains("/ksc2/app_backup.mp4"));
        assertEquals("h264", String.valueOf(backupData.mediaResources.get(0).extras.get("codec")));
        assertEquals("高清", String.valueOf(backupData.mediaResources.get(0).extras.get("qualityLabel")));

        // App 视频 videoResource.hevc 回退：mainMvUrls 与 photoUrl 均不可信，videoResource HEVC 主链可信。
        String appHevc = KuaishouTestSupport.appHtml("{\"photo\": {"
                + "\"photoId\":\"9876543210123456789\","
                + "\"caption\":\"App HEVC\","
                + "\"photoType\":\"VIDEO\","
                + "\"coverUrls\":[\"https://p2.a.yximgs.com/upic/cover.jpg\"],"
                + "\"share_info\":\"userId=1&photoId=" + KuaishouTestSupport.REAL_PC_WORK_ID + "\","
                + "\"mainMvUrls\":[{\"url\":\"https://txmov2.a.kwimgs.com/upic/bad.mp4\"}],"
                + "\"photoUrl\":\"https://txmov2.a.kwimgs.com/upic/bad_h264.mp4\","
                + "\"videoResource\":{\"type\":\"json\",\"json\":{\"hevc\":{\"adaptationSet\":["
                + "{\"representation\":[{\"url\":\"https://" + VIDEO_HOST_B
                + "/upic/app_hevc.mp4\",\"qualityLabel\":\"高清\"}]}]}}}}}}");
        KuaishouWorkData hevcData = KuaishouHtmlParser.parse(appHevc,
                KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        assertEquals(VIDEO_HOST_B, hostOf(hevcData.mediaResources.get(0).url));
        assertEquals("hevc", String.valueOf(hevcData.mediaResources.get(0).extras.get("codec")));
    }

    @Test
    public void t19SensitiveQueryAndCookieValuesDoNotLeakIntoDetailJsonOrErrors() {
        String secret = "TOP_SECRET_SINGLE";
        String html = appSingleHtml(KuaishouTestSupport.REAL_SINGLE_WORK_ID,
                "[\"https://" + VIDEO_BACKUP_A + "/upic/single.jpg?sign=" + secret + "\"]");
        try {
            KuaishouHtmlParser.parse(html, KuaishouTestSupport.REAL_SINGLE_URL,
                    KuaishouTestSupport.REAL_SINGLE_WORK_ID);
            fail("预期未确认 Host 失败");
        } catch (KuaishouException expected) {
            assertEquals("KUAISHOU_MEDIA_UNTRUSTED", expected.code);
            assertFalse(String.valueOf(expected.getMessage()).contains(secret));
            assertFalse(String.valueOf(expected.getMessage()).contains("did="));
        }
        try {
            KuaishouHtmlParser.parse(KuaishouTestSupport.pcVideoRealStructureHtml(),
                    KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
        } catch (KuaishouException e) {
            throw new AssertionError(e);
        }
        // detailJson 只包含元数据，不写回来源 URL 或签名/查询串。
        try {
            KuaishouWorkData data = KuaishouHtmlParser.parse(
                    KuaishouTestSupport.pcVideoRealStructureHtml(),
                    KuaishouTestSupport.REAL_PC_URL, KuaishouTestSupport.REAL_PC_WORK_ID);
            assertNotNull(data.detailJson);
            for (String sensitive : new String[]{"TOP_SECRET", "sign=", "did=", "web_st"}) {
                assertFalse(sensitive, data.detailJson.contains(sensitive));
            }
        } catch (KuaishouException e) {
            throw new AssertionError(e);
        }
    }

    private static String appSingleHtml(String workId, String coverUrlsJson) {
        return KuaishouTestSupport.appHtml("{\"photo\": {"
                + "\"photoId\":\"9876543210123456789\","
                + "\"caption\":\"单图候选\","
                + "\"coverUrls\":" + coverUrlsJson + ","
                + "\"share_info\":\"userId=2002&photoId=" + workId + "\","
                + "\"photoType\":\"photo\","
                + "\"ext_params\":{\"single\":{\"cdnList\":[\"p2.a.yximgs.com\"]}}"
                + "}}");
    }

    private static String appGalleryHtml(String workId, String cdnJson, String listJson) {
        return KuaishouTestSupport.appHtml("{\"photo\": {"
                + "\"photoId\":\"" + workId + "\","
                + "\"caption\":\"图集候选\","
                + "\"coverUrls\":[\"https://p2.a.yximgs.com/upic/cover.jpg\"],"
                + "\"share_info\":\"userId=3003&photoId=" + workId + "\","
                + "\"photoType\":\"photo\","
                + "\"ext_params\":{\"single\":false,\"atlas\":{"
                + "\"cdn\":" + cdnJson + ",\"list\":" + listJson + "}}}}");
    }

    private static String pcVideoHtml(String h264Url, String h264Backup,
                                      String hevcUrl, String hevcBackup) {
        return "<html><script>window.__APOLLO_STATE__ = {\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + KuaishouTestSupport.REAL_PC_WORK_ID + "\": {"
                + "\"id\":\"" + KuaishouTestSupport.REAL_PC_WORK_ID + "\","
                + "\"caption\":\"视频候选\",\"photoType\":\"VIDEO\","
                + "\"coverUrl\":\"https://p2.a.yximgs.com/upic/cover.jpg\","
                + "\"photoUrl\":\"" + h264Url + "\",\"photoH265Url\":\"" + hevcUrl + "\","
                + "\"videoResource\":{\"type\":\"json\",\"json\":{"
                + "\"h264\":{\"adaptationSet\":[{\"representation\":[{"
                + "\"url\":\"" + h264Url + "\",\"backupUrl\":[\"" + h264Backup
                + "\"],\"qualityLabel\":\"高清\",\"width\":1280,\"height\":720}]}]},"
                + "\"hevc\":{\"adaptationSet\":[{\"representation\":[{"
                + "\"url\":\"" + hevcUrl + "\",\"backupUrl\":[\"" + hevcBackup
                + "\"],\"qualityLabel\":\"高清\",\"width\":1280,\"height\":720}]}]}"
                + "}}}}};</script></html>";
    }

    private static String hostOf(String url) {
        return java.net.URI.create(url).getHost();
    }

    private static void assertParseError(String expectedCode, String html,
                                         String url, String workId) {
        try {
            KuaishouHtmlParser.parse(html, url, workId);
            fail("预期解析失败: " + expectedCode);
        } catch (KuaishouException e) {
            assertEquals(expectedCode, e.code);
        }
    }
}
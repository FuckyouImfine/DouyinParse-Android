package com.douyinparse.app.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadRedirectPolicy;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.kuaishou.parser.KuaishouHtmlParser;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPolicySnapshot;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlStatus;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.Collections;

/** T13-T15、T18：缓存安全策略、策略变化重校验与解析/缓存/下载一致性。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouCachePolicyTest {

    private static final String WORK_ID = "3xgazs48yvdbytc";
    private static final String VIDEO_URL = "https://v1.kwaicdn.com/ksc2/video.mp4?tt=1";
    private static final String IMAGE_URL = "https://p2.a.yximgs.com/upic/image.jpg?tt=1";

    @Test
    public void t13CacheValidationUsesPurposeScopedExactHostsAndRejectsUnsafePath() {
        ParseCacheEntry video = entry("video", VIDEO_URL, "p2.a.yximgs.com");
        assertTrue(ParseCacheValidator.isValid(video));

        // 图片 Host 不能写入视频缓存；视频 Host 不能写入图片缓存。
        assertFalse(ParseCacheValidator.isValid(entry("video", IMAGE_URL, "p2.a.yximgs.com")));
        assertFalse(ParseCacheValidator.isValid(entry("image", VIDEO_URL, "p2.a.yximgs.com")));
        assertTrue(ParseCacheValidator.isValid(entry("image", IMAGE_URL, "p2.a.yximgs.com")));

        // D-02：缓存校验必须与解析器复用同一路径安全检查，拒绝编码点段/编码斜杠。
        for (String unsafe : new String[]{
                "https://v1.kwaicdn.com/upic/%2e%2e/secret.mp4",
                "https://v1.kwaicdn.com/upic/%2fsecret.mp4",
                "https://v1.kwaicdn.com/upic/../secret.mp4",
                "https://v1.kwaicdn.com/upic//secret.mp4",
                "https://v1.kwaicdn.com/upic\\secret.mp4"}) {
            assertFalse(unsafe, ParseCacheValidator.isValid(entry("video", unsafe, "")));
        }

        // 非法 scheme、userinfo、非默认端口、尾随点 Host 均拒绝。
        String[] invalidUrls = {
                "http://v1.kwaicdn.com/ksc2/video.mp4",
                "https://user@v1.kwaicdn.com/ksc2/video.mp4",
                "https://v1.kwaicdn.com:8443/ksc2/video.mp4",
                "https://v1.kwaicdn.com./ksc2/video.mp4",
                "https://v1.kwaicdn.com.evil.com/ksc2/video.mp4",
                "https://www.kuaishou.com/ksc2/video.mp4"
        };
        for (String bad : invalidUrls) {
            assertFalse(bad, ParseCacheValidator.isValid(entry("video", bad, "")));
        }
    }

    @Test
    public void t14CacheRevalidatesAgainstCurrentPolicySnapshotAfterPolicyChange() {
        String oldHost = "old.cdn.example";
        ParseCacheEntry oldEntry = entry("video", "https://" + oldHost + "/media/video.mp4", "");
        MediaPolicySnapshot oldPolicy = new MediaPolicySnapshot(
                Collections.singleton(oldHost), Collections.<String>emptySet(),
                Collections.<String>emptySet());
        MediaPolicySnapshot newPolicy = new MediaPolicySnapshot(
                Collections.singleton("v1.kwaicdn.com"), Collections.<String>emptySet(),
                Collections.<String>emptySet());

        assertTrue(ParseCacheValidator.isValid(oldEntry, oldPolicy));
        // 策略快照变更后，同一缓存条目必须按新快照重新校验并变为无效（不能复用旧信任判断）。
        assertFalse(ParseCacheValidator.isValid(oldEntry, newPolicy));
        assertFalse(ParseCacheValidator.isValid(oldEntry));
        // 生产入口只接受当前生产快照的精确 Host。
        assertTrue(ParseCacheValidator.isValid(entry("video", VIDEO_URL, "p2.a.yximgs.com")));
    }

    @Test
    public void t18ParserCacheAndDownloadShareSameExactUrlDecisionAndFailClosedConsistently() throws Exception {
        // 合法视频 URL：解析器、缓存、下载三层都必须放行，且规范化结果一致。
        String html = "<html><script>window.__APOLLO_STATE__ = {\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + WORK_ID + "\": {"
                + "\"id\":\"" + WORK_ID + "\",\"caption\":\"一致性\","
                + "\"coverUrl\":\"https://p2.a.yximgs.com/upic/cover.jpg\","
                + "\"photoUrl\":\"" + VIDEO_URL + "\",\"photoType\":\"VIDEO\""
                + "}}};</script></html>";
        KuaishouWorkData parsed = KuaishouHtmlParser.parse(html,
                "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID);
        assertEquals(VIDEO_URL, parsed.mediaResources.get(0).url);
        assertTrue(ParseCacheValidator.isValid(entry("video", VIDEO_URL, "p2.a.yximgs.com")));
        assertEquals(VIDEO_URL, DownloadRedirectPolicy.validateInitial(
                VIDEO_URL, PlatformType.KUAISHOU, MediaPurpose.VIDEO).toString());

        // 非法路径 URL：三层必须全部拒绝，不存在“解析拒绝/缓存放行”或“下载绕过”的差异。
        String unsafe = "https://v1.kwaicdn.com/upic/%2e%2e/secret.mp4";
        assertEquals(MediaUrlStatus.INVALID,
                KuaishouHostPolicy.checkMediaUrl(unsafe, MediaPurpose.VIDEO).status);
        String unsafeHtml = html.replace(VIDEO_URL, unsafe);
        try {
            KuaishouHtmlParser.parse(unsafeHtml,
                    "https://www.kuaishou.com/short-video/" + WORK_ID, WORK_ID);
            fail("解析器必须拒绝非法路径");
        } catch (com.douyinparse.app.kuaishou.parser.KuaishouException expected) {
            assertEquals("KUAISHOU_NO_MEDIA", expected.code);
        }
        assertFalse(ParseCacheValidator.isValid(entry("video", unsafe, "")));
        try {
            DownloadRedirectPolicy.validateInitial(unsafe, PlatformType.KUAISHOU, MediaPurpose.VIDEO);
            fail("下载必须拒绝非法路径");
        } catch (IOException expected) {
            // expected
        }

        // 未知 Host：三层必须全部拒绝。
        String unknown = "https://unknown.kwaicdn.com/upic/video.mp4";
        assertEquals(MediaUrlStatus.UNTRUSTED,
                KuaishouHostPolicy.checkMediaUrl(unknown, MediaPurpose.VIDEO).status);
        assertFalse(ParseCacheValidator.isValid(entry("video", unknown, "")));
        try {
            DownloadRedirectPolicy.validateInitial(unknown, PlatformType.KUAISHOU, MediaPurpose.VIDEO);
            fail("下载必须拒绝未知 Host");
        } catch (IOException expected) {
            // expected
        }
    }

    private static ParseCacheEntry entry(String mediaType, String url, String coverHost) {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = WORK_ID;
        data.sourceUrl = "https://www.kuaishou.com/short-video/" + WORK_ID;
        data.resolvedUrl = data.sourceUrl;
        data.canonicalUrl = data.sourceUrl;
        data.authorId = "1001";
        data.authorName = "作者";
        data.title = "标题";
        data.caption = "标题";
        data.mediaType = mediaType;
        data.parserVariant = "pc-html";
        data.coverUrl = coverHost == null || coverHost.isEmpty() ? "" : "https://" + coverHost + "/cover.jpg";
        UnifiedMediaItem item = new UnifiedMediaItem();
        item.url = url;
        item.originalUrl = url;
        item.mediaType = mediaType;
        item.quality = "";
        item.index = 0;
        item.title = data.title;
        item.coverUrl = data.coverUrl;
        item.thumbnailUrl = data.coverUrl;
        data.mediaResources.add(item);

        ParseCacheEntry entry = new ParseCacheEntry();
        entry.platform = PlatformType.KUAISHOU;
        entry.workId = WORK_ID;
        entry.cacheKey = ParseLinkIdentity.keyFor(PlatformType.KUAISHOU, WORK_ID);
        entry.originalUrl = data.sourceUrl;
        entry.normalizedUrl = data.sourceUrl;
        entry.resolvedUrl = data.sourceUrl;
        entry.resolvedHost = "www.kuaishou.com";
        entry.redirectCount = 1;
        entry.fetchedAt = 1700000000000L;
        entry.expiresAt = entry.fetchedAt + ParseCachePolicy.CACHE_TTL_MS;
        entry.lastAccessAt = entry.fetchedAt;
        entry.status = ParseCachePolicy.STATUS_SUCCESS;
        entry.result = UnifiedParseResult.fromKuaishou(
                entry.originalUrl, data.resolvedUrl, data);
        return entry;
    }
}
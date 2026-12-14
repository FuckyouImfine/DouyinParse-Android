import com.douyinparse.app.core.Album;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.DouyinParser;
import com.douyinparse.app.core.Quality;

import org.json.JSONObject;

import java.util.List;

/**
 * 用固定 JSON 样本校验 DouyinParser 的字段提取（对应 douyin_video_parser.py 的 extract_* 行为）。
 * 依赖 org.json（与 Android 自带实现同源），可在 JVM 上直接跑。
 */
public class VerifyParser {

    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        checkVideoWithBitRates();
        checkVideoFallbackPlayAddr();
        checkAlbumWithLivePhoto();
        checkPlainAlbum();
        System.out.println(failed == 0 ? "\nALL PARSER CHECKS PASSED" : "\n" + failed + " CHECK(S) FAILED");
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static void checkVideoWithBitRates() throws Exception {
        String json = "{"
                + "\"aweme_id\":\"7300000000000000001\","
                + "\"desc\":\"测试视频文案\","
                + "\"create_time\":1700000000,"
                + "\"aweme_type\":0,"
                + "\"author\":{\"nickname\":\"测试作者\",\"sec_uid\":\"MS4wLjABAAAA\"},"
                + "\"statistics\":{\"digg_count\":12345,\"comment_count\":678,\"share_count\":90},"
                + "\"video\":{"
                + "  \"duration\":15000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"play_addr\":{\"uri\":\"v0300fg10000\",\"url_list\":[\"https://v3.douyinvod.com/playwm/?video_id=v0300fg10000\"]},"
                + "  \"bit_rate\":["
                + "    {\"gear_name\":\"normal_540_0\",\"bit_rate\":800000,\"quality_type\":{\"name\":\"540p\"},"
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/540.mp4\"]}},"
                + "    {\"gear_name\":\"normal_1080_0\",\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},"
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"gear_name\":\"normal_720_0\",\"bit_rate\":1500000,\"quality_type\":\"720p\","
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}}"
                + "  ]"
                + "}}";

        Aweme aweme = DouyinParser.parse(new JSONObject(json));
        expect("video type", "video", aweme.contentType);
        expect("desc", "测试视频文案", aweme.desc);
        expect("author", "测试作者", aweme.authorName);
        expect("digg", "12345", String.valueOf(aweme.diggCount));
        expect("duration", "15000", String.valueOf(aweme.durationMs));
        expect("cover", "https://p3.douyinpic.com/cover.jpeg", aweme.coverUrl);
        expect("quality count", "3", String.valueOf(aweme.qualities.size()));
        expect("best quality", "1080p", aweme.qualities.get(0).ratio);
        expect("best label", "1080p (3000Kbps)", aweme.qualities.get(0).label);
        expect("worst quality", "540p", aweme.qualities.get(2).ratio);
        System.out.println("  qualities: " + describe(aweme.qualities));
    }

    private static void checkVideoFallbackPlayAddr() throws Exception {
        String json = "{"
                + "\"aweme_id\":\"7300000000000000002\","
                + "\"aweme_type\":4,"
                + "\"video\":{"
                + "  \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/playwm/?video_id=v1&ratio=720p\"]}"
                + "}}";
        Aweme aweme = DouyinParser.parse(new JSONObject(json));
        expect("fallback count", "1", String.valueOf(aweme.qualities.size()));
        expect("fallback ratio", "720p", aweme.qualities.get(0).ratio);
        expect("playwm stripped", "https://v3.douyinvod.com/play/?video_id=v1&ratio=720p",
                aweme.qualities.get(0).url);
        expect("fallback label", "720p", aweme.qualities.get(0).label);
    }

    private static void checkAlbumWithLivePhoto() throws Exception {
        String json = "{"
                + "\"aweme_id\":\"7300000000000000003\","
                + "\"aweme_type\":68,"
                + "\"desc\":\"图集\","
                + "\"images\":["
                + "  {\"url_list\":[\"https://p3.douyinpic.com/a.jpeg\"],"
                + "   \"video\":{\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/live1.mp4?video_id=v1&watermark=1&logo_name=douyin\"]}}},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/b.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/a.jpeg\"]}"
                + "]}}";
        Aweme aweme = DouyinParser.parse(new JSONObject(json));
        expect("album type", "image", aweme.contentType);
        expect("album not null", "true", String.valueOf(aweme.album != null));
        Album album = aweme.album;
        expect("album live", "true", String.valueOf(album.live));
        // 与上游一致：存在 Live 图时只返回 Live 视频地址，静态图不再混入
        expect("album count (live only)", "1", String.valueOf(album.urls.size()));
        expect("album first is live video", "https://v3.douyinvod.com/live1.mp4?video_id=v1", album.urls.get(0));
        expect("album cover fallback", "https://v3.douyinvod.com/live1.mp4?video_id=v1", aweme.coverUrl);
    }

    private static void checkPlainAlbum() throws Exception {
        String json = "{"
                + "\"aweme_id\":\"7300000000000000004\","
                + "\"aweme_type\":2,"
                + "\"images\":["
                + "  {\"url_list\":[\"https://p3.douyinpic.com/c.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/d.jpeg\"]}"
                + "]}}";
        Aweme aweme = DouyinParser.parse(new JSONObject(json));
        expect("plain album type", "image", aweme.contentType);
        expect("plain album live=false", "false", String.valueOf(aweme.album.live));
        expect("plain album count", "2", String.valueOf(aweme.album.urls.size()));
    }

    private static String describe(List<Quality> qualities) {
        StringBuilder sb = new StringBuilder();
        for (Quality q : qualities) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(q.label).append(" -> ").append(q.url);
        }
        return sb.toString();
    }

    private static void expect(String name, String expected, String actual) {
        boolean ok = expected.equals(actual);
        if (!ok) {
            failed++;
        }
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name
                + (ok ? "" : "  expected=" + expected + " actual=" + actual));
    }
}
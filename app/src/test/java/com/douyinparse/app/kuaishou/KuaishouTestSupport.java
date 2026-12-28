package com.douyinparse.app.kuaishou;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;

/** 快手 1B JVM 测试共用的合成页面/响应工具；仅用于本地单测，不代表真实页面验证。 */
public final class KuaishouTestSupport {

    public static final String WORK_ID = "123456789012345678";
    public static final String AUTHOR_ID = "123456789";
    public static final String PC_URL = "https://www.kuaishou.com/short-video/" + WORK_ID;
    public static final String APP_URL = "https://v.m.chenzhongtech.com/fw/photo/" + WORK_ID;
    public static final String TRUSTED_MEDIA_HOST = "media.kuaishou-test.example";
    public static final String MEDIA_URL = "https://" + TRUSTED_MEDIA_HOST + "/media/video.mp4?sign=test";
    public static final String REAL_PC_WORK_ID = "3xgazs48yvdbytc";
    public static final String REAL_PC_HOST =
            "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com";
    public static final String REAL_PC_URL = "https://www.kuaishou.com/short-video/" + REAL_PC_WORK_ID;
    public static final String REAL_SINGLE_WORK_ID = "3xxkqegxgaex5aw";
    public static final String REAL_SINGLE_URL =
            "https://www.kuaishou.com/short-video/" + REAL_SINGLE_WORK_ID;
    public static final String REAL_GALLERY_WORK_ID = "3xgallery000001";
    public static final String REAL_GALLERY_URL =
            "https://www.kuaishou.com/short-video/" + REAL_GALLERY_WORK_ID;

    private static final byte[] ZERO_CHUNK = new byte[8192];

    private KuaishouTestSupport() {
    }

    public static OkHttpClient syntheticClient(Interceptor interceptor) {
        return new OkHttpClient.Builder()
                .addInterceptor(interceptor)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build();
    }

    public static Response html(Request request, int code, String html) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("synthetic")
                .body(ResponseBody.create(MediaType.parse("text/html; charset=utf-8"), html))
                .build();
    }

    public static Response redirect(Request request, int code, String location) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("redirect")
                .header("Location", location)
                .body(ResponseBody.create(MediaType.parse("text/html"),
                        "<html>redirect</html>"))
                .build();
    }

    public static Response errorHtml(Request request, int code, String body) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("synthetic")
                .body(ResponseBody.create(MediaType.parse("text/html; charset=utf-8"), body))
                .build();
    }

    public static Response streaming(Request request, int code, long contentLength, Source source) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("synthetic")
                .body(ResponseBody.create(MediaType.parse("text/html"),
                        contentLength, Okio.buffer(source)))
                .build();
    }

    public static String pcVideoHtml() {
        return "<html><script>window.__APOLLO_STATE__ = {"
                + "\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + WORK_ID + "\": {"
                + "\"id\": \"" + WORK_ID + "\","
                + "\"caption\": \"合成快手视频\","
                + "\"coverUrl\": \"" + MEDIA_URL + "\","
                + "\"photoUrl\": \"" + MEDIA_URL + "\","
                + "\"duration\": 12000,"
                + "\"realLikeCount\": 7,"
                + "\"viewCount\": 99,"
                + "\"timestamp\": 1700000000000,"
                + "\"photoType\": \"video\","
                + "\"width\": 720,"
                + "\"height\": 1280"
                + "},"
                + "\"VisionVideoDetailAuthor:" + AUTHOR_ID + "\": {"
                + "\"id\": \"" + AUTHOR_ID + "\", \"name\": \"合成作者\"}"
                + "}};</script></html>";
    }

    public static String pcNoMediaHtml() {
        return "<html><script>window.__APOLLO_STATE__ = {\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + WORK_ID + "\": {"
                + "\"id\": \"" + WORK_ID + "\", \"caption\": \"无媒体\"}"
                + "}};</script></html>";
    }

    public static String appSingleImageHtml() {
        return appHtml("{\"photo\": {"
                + "\"photoId\": \"" + WORK_ID + "\","
                + "\"caption\": \"合成快手单图\","
                + "\"coverUrls\": [{\"url\": \"" + MEDIA_URL + "\"}],"
                + "\"userName\": \"单图作者\","
                + "\"userEid\": \"" + AUTHOR_ID + "\","
                + "\"likeCount\": 3,"
                + "\"viewCount\": 4,"
                + "\"commentCount\": 5,"
                + "\"shareCount\": 6,"
                + "\"timestamp\": 1700000000000,"
                + "\"photoType\": \"photo\","
                + "\"ext_params\": {\"single\": true}"
                + "}}");
    }

    public static String appNoMediaHtml() {
        return appHtml("{\"photo\": {"
                + "\"photoId\": \"" + WORK_ID + "\","
                + "\"caption\": \"无媒体\","
                + "\"ext_params\": {\"single\": false}"
                + "}}");
    }

    public static String appHtml(String stateJson) {
        return "<html><script>window.INIT_STATE = " + stateJson + ";</script></html>";
    }

    /**
     * 依据 2026-12-29 真实 PC 视频响应结构（3xgazs48yvdbytc）脱敏重建：
     * vision photo 对象 + videoResource 的 type/json 包装 + h264/hevc adaptationSet.representation +
     * backupUrl 数组；Query 签名使用测试占位符，不包含真实样本签名。
     */
    public static String pcVideoRealStructureHtml() {
        String h264Primary = "https://" + REAL_PC_HOST
                + "/upic/2023/07/19/17/sample_h264.mp4?sign=TOP_SECRET_H264";
        String h264Backup = "https://v1.kwaicdn.com/ksc2/sample_backup_h264.mp4?sign=TOP_SECRET_BACKUP";
        String hevcPrimary = "https://" + REAL_PC_HOST
                + "/upic/2023/07/19/17/sample_hevc.mp4?sign=TOP_SECRET_HEVC";
        String hevcBackup = "https://v23-3.kwaicdn.com/upic/2023/07/19/17/sample_backup_hevc.mp4?sign=TOP_SECRET_HEVC_BACKUP";
        return "<html><script>window.__APOLLO_STATE__ = {"
                + "\"defaultClient\": {"
                + "\"VisionVideoDetailPhoto:" + REAL_PC_WORK_ID + "\": {"
                + "\"id\": \"" + REAL_PC_WORK_ID + "\","
                + "\"caption\": \"真实结构快手视频\","
                + "\"coverUrl\": \"https://p2.a.yximgs.com/upic/2023/07/19/17/cover.jpg?sign=TOP_SECRET_COVER\","
                + "\"photoUrl\": \"" + h264Primary + "\","
                + "\"photoH265Url\": \"" + hevcPrimary + "\","
                + "\"duration\": 12000,"
                + "\"realLikeCount\": 7,"
                + "\"viewCount\": 99,"
                + "\"timestamp\": 1700000000000,"
                + "\"photoType\": \"VIDEO\","
                + "\"width\": 1280,"
                + "\"height\": 720,"
                + "\"videoResource\": {\"type\": \"json\", \"json\": {"
                + "\"h264\": {\"adaptationSet\": [{\"representation\": [{"
                + "\"url\": \"" + h264Primary + "\","
                + "\"backupUrl\": [\"" + h264Backup + "\"],"
                + "\"width\": 1280, \"height\": 720, \"avgBitrate\": 1800000,"
                + "\"qualityLabel\": \"高清\"}]}]},"
                + "\"hevc\": {\"adaptationSet\": [{\"representation\": [{"
                + "\"url\": \"" + hevcPrimary + "\","
                + "\"backupUrl\": [\"" + hevcBackup + "\"],"
                + "\"width\": 1280, \"height\": 720, \"avgBitrate\": 1500000,"
                + "\"qualityLabel\": \"高清\"}]}]}"
                + "}}"
                + "},"
                + "\"VisionVideoDetailAuthor:1001\": {"
                + "\"id\": \"1001\", \"name\": \"真实结构作者\"}"
                + "}};</script></html>";
    }

    /** 依据真实单图响应结构（3xxkqegxgaex5aw）脱敏重建：share_info 关联分享 token，coverUrls 两候选。 */
    public static String appSingleRealStructureHtml() {
        return appHtml("{\"photo\": {"
                + "\"photoId\": \"9876543210123456789\","
                + "\"caption\": \"真实结构快手单图\","
                + "\"coverUrls\": ["
                + "\"https://p2.a.yximgs.com/upic/single.jpg?sign=TOP_SECRET_SINGLE\","
                + "\"https://p23.a.yximgs.com/upic/single.jpg?sign=TOP_SECRET_SINGLE_2\""
                + "],"
                + "\"coverUrl\": \"https://p23.a.yximgs.com/upic/single_cover.jpg?sign=TOP_SECRET_SINGLE_COVER\","
                + "\"userName\": \"单图作者\","
                + "\"userEid\": \"2002\","
                + "\"share_info\": \"userId=2002&photoId=" + REAL_SINGLE_WORK_ID + "\","
                + "\"photoType\": \"photo\","
                + "\"ext_params\": {\"single\": {\"cdnList\": [\"p2.a.yximgs.com\", \"p23.a.yximgs.com\"]}}"
                + "}}");
    }

    /** 真实 HORIZONTAL_ATLAS 样本结构为 wrapper.atlas + wrapper.photo（photo.singlePicture=true）；此夹具验证通用图集字段与逐项安全校验。 */
    public static String appGalleryRealStructureHtml() {
        return appHtml("{\"photo\": {"
                + "\"photoId\": \"" + REAL_GALLERY_WORK_ID + "\","
                + "\"caption\": \"图集结构验证夹具\","
                + "\"coverUrls\": [\"https://p2.a.yximgs.com/upic/gallery_cover.jpg?sign=TOP_SECRET_GALLERY\"],"
                + "\"userName\": \"图集作者\","
                + "\"userEid\": \"3003\","
                + "\"photoType\": \"photo\","
                + "\"ext_params\": {\"single\": false, \"atlas\": {"
                + "\"cdn\": [\"p2.a.yximgs.com\", \"p23.a.yximgs.com\"],"
                + "\"list\": [\"/upic/gallery/1.jpg\", \"/upic/gallery/2.jpg\", \"/upic/gallery/3.jpg\"]"
                + "}}"
                + "}}");
    }

    public static final class ChunkSource implements Source {
        private final long totalBytes;
        private final long delayPerChunkMs;
        private final CountDownLatch blockLatch;
        private final CountDownLatch enteredLatch;
        public long emittedBytes;
        public volatile boolean closed;

        public ChunkSource(long totalBytes, long delayPerChunkMs, CountDownLatch blockLatch) {
            this(totalBytes, delayPerChunkMs, blockLatch, null);
        }

        public ChunkSource(long totalBytes, long delayPerChunkMs, CountDownLatch blockLatch,
                           CountDownLatch enteredLatch) {
            this.totalBytes = Math.max(0L, totalBytes);
            this.delayPerChunkMs = Math.max(0L, delayPerChunkMs);
            this.blockLatch = blockLatch;
            this.enteredLatch = enteredLatch;
        }

        @Override
        public Timeout timeout() {
            return Timeout.NONE;
        }

        @Override
        public long read(Buffer sink, long byteCount) throws IOException {
            if (closed) {
                return -1L;
            }
            if (enteredLatch != null) {
                enteredLatch.countDown();
            }
            if (blockLatch != null) {
                try {
                    blockLatch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            if (delayPerChunkMs > 0L) {
                try {
                    TimeUnit.MILLISECONDS.sleep(delayPerChunkMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            long remaining = totalBytes - emittedBytes;
            if (remaining <= 0L) {
                return -1L;
            }
            int count = (int) Math.min(Math.min(byteCount, remaining), ZERO_CHUNK.length);
            if (count <= 0) {
                return -1L;
            }
            sink.write(ZERO_CHUNK, 0, count);
            emittedBytes += count;
            return count;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
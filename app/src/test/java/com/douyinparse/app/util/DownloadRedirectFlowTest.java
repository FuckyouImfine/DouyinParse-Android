package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadRedirectPolicy;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Stage 1B：P1-03 下载逐跳重定向、循环检测、请求头隔离与 HTTP 升级回归。 */
public class DownloadRedirectFlowTest {

    @Test
    public void openStreamUpgradesTrustedHttpAndRecomputesHeadersOnEveryHop() throws Exception {
        DownloadCenter.TaskState item = task("http://www.xiaohongshu.com/explore/1",
                PlatformType.XHS);
        List<Request> requests = new ArrayList<>();
        DownloadCenter.HopExecutor executor = request -> {
            requests.add(request);
            if (requests.size() == 1) {
                return redirect(request, "https://sns-video-bd.xhscdn.com/a.mp4");
            }
            return ok(request, "payload");
        };
        try (DownloadCenter.Stream stream = DownloadCenter.openStream(item, executor)) {
            byte[] buffer = new byte[32];
            int read = stream.input.read(buffer);
            assertEquals("payload",
                    new String(buffer, 0, read, StandardCharsets.UTF_8));
        }
        assertEquals(2, requests.size());
        Request first = requests.get(0);
        assertEquals("https://www.xiaohongshu.com/explore/1", first.url().toString());
        assertEquals("https://www.xiaohongshu.com/", first.header("Referer"));
        assertNull(first.header("Cookie"));
        assertNull(first.header("Authorization"));
        assertEquals(DownloadRedirectPolicy.userAgent(PlatformType.XHS),
                first.header("User-Agent"));

        Request second = requests.get(1);
        assertEquals("https://sns-video-bd.xhscdn.com/a.mp4", second.url().toString());
        assertNull("CDN 跳不得继承平台 Referer", second.header("Referer"));
        assertNull(second.header("Cookie"));
        assertNull(second.header("Authorization"));
        assertEquals(DownloadRedirectPolicy.userAgent(PlatformType.XHS),
                second.header("User-Agent"));
    }

    @Test
    public void crossPlatformRedirectIsRejectedBeforeSecondRequest() {
        DownloadCenter.TaskState item = task("https://sns-img-bd.xhscdn.com/a.jpg",
                PlatformType.XHS);
        AtomicInteger calls = new AtomicInteger();
        DownloadCenter.HopExecutor executor = request -> {
            calls.incrementAndGet();
            return redirect(request, "https://v3-web.douyinvod.com/a.mp4");
        };
        try {
            DownloadCenter.openStream(item, executor);
            fail("跨平台重定向必须拒绝");
        } catch (IOException expected) {
            assertTrue("错误应说明可信域名白名单，实际: " + expected.getMessage(),
                    expected.getMessage().contains("白名单"));
        }
        assertEquals(1, calls.get());
    }

    @Test
    public void redirectLoopIsDetectedAndFailsClosed() {
        DownloadCenter.TaskState item = task("https://www.xiaohongshu.com/a", PlatformType.XHS);
        AtomicInteger calls = new AtomicInteger();
        DownloadCenter.HopExecutor executor = request -> {
            calls.incrementAndGet();
            if (request.url().toString().equals("https://www.xiaohongshu.com/a")) {
                return redirect(request, "https://sns-img-bd.xhscdn.com/b");
            }
            return redirect(request, "https://www.xiaohongshu.com/a");
        };
        try {
            DownloadCenter.openStream(item, executor);
            fail("重定向循环必须失败关闭");
        } catch (IOException expected) {
            assertTrue("应返回 REDIRECT_LOOP，实际: " + expected.getMessage(),
                    expected.getMessage().contains("REDIRECT_LOOP"));
        }
        assertEquals(2, calls.get());
    }

    @Test
    public void tooManyRedirectsIsRejected() {
        DownloadCenter.TaskState item = task("https://sns-img-bd.xhscdn.com/0",
                PlatformType.XHS);
        AtomicInteger calls = new AtomicInteger();
        DownloadCenter.HopExecutor executor = request -> {
            int index = calls.incrementAndGet();
            return redirect(request, "https://sns-img-bd.xhscdn.com/" + index);
        };
        try {
            DownloadCenter.openStream(item, executor);
            fail("超过最大跳数必须拒绝");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("REDIRECT_TOO_MANY"));
        }
        assertEquals(DownloadRedirectPolicy.MAX_REDIRECTS + 1, calls.get());
    }

    @Test
    public void d01TrailingDotHostIsRejectedConsistentlyForDownloadAndKuaishouMediaPolicy() {
        assertFalse(DownloadRedirectPolicy.isTrusted(
                PlatformType.XHS, "sns-img-bd.xhscdn.com."));
        assertFalse(DownloadRedirectPolicy.isTrusted(
                PlatformType.DOUYIN, "v3-web.douyinvod.com."));
        assertFalse(DownloadRedirectPolicy.isTrusted(
                PlatformType.KUAISHOU, "v1.kwaicdn.com.",
                com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose.VIDEO));
        for (String bad : new String[]{
                "https://sns-img-bd.xhscdn.com./a.jpg",
                "https://www.xiaohongshu.com./explore/1",
                "https://v3-web.douyinvod.com./a.mp4"}) {
            PlatformType platform = bad.contains("xhscdn") || bad.contains("xiaohongshu")
                    ? PlatformType.XHS : PlatformType.DOUYIN;
            try {
                DownloadRedirectPolicy.validateInitial(bad, platform);
                fail("尾随点 Host 必须拒绝: " + bad);
            } catch (IOException expected) {
                // expected
            }
        }
        try {
            DownloadRedirectPolicy.validateInitial("https://v1.kwaicdn.com./a.mp4",
                    PlatformType.KUAISHOU,
                    com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose.VIDEO);
            fail("快手尾随点 Host 必须拒绝");
        } catch (IOException expected) {
            // expected
        }
        HttpUrl current = HttpUrl.parse("https://sns-img-bd.xhscdn.com/a.jpg");
        try {
            DownloadRedirectPolicy.resolveRedirect(current,
                    "https://sns-img-bd.xhscdn.com./b.jpg", PlatformType.XHS);
            fail("重定向到尾随点 Host 必须拒绝");
        } catch (IOException expected) {
            // expected
        }
    }

    @Test
    public void trustedHttpIsUpgradedButArbitraryOrNonDefaultHttpIsRejected() throws Exception {
        assertEquals("https://sns-img-bd.xhscdn.com/a.jpg",
                DownloadRedirectPolicy.validateInitial(
                        "http://sns-img-bd.xhscdn.com/a.jpg", PlatformType.XHS).toString());
        assertEquals("https://v3-web.douyinvod.com/a.mp4",
                DownloadRedirectPolicy.validateInitial(
                        "http://v3-web.douyinvod.com/a.mp4", PlatformType.DOUYIN).toString());

        HttpUrl current = HttpUrl.parse("https://sns-img-bd.xhscdn.com/a.jpg");
        assertEquals("https://sns-img-bd.xhscdn.com/b.jpg",
                DownloadRedirectPolicy.resolveRedirect(current,
                        "http://sns-img-bd.xhscdn.com/b.jpg", PlatformType.XHS).toString());

        for (String bad : new String[]{
                "http://evil.example/a.jpg",
                "http://www.xiaohongshu.com:8080/a.jpg",
                "http://sns-img-bd.xhscdn.com:8080/a.jpg"}) {
            try {
                DownloadRedirectPolicy.validateInitial(bad, PlatformType.XHS);
                fail("不得接受非白名单或非默认端口明文地址: " + bad);
            } catch (IOException expected) {
                // expected
            }
        }
        assertTrue(DownloadRedirectPolicy.validateInitial(
                "https://sns-img-bd.xhscdn.com/a.jpg", PlatformType.XHS).isHttps());
    }

    @Test
    public void initialNon2xxIsRejected() {
        DownloadCenter.TaskState item = task("https://sns-img-bd.xhscdn.com/a.jpg",
                PlatformType.XHS);
        DownloadCenter.HopExecutor executor = request -> new Response.Builder()
                .request(request).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                .body(ResponseBody.create(null, new byte[0]))
                .build();
        try {
            DownloadCenter.openStream(item, executor);
            fail("非 2xx 必须失败");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("HTTP 403"));
        }
    }

    private static DownloadCenter.TaskState task(String url, PlatformType platform) {
        return new DownloadCenter.TaskState(new DownloadCenter.Task(
                url, "IMG_00001.jpg", "", "title", DownloadCenter.Kind.IMAGE,
                platform, ".jpg", null));
    }

    private static Response redirect(Request request, String location) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", location)
                .body(ResponseBody.create(null, new byte[0]))
                .build();
    }

    private static Response ok(Request request, String body) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(ResponseBody.create(MediaType.parse("image/jpeg"), body))
                .build();
    }
}

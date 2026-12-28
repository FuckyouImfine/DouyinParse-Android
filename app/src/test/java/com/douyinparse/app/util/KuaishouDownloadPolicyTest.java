package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadRedirectPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** T15-T17、T19：快手下载初始 Host、跨域重定向、循环异常与请求头脱敏。 */
public class KuaishouDownloadPolicyTest {

    private static final String VIDEO_URL = "https://v1.kwaicdn.com/ksc2/video.mp4?sign=TOP_SECRET";
    private static final String IMAGE_URL = "https://p2.a.yximgs.com/upic/image.jpg?sign=TOP_SECRET";

    @Test
    public void t15InitialHostMustBeExactAndMatchTaskPurpose() throws Exception {
        assertEquals(VIDEO_URL, DownloadRedirectPolicy.validateInitial(
                VIDEO_URL, PlatformType.KUAISHOU, MediaPurpose.VIDEO).toString());
        assertEquals(IMAGE_URL, DownloadRedirectPolicy.validateInitial(
                IMAGE_URL, PlatformType.KUAISHOU, MediaPurpose.IMAGE).toString());

        // 视频/图片用途不能交叉放行。
        assertInitialRejected(IMAGE_URL, MediaPurpose.VIDEO);
        assertInitialRejected(VIDEO_URL, MediaPurpose.IMAGE);
        // 无用途调用 fail-closed。
        try {
            DownloadRedirectPolicy.validateInitial(VIDEO_URL, PlatformType.KUAISHOU);
            fail("无用途旧入口对快手必须 fail-closed");
        } catch (IOException expected) {
            // expected
        }
        for (String bad : new String[]{
                "http://v1.kwaicdn.com/ksc2/video.mp4",
                "https://v1.kwaicdn.com:8443/ksc2/video.mp4",
                "https://user@v1.kwaicdn.com/ksc2/video.mp4",
                "https://v1.kwaicdn.com./ksc2/video.mp4",
                "https://v1.kwaicdn.com.evil.com/ksc2/video.mp4",
                "https://www.kuaishou.com/ksc2/video.mp4",
                "https://unknown.kwaicdn.com/ksc2/video.mp4"}) {
            assertInitialRejected(bad, MediaPurpose.VIDEO);
        }
    }

    @Test
    public void t16CrossDomainRedirectMustMatchPurposeAndExactHostEveryHop() throws Exception {
        // 视频 Host 重定向到图片 Host（跨用途）必须拒绝。
        DownloadCenter.TaskState videoTask = task(VIDEO_URL, DownloadCenter.Kind.VIDEO);
        try {
            DownloadCenter.openStream(videoTask, request -> redirect(request,
                    IMAGE_URL));
            fail("跨用途重定向必须拒绝");
        } catch (IOException expected) {
            // expected
        }
        // 重定向到未知/相似/页面 Host 必须拒绝。
        for (String badTarget : new String[]{
                "https://evil.example/ksc2/x.mp4",
                "https://v1.kwaicdn.com.evil.com/ksc2/x.mp4",
                "https://www.kuaishou.com/ksc2/x.mp4",
                "http://v1.kwaicdn.com/ksc2/x.mp4"}) {
            try {
                DownloadCenter.openStream(videoTask, request -> redirect(request, badTarget));
                fail("不可信重定向必须拒绝: " + badTarget);
            } catch (IOException expected) {
                // expected
            }
        }

        // 同用途可信精确 Host 的跨域重定向允许，且每一跳都不携带 Cookie/Authorization。
        List<Request> requests = new ArrayList<>();
        DownloadCenter.TaskState okTask = task(VIDEO_URL, DownloadCenter.Kind.VIDEO);
        DownloadCenter.Stream stream = DownloadCenter.openStream(okTask, request -> {
            requests.add(request);
            if (requests.size() == 1) {
                return redirect(request, "https://v23-3.kwaicdn.com/ksc2/final.mp4");
            }
            return ok(request, "ok");
        });
        stream.close();
        assertEquals(2, requests.size());
        assertEquals("v1.kwaicdn.com", requests.get(0).url().host());
        assertEquals("v23-3.kwaicdn.com", requests.get(1).url().host());
        for (Request request : requests) {
            assertNull(request.header("Cookie"));
            assertNull(request.header("Authorization"));
            assertNull("CDN 不携带平台 Referer", request.header("Referer"));
            assertTrue(request.header("User-Agent") != null
                    && !request.header("User-Agent").isEmpty());
        }
    }

    @Test
    public void t17RedirectLoopTooManyEmptyLocationAndExceptionsFailClosed() {
        DownloadCenter.TaskState task = task(VIDEO_URL, DownloadCenter.Kind.VIDEO);
        // 自循环 Location 回到当前 URL -> REDIRECT_LOOP
        try {
            DownloadCenter.openStream(task, request -> redirect(request,
                    request.url().toString()));
            fail("自循环必须拒绝");
        } catch (IOException expected) {
            assertTrue(String.valueOf(expected.getMessage()).contains("REDIRECT_LOOP"));
        }
        // A -> B -> A 循环
        try {
            DownloadCenter.openStream(task, request -> {
                if (request.url().host().equals("v1.kwaicdn.com")) {
                    return redirect(request, "https://v23-3.kwaicdn.com/ksc2/b.mp4");
                }
                return redirect(request, VIDEO_URL);
            });
            fail("跨域循环必须拒绝");
        } catch (IOException expected) {
            assertTrue(String.valueOf(expected.getMessage()).contains("REDIRECT_LOOP"));
        }
        // 超过最大重定向次数
        try {
            DownloadCenter.openStream(task, request -> redirect(request,
                    "https://v23-3.kwaicdn.com/ksc2/next.mp4?hop=" + System.nanoTime()));
            fail("重定向次数超限必须拒绝");
        } catch (IOException expected) {
            // expected: REDIRECT_TOO_MANY 或循环；二者均为 fail-closed
            assertTrue(String.valueOf(expected.getMessage()).contains("REDIRECT"));
        }
        // 缺少 Location
        try {
            DownloadCenter.openStream(task, request -> redirect(request, ""));
            fail("空 Location 必须拒绝");
        } catch (IOException expected) {
            // expected
        }
        // 非 3xx 非 2xx 响应
        try {
            DownloadCenter.openStream(task, request -> new Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1)
                    .code(403).message("Forbidden")
                    .body(ResponseBody.create(null, new byte[0])).build());
            fail("403 必须失败");
        } catch (IOException expected) {
            assertTrue(String.valueOf(expected.getMessage()).contains("403"));
        }
    }

    private static void assertInitialRejected(String url, MediaPurpose purpose) {
        try {
            DownloadRedirectPolicy.validateInitial(url, PlatformType.KUAISHOU, purpose);
            fail("预期拒绝: " + url);
        } catch (IOException expected) {
            assertFalse(expected.getMessage() == null || expected.getMessage().isEmpty());
        }
    }

    private static DownloadCenter.TaskState task(String url, DownloadCenter.Kind kind) {
        String ext = kind == DownloadCenter.Kind.VIDEO ? ".mp4" : ".jpg";
        return new DownloadCenter.TaskState(new DownloadCenter.Task(
                url, "test" + ext, "", "title", kind, PlatformType.KUAISHOU, ext, null));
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
                .body(ResponseBody.create(MediaType.parse("video/mp4"), body))
                .build();
    }
}
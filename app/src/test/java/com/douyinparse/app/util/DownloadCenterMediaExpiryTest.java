package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.douyinparse.app.core.platform.PlatformType;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.Collections;

import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** 下载 401/403/410 标记媒体链接可能失效；不删除缓存、不触发解析，其它错误不误标。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloadCenterMediaExpiryTest {

    private DownloadCenter center;

    @After
    public void tearDown() throws Exception {
        if (center != null) {
            center.setHopExecutorForTest(null);
            resetCenter(center);
        }
    }

    @Test
    public void unauthorizedForbiddenGoneMarkTaskStaleAndKeepCacheKey() throws Exception {
        center = DownloadCenter.get(RuntimeEnvironment.getApplication());
        for (int status : new int[]{401, 403, 410}) {
            resetCenter(center);
            center.setHopExecutorForTest(request -> new Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1)
                    .code(status).message("blocked")
                    .body(ResponseBody.create(MediaType.parse("text/plain"), ""))
                    .build());
            DownloadCenter.Task task = new DownloadCenter.Task(
                    "https://sns-img-bd.xhscdn.com/expired.jpg", "IMG_00001.jpg", "",
                    "title", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg",
                    "红书解析", "xhs:test-cache-key");
            center.start(Collections.singletonList(task));
            waitIdle(center, 5000);
            DownloadCenter.State state = center.snapshot();
            assertEquals(1, state.tasks.size());
            DownloadCenter.TaskState item = state.tasks.get(0);
            assertEquals(DownloadCenter.ItemStatus.FAILED, item.status);
            assertEquals(status, item.httpStatus);
            assertTrue("HTTP " + status + " 应标记媒体可能失效", item.mediaUrlMaybeStale);
            assertTrue(item.message.contains("媒体链接可能已失效"));
            assertTrue(item.message.contains(String.valueOf(status)));
            assertEquals("任务必须保留缓存关联用于失效标记", "xhs:test-cache-key",
                    item.cacheKey);
            assertEquals("xhs:test-cache-key", task.cacheKey);
        }
    }

    @Test
    public void serverErrorDoesNotMarkMediaStale() throws Exception {
        center = DownloadCenter.get(RuntimeEnvironment.getApplication());
        resetCenter(center);
        center.setHopExecutorForTest(request -> new Response.Builder()
                .request(request).protocol(Protocol.HTTP_1_1)
                .code(500).message("Server Error")
                .body(ResponseBody.create(MediaType.parse("text/plain"), ""))
                .build());
        DownloadCenter.Task task = new DownloadCenter.Task(
                "https://v3-web.douyinvod.com/a.mp4", "IMG_00001.mp4", "",
                "title", DownloadCenter.Kind.VIDEO, PlatformType.DOUYIN, ".mp4",
                "猫の梦", "douyin:test-cache-key");
        center.start(Collections.singletonList(task));
        waitIdle(center, 5000);
        DownloadCenter.TaskState item = center.snapshot().tasks.get(0);
        assertEquals(DownloadCenter.ItemStatus.FAILED, item.status);
        assertEquals(500, item.httpStatus);
        assertFalse("HTTP 500 不应误判为媒体链接失效", item.mediaUrlMaybeStale);
        assertFalse(item.message.contains("媒体链接可能已失效"));
    }

    private static void resetCenter(DownloadCenter center) throws Exception {
        Field stateField = DownloadCenter.class.getDeclaredField("state");
        stateField.setAccessible(true);
        stateField.set(center, new DownloadCenter.State());
    }

    private static void waitIdle(DownloadCenter center, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (center.isRunning() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        long settle = System.currentTimeMillis() + 1000;
        while (center.isRunning() && System.currentTimeMillis() < settle) {
            Thread.sleep(20);
        }
    }
}
package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Stage 1B：P1-04/P2-03 下载中心并发 start、状态字段透传。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloadCenterStage1Test {

    private DownloadCenter center;

    @After
    public void tearDown() throws Exception {
        if (center != null) {
            center.setHopExecutorForTest(null);
            resetCenter(center);
        }
    }

    @Test
    public void copyItemPreservesMediaLibraryVisibilityConfirmed() throws Exception {
        DownloadCenter.TaskState source = new DownloadCenter.TaskState(new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "IMG_00001.jpg", "",
                "t", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析"));
        source.mediaLibraryVisibilityConfirmed = true;
        source.visibilityRisk = false;
        source.publishState = "MEDIASTORE_VERIFIED";
        Method copyItem = DownloadCenter.class.getDeclaredMethod(
                "copyItem", DownloadCenter.TaskState.class);
        copyItem.setAccessible(true);
        DownloadCenter.TaskState copy = (DownloadCenter.TaskState) copyItem.invoke(null, source);
        assertTrue(copy.mediaLibraryVisibilityConfirmed);
        assertEquals("MEDIASTORE_VERIFIED", copy.publishState);
    }

    @Test
    public void concurrentStartOnlyAcceptsOneBatch() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        center = DownloadCenter.get(context);
        resetCenter(center);

        CountDownLatch hopEntered = new CountDownLatch(1);
        CountDownLatch releaseHop = new CountDownLatch(1);
        center.setHopExecutorForTest(request -> {
            hopEntered.countDown();
            try {
                releaseHop.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(MediaType.parse("image/jpeg"), "data"))
                    .build();
        });

        DownloadCenter.Task first = new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "IMG_00001.jpg", "",
                "first", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析");
        center.start(Collections.singletonList(first));
        assertTrue("首批任务应已进入下载执行", hopEntered.await(5, TimeUnit.SECONDS));

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger busy = new AtomicInteger();
        for (int i = 0; i < threads; i++) {
            final int index = i;
            pool.execute(() -> {
                try {
                    go.await(5, TimeUnit.SECONDS);
                    DownloadCenter.Task other = new DownloadCenter.Task(
                            "https://sns-img-bd.xhscdn.com/b" + index + ".jpg",
                            "IMG_00002.jpg", "", "other", DownloadCenter.Kind.IMAGE,
                            PlatformType.XHS, ".jpg", "红书解析");
                    center.start(Collections.singletonList(other));
                    String message = center.snapshot().resultMessage;
                    if (message != null && message.contains("已有下载任务进行中")) {
                        busy.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        go.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals("下载进行中时其余并发 start 必须全部被拒绝", threads, busy.get());
        DownloadCenter.State runningState = center.snapshot();
        assertEquals("并发 start 不得替换当前批次任务", 1, runningState.tasks.size());
        assertEquals("https://sns-img-bd.xhscdn.com/a.jpg", runningState.tasks.get(0).url);

        releaseHop.countDown();
        waitIdle(center, 8000);
        DownloadCenter.State finished = center.snapshot();
        assertFalse(finished.running);
        assertEquals(1, finished.tasks.size());
        assertEquals("https://sns-img-bd.xhscdn.com/a.jpg", finished.tasks.get(0).url);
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
        assertNotNull(center.snapshot());
    }
}

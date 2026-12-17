package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.util.DownloadCenter;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Phase 2 下载命名强制策略、平台目录与并发生成回归。 */
public class Phase2DownloadNamingTest {

    @Test
    public void xhsAndDouyinUseUnifiedFiveDigitNamingAndSeparateFolders() {
        assertEquals("红书解析", DownloadNamingPolicy.folderFor(PlatformType.XHS));
        assertEquals("猫の梦", DownloadNamingPolicy.folderFor(PlatformType.DOUYIN));

        DownloadCenter.Task xhsImage = new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/abc.png?x=1", "笔记标题.jpg", "",
                "标题", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".png", null);
        assertTrue(xhsImage.name.matches("^IMG_\\d{5}\\.png$"));
        assertEquals("红书解析", xhsImage.targetDirectory);
        assertEquals(PlatformType.XHS, xhsImage.platformType);
        assertEquals(DownloadCenter.Kind.IMAGE, xhsImage.mediaType);
        assertEquals("标题", xhsImage.title);

        DownloadCenter.Task xhsVideo = new DownloadCenter.Task(
                "https://sns-video-bd.xhscdn.com/v.mp4", "title", "",
                "标题", DownloadCenter.Kind.VIDEO, PlatformType.XHS, ".mp4", "红书解析");
        assertTrue(xhsVideo.name.matches("^IMG_\\d{5}\\.mp4$"));

        DownloadCenter.Task douyin = new DownloadCenter.Task(
                "https://v3-web.douyinvod.com/a.mp4", "海边日落",
                "", "海边日落", DownloadCenter.Kind.VIDEO);
        assertTrue("任意标题形式的任务名必须被强制替换为命名策略",
                douyin.name.matches("^IMG_\\d{5}\\.mp4$"));
        assertEquals("海边日落", douyin.title);
        assertEquals("猫の梦", douyin.targetDirectory);
        assertEquals(PlatformType.DOUYIN, douyin.platformType);
    }

    @Test
    public void taskConstructorCannotBypassNamingPolicyWithTitleOrMismatchedExtension() {
        DownloadCenter.Task custom = new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "用户标题_封面.jpg", "",
                "t", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析");
        assertTrue(DownloadNamingPolicy.isValidFileName(custom.name));

        DownloadCenter.Task mismatchExt = new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "IMG_12345.png", "",
                "t", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析");
        assertTrue("扩展名不匹配的预置名必须重新生成",
                mismatchExt.name.matches("^IMG_\\d{5}\\.jpg$"));
        assertFalse(mismatchExt.name.equals("IMG_12345.png"));

        DownloadCenter.Task valid = new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "IMG_00000.jpg", "",
                "t", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析");
        assertEquals("IMG_00000.jpg", valid.name);

        DownloadCenter.Task validMax = new DownloadCenter.Task(
                "https://sns-video-bd.xhscdn.com/a.mp4", "IMG_99999.mp4", "",
                "t", DownloadCenter.Kind.VIDEO, PlatformType.XHS, ".mp4", "红书解析");
        assertEquals("IMG_99999.mp4", validMax.name);
    }

    @Test
    public void reserveUniqueNameSupportsBoundariesAndSkipsExistingFiles() throws Exception {
        AtomicInteger attempt = new AtomicInteger();
        String first = DownloadNamingPolicy.reserveUniqueName(".jpg",
                name -> name.equals("IMG_00000.jpg"),
                bound -> attempt.getAndIncrement() == 0 ? 0 : 1);
        assertEquals("IMG_00001.jpg", first);
        DownloadNamingPolicy.releaseReservedName(first);

        String max = DownloadNamingPolicy.reserveUniqueName(".mp4",
                name -> false, bound -> 99999);
        assertEquals("IMG_99999.mp4", max);
        DownloadNamingPolicy.releaseReservedName(max);
    }

    @Test
    public void concurrentReservationNeverDuplicates() throws Exception {
        int total = 64;
        Set<String> names = Collections.synchronizedSet(new HashSet<>());
        AtomicInteger counter = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(total);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        List<String> reserved = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < total; i++) {
            pool.execute(() -> {
                try {
                    start.await();
                    String name = DownloadNamingPolicy.reserveUniqueName(
                            ".jpg", candidate -> false,
                            bound -> counter.getAndIncrement() % 1000);
                    names.add(name);
                    reserved.add(name);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertEquals("并发任务不得分配到重复文件名", total, names.size());
        for (String name : reserved) {
            assertTrue(DownloadNamingPolicy.isValidFileName(name));
            assertTrue(name.matches("^IMG_\\d{5}\\.jpg$"));
            DownloadNamingPolicy.releaseReservedName(name);
        }
    }

    @Test
    public void taskStateSnapshotCopyPreservesPublishAndDiagnosticFields() throws Exception {
        DownloadCenter.TaskState source = new DownloadCenter.TaskState(new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "IMG_00001.jpg", "",
                "t", DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析"));
        source.status = DownloadCenter.ItemStatus.DONE;
        source.downloadStatus = DownloadCenter.ItemStatus.DONE;
        source.percent = 100;
        source.progress = 100;
        source.bytes = 12;
        source.totalBytes = 12;
        source.atomicPublish = false;
        source.visibilityRisk = true;
        source.tempCleanupFailed = true;
        source.publishState = "PUBLISH_VERIFY_FAILED";
        source.diagnostic = "MEDIASTORE_NAME_CONFLICT: test";
        java.lang.reflect.Method copyItem = DownloadCenter.class.getDeclaredMethod(
                "copyItem", DownloadCenter.TaskState.class);
        copyItem.setAccessible(true);
        DownloadCenter.TaskState copy = (DownloadCenter.TaskState) copyItem.invoke(null, source);
        assertEquals(source.atomicPublish, copy.atomicPublish);
        assertEquals(source.visibilityRisk, copy.visibilityRisk);
        assertEquals(source.tempCleanupFailed, copy.tempCleanupFailed);
        assertEquals(source.publishState, copy.publishState);
        assertEquals(source.diagnostic, copy.diagnostic);
        assertEquals(source.taskId, copy.taskId);
        assertEquals(source.platformType, copy.platformType);
        assertEquals(source.targetDirectory, copy.targetDirectory);
        assertEquals(source.status, copy.status);
        assertEquals(source.downloadStatus, copy.downloadStatus);
        assertEquals(source.percent, copy.percent);
        assertEquals(source.progress, copy.progress);
    }

    @Test
    public void resolveExtensionPreservesOriginalFormatAndHandlesLive() {
        assertEquals(".png",
                DownloadNamingPolicy.resolveExtension("https://sns-img-bd.xhscdn.com/a.png?x=1", ".jpg"));
        assertEquals(".webp",
                DownloadNamingPolicy.resolveExtension("https://sns-img-bd.xhscdn.com/a.webp#f", ".jpg"));
        assertEquals(".mp4",
                DownloadNamingPolicy.resolveExtension("https://sns-video-bd.xhscdn.com/live.mp4", ".mp4"));
        assertEquals(".jpg",
                DownloadNamingPolicy.resolveExtension("https://sns-img-bd.xhscdn.com/token", ".jpg"));
        assertEquals("image/png", DownloadNamingPolicy.mimeForExtension(".png"));
        assertEquals("video/mp4", DownloadNamingPolicy.mimeForExtension(".mp4"));
        assertNotNull(DownloadNamingPolicy.folderFor(PlatformType.XHS));
    }
}
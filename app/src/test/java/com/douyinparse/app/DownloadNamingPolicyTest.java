package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class DownloadNamingPolicyTest {

    @Test
    public void generatesExactlyFiveDigitsAndPreservesExtension() {
        for (int i = 0; i < 200; i++) {
            String jpg = DownloadNamingPolicy.generateCandidate(".jpg");
            String png = DownloadNamingPolicy.generateCandidate(".png");
            String mp4 = DownloadNamingPolicy.generateCandidate(".mp4");
            assertTrue(jpg.matches("^IMG_\\d{5}\\.jpg$"));
            assertTrue(png.matches("^IMG_\\d{5}\\.png$"));
            assertTrue(mp4.matches("^IMG_\\d{5}\\.mp4$"));
            assertTrue(DownloadNamingPolicy.isValidFileName(jpg));
        }
    }

    @Test
    public void allowsLeadingZerosAndBoundaryNumbers() {
        assertEquals("IMG_00000.jpg",
                DownloadNamingPolicy.generateCandidate(".jpg", bound -> 0));
        assertEquals("IMG_00009.png",
                DownloadNamingPolicy.generateCandidate(".png", bound -> 9));
        assertEquals("IMG_48317.jpg",
                DownloadNamingPolicy.generateCandidate(".jpg", bound -> 48317));
        assertEquals("IMG_99999.mp4",
                DownloadNamingPolicy.generateCandidate(".mp4", bound -> 99999));
    }

    @Test
    public void resolvesRealExtensionsAndRejectsTitleLikeNames() {
        assertEquals(".png", DownloadNamingPolicy.resolveExtension(
                "https://cdn.example.com/a/b.png?x=1", ".jpg"));
        assertEquals(".mp4", DownloadNamingPolicy.resolveExtension(
                "https://cdn.example.com/live/1.MP4#frag", ".jpg"));
        assertEquals(".jpg", DownloadNamingPolicy.resolveExtension(
                "https://cdn.example.com/image", ".jpg"));
        assertEquals(".webp", DownloadNamingPolicy.resolveExtension(
                "https://cdn.example.com/a.webp", ".jpg"));
        String name = DownloadNamingPolicy.generateCandidate(".jpg");
        assertFalse(name.contains("作者"));
        assertFalse(name.contains("标题"));
        assertFalse(name.contains("douyin"));
        assertFalse(name.contains("xhs"));
    }

    @Test
    public void foldersAreSharedAcrossPlatforms() {
        assertEquals("猫の梦", DownloadNamingPolicy.folderFor(PlatformType.DOUYIN));
        assertEquals("猫の梦", DownloadNamingPolicy.folderFor(PlatformType.XHS));
    }

    @Test
    public void reserveSkipsExistingAndInFlightNames() throws Exception {
        Set<String> existing = new HashSet<>();
        existing.add("IMG_00000.jpg");
        existing.add("IMG_00001.jpg");
        AtomicInteger seq = new AtomicInteger(0);
        String first = DownloadNamingPolicy.reserveUniqueName(".jpg",
                existing::contains, bound -> seq.getAndIncrement());
        assertEquals("IMG_00002.jpg", first);
        String second = DownloadNamingPolicy.reserveUniqueName(".jpg",
                existing::contains, bound -> seq.getAndIncrement());
        assertEquals("在途名称应被跳过", "IMG_00003.jpg", second);
        assertNotEquals("并发/在途名称不得重复", first, second);
        DownloadNamingPolicy.releaseReservedName(first);
        DownloadNamingPolicy.releaseReservedName(second);
    }

    @Test
    public void concurrentReservationsNeverShareName() throws Exception {
        Set<String> existing = new HashSet<>();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<String> names = new ArrayList<>();
        List<Thread> workers = new ArrayList<>();
        Object collectLock = new Object();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    AtomicInteger local = new AtomicInteger(0);
                    String name = DownloadNamingPolicy.reserveUniqueName(".jpg",
                            existing::contains, bound -> local.getAndIncrement());
                    synchronized (collectLock) {
                        names.add(name);
                    }
                    Thread.sleep(5);
                    DownloadNamingPolicy.releaseReservedName(name);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            workers.add(t);
            t.start();
        }
        start.countDown();
        for (Thread t : workers) {
            t.join();
        }
        assertEquals(threads, names.size());
        Set<String> unique = new HashSet<>(names);
        assertEquals("并发任务不得分配到相同文件名", threads, unique.size());
        for (String name : names) {
            assertTrue("文件名必须符合 IMG_#####.ext", DownloadNamingPolicy.isValidFileName(name));
        }
    }

    @Test(expected = IOException.class)
    public void throwsWhenNoAvailableName() throws Exception {
        DownloadNamingPolicy.reserveUniqueName(".jpg", name -> true, bound -> 0);
    }
}
package com.douyinparse.app.download;

import com.douyinparse.app.cache.ParseCacheFixtures;
import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.DownloadCenter;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 下载任务从完整解析结果快照构建，不依赖页面/解析接口，并保留缓存关联。 */
public class DownloadTaskFactoryTest {

    @Test
    public void douyinVideoUsesSelectedQualityAndAttachesCacheKey() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                "7500000000000000001", 1000L);
        List<DownloadCenter.Task> tasks = DownloadTaskFactory.createForSelected(
                entry.result, 1, false, Collections.emptySet(), entry.cacheKey);
        assertEquals(1, tasks.size());
        DownloadCenter.Task task = tasks.get(0);
        assertEquals("https://v26-web.douyinvod.com/720.mp4", task.url);
        assertEquals(DownloadCenter.Kind.VIDEO, task.kind);
        assertEquals(PlatformType.DOUYIN, task.platformType);
        assertTrue(task.name.matches("^IMG_\\d{5}\\.mp4$"));
        assertEquals("猫の梦", task.targetDirectory);
        assertEquals("抖音视频标题", task.title);
        assertEquals(entry.cacheKey, task.cacheKey);
    }

    @Test
    public void douyinAlbumSelectionAndLivePreviewKeepPairingAndNaming() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinLiveAlbumEntry(
                "7500000000000000002", 1000L, 1000L + 3600000L);
        List<DownloadCenter.Task> selected = DownloadTaskFactory.createForSelected(
                entry.result, 0, true, Collections.singleton(1), entry.cacheKey);
        assertEquals(1, selected.size());
        DownloadCenter.Task albumTask = selected.get(0);
        assertEquals(DownloadCenter.Kind.VIDEO, albumTask.kind);
        assertTrue(albumTask.url.startsWith("https://v26-web.douyinvod.com/live-2.mp4"));
        assertEquals("Live 图集 · 2", albumTask.title);
        assertTrue(albumTask.name.matches("^IMG_\\d{5}\\.mp4$"));
        assertEquals(entry.cacheKey, albumTask.cacheKey);

        String cover = entry.result.douyinAweme.album.displayUrls().get(0);
        List<DownloadCenter.Task> preview = DownloadTaskFactory.createForPreview(
                entry.result, cover, 0, entry.cacheKey);
        assertEquals("Live 预览应联合生成图片与实况视频任务", 2, preview.size());
        assertEquals(DownloadCenter.Kind.IMAGE, preview.get(0).kind);
        assertEquals(cover, preview.get(0).url);
        assertEquals(DownloadCenter.Kind.VIDEO, preview.get(1).kind);
        assertTrue(preview.get(1).url.startsWith("https://v26-web.douyinvod.com/live-1.mp4"));
        assertEquals(entry.cacheKey, preview.get(1).cacheKey);
    }

    @Test
    public void xhsGallerySelectedAndPreviewIncludeLiveVideoAndPreserveFields() {
        ParseCacheEntry entry = ParseCacheFixtures.xhsEntry(
                "65a100000000000000000009", 1000L);
        List<DownloadCenter.Task> all = DownloadTaskFactory.createForSelected(
                entry.result, 0, false, Collections.emptySet(), entry.cacheKey);
        assertEquals("小红书图集：1 张图 + 1 个实况视频", 2, all.size());
        assertEquals(DownloadCenter.Kind.IMAGE, all.get(0).kind);
        assertEquals(DownloadCenter.Kind.VIDEO, all.get(1).kind);
        assertTrue(all.get(0).name.matches("^IMG_\\d{5}\\.jpg$"));
        assertTrue(all.get(1).name.matches("^IMG_\\d{5}\\.mp4$"));
        assertEquals(PlatformType.XHS, all.get(0).platformType);
        assertEquals("猫の梦", all.get(0).targetDirectory);
        assertEquals(entry.cacheKey, all.get(0).cacheKey);

        List<DownloadCenter.Task> selected = DownloadTaskFactory.createForSelected(
                entry.result, 0, true, Collections.singleton(0), entry.cacheKey);
        assertEquals(2, selected.size());

        List<DownloadCenter.Task> preview = DownloadTaskFactory.createForPreview(
                entry.result, "https://sns-img-qc.xhscdn.com/img-1.jpg", 0, entry.cacheKey);
        assertEquals(2, preview.size());
        assertEquals(DownloadCenter.Kind.IMAGE, preview.get(0).kind);
        assertEquals(DownloadCenter.Kind.VIDEO, preview.get(1).kind);
        assertEquals("https://sns-video-qc.xhscdn.com/live-1.mp4", preview.get(1).url);
        assertEquals(entry.cacheKey, preview.get(1).cacheKey);
    }

    @Test
    public void snapshotTasksRemainValidAfterCacheClearedAndNoParserDependency() {
        ParseCacheEntry entry = ParseCacheFixtures.xhsEntry(
                "65a100000000000000000010", 1000L);
        UnifiedParseResult snapshot = entry.result;
        List<DownloadCenter.Task> tasks = DownloadTaskFactory.createForSelected(
                snapshot, 0, false, Collections.emptySet(), entry.cacheKey);
        assertFalse(tasks.isEmpty());
        assertTrue(entry.cacheKey.startsWith("xhs:"));
        assertEquals("快照中的媒体资源保留完整 detailJson 与 tags",
                "{\"raw\":true,\"workId\":\"65a100000000000000000010\"}",
                snapshot.xhsData.detailJson);
        assertEquals(Arrays.asList("旅行", "美食"), snapshot.xhsData.tags);
    }
}
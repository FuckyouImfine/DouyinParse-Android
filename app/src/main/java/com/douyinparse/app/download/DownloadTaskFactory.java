package com.douyinparse.app.download;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.util.Fmt;
import com.douyinparse.app.xhs.model.XhsWorkData;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 从完整的统一解析结果快照构建下载任务，不依赖解析页面视图或重新调用平台解析接口。
 *
 * <p>命名、扩展名、目标目录与平台字段完全复用 {@link DownloadNamingPolicy} 与原解析页规则；
 * 每个任务附带可选 cacheKey，便于下载 401/403/410 失败时标记对应缓存媒体 URL 可能失效，
 * 而不会删除作品元数据或触发自动重新解析。</p>
 */
public final class DownloadTaskFactory {

    private DownloadTaskFactory() {
    }

    /**
     * 结果页「下载」按钮使用：按平台/媒体类型构建整批或所选图集任务。
     *
     * @param qualityIndex     抖音视频当前选择的清晰度下标
     * @param selectionMode    图集是否处于多选下载
     * @param selectedIndexes  多选下标
     * @param cacheKey         解析缓存键，可为空
     */
    public static List<DownloadCenter.Task> createForSelected(
            UnifiedParseResult result, int qualityIndex, boolean selectionMode,
            Set<Integer> selectedIndexes, String cacheKey) {
        List<DownloadCenter.Task> tasks = new ArrayList<>();
        if (result == null) {
            return tasks;
        }
        if (result.douyinAweme != null) {
            appendDouyinSelected(tasks, result.douyinAweme, qualityIndex,
                    selectionMode, selectedIndexes, cacheKey);
        } else if (result.xhsData != null) {
            appendXhsSelected(tasks, result.xhsData, selectionMode, selectedIndexes, cacheKey);
        } else if (result.kuaishouData != null) {
            appendKuaishouSelected(tasks, result.kuaishouData, selectionMode, selectedIndexes,
                    cacheKey);
        }
        return tasks;
    }

    /**
     * 图集预览页「保存这张」使用：图片与 Live 实况视频仍作为同一批任务联合提交。
     */
    public static List<DownloadCenter.Task> createForPreview(
            UnifiedParseResult result, String url, int index, String cacheKey) {
        List<DownloadCenter.Task> tasks = new ArrayList<>();
        if (result == null || url == null || url.trim().isEmpty()) {
            return tasks;
        }
        if (result.douyinAweme != null) {
            appendDouyinPreview(tasks, result.douyinAweme, url, index, cacheKey);
        } else if (result.xhsData != null) {
            appendXhsPreview(tasks, result.xhsData, url, cacheKey);
        } else if (result.kuaishouData != null) {
            appendKuaishouPreview(tasks, result.kuaishouData, url, cacheKey);
        }
        return tasks;
    }

    private static void appendDouyinSelected(List<DownloadCenter.Task> tasks, Aweme aweme,
                                             int qualityIndex, boolean selectionMode,
                                             Set<Integer> selectedIndexes, String cacheKey) {
        if (aweme == null) {
            return;
        }
        String folder = DownloadNamingPolicy.folderFor(PlatformType.DOUYIN);
        String base = Fmt.fileName(aweme.desc, aweme.awemeId);
        if (aweme.isAlbum() && aweme.album != null) {
            DownloadCenter.Kind kind = aweme.album.live
                    ? DownloadCenter.Kind.VIDEO : DownloadCenter.Kind.IMAGE;
            List<Integer> indexes = new ArrayList<>();
            if (selectionMode) {
                if (selectedIndexes != null) {
                    indexes.addAll(selectedIndexes);
                }
            } else {
                for (int i = 0; i < aweme.album.urls.size(); i++) {
                    indexes.add(i);
                }
            }
            for (int index : indexes) {
                if (index < 0 || index >= aweme.album.urls.size()) {
                    continue;
                }
                String title = aweme.desc == null || aweme.desc.trim().isEmpty()
                        ? base
                        : aweme.desc.trim() + " · " + (index + 1);
                String mediaUrl = aweme.album.urls.get(index);
                String ext = DownloadNamingPolicy.resolveExtension(mediaUrl,
                        kind == DownloadCenter.Kind.IMAGE ? ".jpg" : ".mp4");
                tasks.add(new DownloadCenter.Task(mediaUrl,
                        DownloadNamingPolicy.generateCandidate(ext),
                        aweme.coverUrl, title, kind, PlatformType.DOUYIN, ext, folder,
                        cacheKey));
            }
            return;
        }
        if (aweme.qualities == null || aweme.qualities.isEmpty()) {
            return;
        }
        int safeIndex = Math.max(0, Math.min(qualityIndex, aweme.qualities.size() - 1));
        Quality quality = aweme.qualities.get(safeIndex);
        if (quality == null || quality.url == null || quality.url.trim().isEmpty()) {
            return;
        }
        String videoExt = DownloadNamingPolicy.resolveExtension(quality.url, ".mp4");
        tasks.add(new DownloadCenter.Task(quality.url,
                DownloadNamingPolicy.generateCandidate(videoExt),
                aweme.coverUrl, aweme.desc, DownloadCenter.Kind.VIDEO,
                PlatformType.DOUYIN, videoExt, folder, cacheKey));
    }

    private static void appendXhsSelected(List<DownloadCenter.Task> tasks, XhsWorkData data,
                                          boolean selectionMode, Set<Integer> selectedIndexes,
                                          String cacheKey) {
        if (data == null) {
            return;
        }
        String folder = DownloadNamingPolicy.folderFor(PlatformType.XHS);
        String title = data.title == null || data.title.trim().isEmpty()
                ? (data.description == null ? "" : data.description.trim())
                : data.title.trim();
        String cover = data.coverUrl == null ? "" : data.coverUrl;
        List<UnifiedMediaItem> imageItems = uniqueImages(data);
        if (!imageItems.isEmpty()) {
            List<Integer> indexes = new ArrayList<>();
            if (selectionMode) {
                if (selectedIndexes != null) {
                    indexes.addAll(selectedIndexes);
                }
            } else {
                for (int i = 0; i < imageItems.size(); i++) {
                    indexes.add(i);
                }
            }
            for (int index : indexes) {
                if (index < 0 || index >= imageItems.size()) {
                    continue;
                }
                UnifiedMediaItem item = imageItems.get(index);
                String mediaUrl = item.url;
                String imageExt = DownloadNamingPolicy.resolveExtension(mediaUrl, ".jpg");
                tasks.add(new DownloadCenter.Task(mediaUrl,
                        DownloadNamingPolicy.generateCandidate(imageExt),
                        cover, title, DownloadCenter.Kind.IMAGE, PlatformType.XHS,
                        imageExt, folder, cacheKey));
                String liveUrl = item.liveVideoUrl;
                if (liveUrl != null && !liveUrl.trim().isEmpty()) {
                    String liveExt = DownloadNamingPolicy.resolveExtension(liveUrl, ".mp4");
                    tasks.add(new DownloadCenter.Task(liveUrl,
                            DownloadNamingPolicy.generateCandidate(liveExt),
                            cover, title, DownloadCenter.Kind.VIDEO, PlatformType.XHS,
                            liveExt, folder, cacheKey));
                }
            }
            return;
        }
        String videoUrl = data.videoUrl == null ? "" : data.videoUrl.trim();
        if (videoUrl.isEmpty()) {
            for (UnifiedMediaItem item : data.mediaResources) {
                if (item != null && "video".equals(item.mediaType)
                        && item.url != null && !item.url.trim().isEmpty()) {
                    videoUrl = item.url.trim();
                    break;
                }
            }
        }
        if (videoUrl.isEmpty()) {
            return;
        }
        String videoExt = DownloadNamingPolicy.resolveExtension(videoUrl, ".mp4");
        tasks.add(new DownloadCenter.Task(videoUrl,
                DownloadNamingPolicy.generateCandidate(videoExt),
                cover, title, DownloadCenter.Kind.VIDEO, PlatformType.XHS,
                videoExt, folder, cacheKey));
    }

    private static void appendDouyinPreview(List<DownloadCenter.Task> tasks, Aweme aweme,
                                            String url, int index, String cacheKey) {
        if (aweme == null) {
            return;
        }
        String folder = DownloadNamingPolicy.folderFor(PlatformType.DOUYIN);
        String name = Fmt.fileName(aweme.desc == null ? "" : aweme.desc, "douyin_image");
        String title = aweme.desc == null || aweme.desc.trim().isEmpty()
                ? name : aweme.desc.trim();
        String cover = aweme.coverUrl == null ? "" : aweme.coverUrl;
        String imageExt = DownloadNamingPolicy.resolveExtension(url, ".jpg");
        tasks.add(new DownloadCenter.Task(url,
                DownloadNamingPolicy.generateCandidate(imageExt), cover, title,
                DownloadCenter.Kind.IMAGE, PlatformType.DOUYIN, imageExt, folder, cacheKey));
        if (aweme.isAlbum() && aweme.album != null) {
            String videoUrl = aweme.album.liveVideoPairAt(index, url);
            if (videoUrl != null && !videoUrl.equals(url)) {
                String liveExt = DownloadNamingPolicy.resolveExtension(videoUrl, ".mp4");
                tasks.add(new DownloadCenter.Task(videoUrl,
                        DownloadNamingPolicy.generateCandidate(liveExt), cover, title,
                        DownloadCenter.Kind.VIDEO, PlatformType.DOUYIN, liveExt, folder,
                        cacheKey));
            }
        }
    }

    private static void appendXhsPreview(List<DownloadCenter.Task> tasks, XhsWorkData data,
                                         String url, String cacheKey) {
        if (data == null) {
            return;
        }
        String folder = DownloadNamingPolicy.folderFor(PlatformType.XHS);
        String title = data.title == null || data.title.trim().isEmpty()
                ? (data.description == null ? "" : data.description.trim())
                : data.title.trim();
        String cover = data.coverUrl == null ? "" : data.coverUrl;
        String imageExt = DownloadNamingPolicy.resolveExtension(url, ".jpg");
        tasks.add(new DownloadCenter.Task(url,
                DownloadNamingPolicy.generateCandidate(imageExt), cover, title,
                DownloadCenter.Kind.IMAGE, PlatformType.XHS, imageExt, folder, cacheKey));
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null && "image".equals(item.mediaType) && url.equals(item.url)
                    && item.liveVideoUrl != null && !item.liveVideoUrl.trim().isEmpty()) {
                String liveExt = DownloadNamingPolicy.resolveExtension(item.liveVideoUrl, ".mp4");
                tasks.add(new DownloadCenter.Task(item.liveVideoUrl,
                        DownloadNamingPolicy.generateCandidate(liveExt), cover, title,
                        DownloadCenter.Kind.VIDEO, PlatformType.XHS, liveExt, folder,
                        cacheKey));
                break;
            }
        }
    }

    /** 快手：图片（单图/图集）与视频复用统一任务模型、统一下载目录与命名策略。 */
    private static void appendKuaishouSelected(List<DownloadCenter.Task> tasks,
                                               KuaishouWorkData data,
                                               boolean selectionMode,
                                               Set<Integer> selectedIndexes,
                                               String cacheKey) {
        if (data == null) {
            return;
        }
        String folder = DownloadNamingPolicy.folderFor(PlatformType.KUAISHOU);
        String title = data.caption == null || data.caption.trim().isEmpty()
                ? (data.title == null ? "" : data.title.trim()) : data.caption.trim();
        String cover = data.coverUrl == null ? "" : data.coverUrl;
        List<UnifiedMediaItem> imageItems = uniqueMedia(data, "image");
        if (!imageItems.isEmpty()) {
            List<Integer> indexes = new ArrayList<>();
            if (selectionMode) {
                if (selectedIndexes != null) {
                    indexes.addAll(selectedIndexes);
                }
            } else {
                for (int i = 0; i < imageItems.size(); i++) {
                    indexes.add(i);
                }
            }
            for (int index : indexes) {
                if (index < 0 || index >= imageItems.size()) {
                    continue;
                }
                String mediaUrl = imageItems.get(index).url;
                String imageExt = DownloadNamingPolicy.resolveExtension(mediaUrl, ".jpg");
                tasks.add(new DownloadCenter.Task(mediaUrl,
                        DownloadNamingPolicy.generateCandidate(imageExt),
                        cover, title, DownloadCenter.Kind.IMAGE, PlatformType.KUAISHOU,
                        imageExt, folder, cacheKey));
            }
            return;
        }
        List<UnifiedMediaItem> videoItems = uniqueMedia(data, "video");
        if (videoItems.isEmpty()) {
            return;
        }
        String videoUrl = videoItems.get(0).url;
        String videoExt = DownloadNamingPolicy.resolveExtension(videoUrl, ".mp4");
        tasks.add(new DownloadCenter.Task(videoUrl,
                DownloadNamingPolicy.generateCandidate(videoExt),
                cover, title, DownloadCenter.Kind.VIDEO, PlatformType.KUAISHOU,
                videoExt, folder, cacheKey));
    }

    private static void appendKuaishouPreview(List<DownloadCenter.Task> tasks,
                                              KuaishouWorkData data, String url,
                                              String cacheKey) {
        if (data == null) {
            return;
        }
        String folder = DownloadNamingPolicy.folderFor(PlatformType.KUAISHOU);
        String title = data.caption == null ? "" : data.caption.trim();
        String cover = data.coverUrl == null ? "" : data.coverUrl;
        String imageExt = DownloadNamingPolicy.resolveExtension(url, ".jpg");
        tasks.add(new DownloadCenter.Task(url,
                DownloadNamingPolicy.generateCandidate(imageExt), cover, title,
                DownloadCenter.Kind.IMAGE, PlatformType.KUAISHOU, imageExt, folder, cacheKey));
    }

    private static List<UnifiedMediaItem> uniqueMedia(KuaishouWorkData data, String mediaType) {
        List<UnifiedMediaItem> items = new ArrayList<>();
        if (data == null || data.mediaResources == null) {
            return items;
        }
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null && mediaType.equals(item.mediaType)
                    && item.url != null && !item.url.trim().isEmpty()
                    && !containsUrl(items, item.url)) {
                items.add(item);
            }
        }
        return items;
    }

    private static List<UnifiedMediaItem> uniqueImages(XhsWorkData data) {
        List<UnifiedMediaItem> imageItems = new ArrayList<>();
        if (data == null || data.mediaResources == null) {
            return imageItems;
        }
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null && "image".equals(item.mediaType)
                    && item.url != null && !item.url.trim().isEmpty()
                    && !containsUrl(imageItems, item.url)) {
                imageItems.add(item);
            }
        }
        return imageItems;
    }

    private static boolean containsUrl(List<UnifiedMediaItem> items, String url) {
        for (UnifiedMediaItem item : items) {
            if (item != null && url.equals(item.url)) {
                return true;
            }
        }
        return false;
    }
}
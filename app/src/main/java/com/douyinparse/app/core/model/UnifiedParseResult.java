package com.douyinparse.app.core.model;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.xhs.model.XhsWorkData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 统一解析结果模型。
 * 保留平台专属扩展对象（douyinAweme / xhsData）与 extras，避免统一化过程中丢失原始字段。
 */
public class UnifiedParseResult {

    public PlatformType platformType = PlatformType.UNKNOWN;
    public String originalUrl = "";
    public String resolvedUrl = "";
    public String title = "";
    public String description = "";
    public String author = "";
    public String authorAvatar = "";
    public String coverUrl = "";
    /** video / image / gallery / unknown（平台原始类型语义） */
    public String mediaType = "";
    public final List<String> tags = new ArrayList<>();
    public int collectedCount;
    public String detailJson = "";
    public final List<UnifiedMediaItem> images = new ArrayList<>();
    public final List<UnifiedMediaItem> videos = new ArrayList<>();
    public final List<String> imageQualities = new ArrayList<>();
    public final List<String> videoQualities = new ArrayList<>();
    public int imageCount;
    public int videoCount;
    public final Map<String, Object> extras = new HashMap<>();

    /** 抖音原始扩展信息：Quality / Album / Live 与原有资源数据不丢失。 */
    public Aweme douyinAweme;
    /** 小红书专属扩展信息（WorkDetail / MediaResource / tags / collectedCount / detailJson）。 */
    public XhsWorkData xhsData;
    /** 快手专属扩展信息（workId / author / 互动字段 / mediaResources / detailJson）。 */
    public KuaishouWorkData kuaishouData;

    public static UnifiedParseResult fromDouyin(String originalUrl, String resolvedUrl, Aweme aweme) {
        UnifiedParseResult result = new UnifiedParseResult();
        result.platformType = PlatformType.DOUYIN;
        result.originalUrl = originalUrl == null ? "" : originalUrl;
        result.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
        result.douyinAweme = aweme;
        if (aweme == null) {
            return result;
        }
        result.title = aweme.desc == null ? "" : aweme.desc;
        result.description = result.title;
        result.author = aweme.authorName == null ? "" : aweme.authorName;
        result.authorAvatar = aweme.authorAvatar == null ? "" : aweme.authorAvatar;
        result.coverUrl = aweme.coverUrl == null ? "" : aweme.coverUrl;
        result.mediaType = aweme.isAlbum() ? "image" : "video";

        result.extras.put("aweme", aweme);
        result.extras.put("awemeId", aweme.awemeId);
        result.extras.put("rawType", aweme.contentType);
        result.extras.put("qualities", aweme.qualities == null
                ? new ArrayList<Quality>() : new ArrayList<>(aweme.qualities));
        result.extras.put("album", aweme.album);
        result.extras.put("diggCount", aweme.diggCount);
        result.extras.put("commentCount", aweme.commentCount);
        result.extras.put("shareCount", aweme.shareCount);

        if (aweme.qualities != null) {
            for (int i = 0; i < aweme.qualities.size(); i++) {
                Quality quality = aweme.qualities.get(i);
                if (quality == null || quality.url == null || quality.url.isEmpty()) {
                    continue;
                }
                String ratio = quality.ratio == null ? "" : quality.ratio;
                result.videoQualities.add(ratio);
                UnifiedMediaItem item = new UnifiedMediaItem();
                item.url = quality.url;
                item.originalUrl = quality.url;
                item.thumbnailUrl = result.coverUrl;
                item.coverUrl = result.coverUrl;
                item.title = result.title;
                item.quality = ratio.toUpperCase(Locale.ROOT);
                item.bitRate = quality.bitRate;
                item.mediaType = "video";
                item.extension = DownloadNamingPolicy.resolveExtension(quality.url, ".mp4");
                item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
                item.index = i;
                item.extras.put("label", quality.label);
                item.extras.put("gearName", quality.gearName);
                result.videos.add(item);
            }
        }

        if (aweme.isAlbum() && aweme.album != null) {
            List<String> displayUrls = aweme.album.displayUrls();
            for (int i = 0; i < displayUrls.size(); i++) {
                String imageUrl = displayUrls.get(i);
                if (imageUrl == null || imageUrl.isEmpty()) {
                    continue;
                }
                UnifiedMediaItem item = new UnifiedMediaItem();
                item.url = imageUrl;
                item.originalUrl = imageUrl;
                item.thumbnailUrl = imageUrl;
                item.coverUrl = imageUrl;
                item.title = result.title;
                item.mediaType = "image";
                item.extension = DownloadNamingPolicy.resolveExtension(imageUrl, ".jpg");
                item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
                item.index = i;
                String liveVideoUrl = aweme.album.liveVideoPairAt(i, imageUrl);
                if (liveVideoUrl != null) {
                    item.liveVideoUrl = liveVideoUrl;
                    item.extras.put("liveImage", Boolean.TRUE);
                    UnifiedMediaItem live = new UnifiedMediaItem();
                    live.url = liveVideoUrl;
                    live.originalUrl = liveVideoUrl;
                    live.coverUrl = imageUrl;
                    live.thumbnailUrl = imageUrl;
                    live.title = result.title;
                    live.mediaType = "live_video";
                    live.extension = DownloadNamingPolicy.resolveExtension(liveVideoUrl, ".mp4");
                    live.mimeType = DownloadNamingPolicy.mimeForExtension(live.extension);
                    live.index = i;
                    live.extras.put("pairedImageUrl", imageUrl);
                    result.videos.add(live);
                }
                result.images.add(item);
                result.imageQualities.add("original");
            }
            result.extras.put("albumLive", aweme.album.live);
            result.extras.put("albumCount", aweme.album.count());
        }
        result.imageCount = result.images.size();
        result.videoCount = result.videos.size();
        result.extras.put("imageQualities", new ArrayList<>(result.imageQualities));
        result.extras.put("videoQualities", new ArrayList<>(result.videoQualities));
        return result;
    }

    public static UnifiedParseResult fromXhs(String originalUrl, String resolvedUrl,
                                              XhsWorkData data) {
        UnifiedParseResult result = new UnifiedParseResult();
        result.platformType = PlatformType.XHS;
        result.originalUrl = originalUrl == null ? "" : originalUrl;
        result.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
        result.xhsData = data;
        if (data == null) {
            return result;
        }
        result.title = data.title == null ? "" : data.title;
        result.description = data.description == null ? "" : data.description;
        result.author = data.authorName == null ? "" : data.authorName;
        result.authorAvatar = data.authorAvatar == null ? "" : data.authorAvatar;
        result.coverUrl = data.coverUrl == null ? "" : data.coverUrl;
        result.mediaType = data.mediaType == null ? "unknown" : data.mediaType;
        result.tags.addAll(data.tags);
        result.collectedCount = data.collectedCount;
        result.detailJson = data.detailJson == null ? "" : data.detailJson;
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item == null) {
                continue;
            }
            if ("image".equals(item.mediaType)) {
                result.images.add(item);
            } else if ("video".equals(item.mediaType) || "live_video".equals(item.mediaType)) {
                result.videos.add(item);
            }
        }
        result.imageCount = result.images.size();
        result.videoCount = result.videos.size();
        result.extras.put("xhsWorkId", data.workId == null ? "" : data.workId);
        result.extras.put("likedCount", data.likedCount);
        result.extras.put("commentCount", data.commentCount);
        result.extras.put("shareCount", data.shareCount);
        result.extras.put("detailJson", result.detailJson);
        result.extras.put("mediaResources", new ArrayList<>(data.mediaResources));
        return result;
    }

    public static UnifiedParseResult fromKuaishou(String originalUrl, String resolvedUrl,
                                                  KuaishouWorkData data) {
        UnifiedParseResult result = new UnifiedParseResult();
        result.platformType = PlatformType.KUAISHOU;
        result.originalUrl = originalUrl == null ? "" : originalUrl;
        result.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
        result.kuaishouData = data;
        if (data == null) {
            return result;
        }
        result.title = data.title == null ? "" : data.title;
        result.description = data.caption == null ? "" : data.caption;
        result.author = data.authorName == null ? "" : data.authorName;
        result.authorAvatar = data.authorAvatar == null ? "" : data.authorAvatar;
        result.coverUrl = data.coverUrl == null ? "" : data.coverUrl;
        result.mediaType = data.mediaType == null ? "unknown" : data.mediaType;
        result.detailJson = data.detailJson == null ? "" : data.detailJson;
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item == null) {
                continue;
            }
            if ("image".equals(item.mediaType)) {
                result.images.add(item);
            } else if ("video".equals(item.mediaType) || "live_video".equals(item.mediaType)) {
                result.videos.add(item);
            }
        }
        result.imageCount = result.images.size();
        result.videoCount = result.videos.size();
        // 快手第一阶段不提供经过验证的清晰度/原画/原图声明，质量列表保持为空。
        result.extras.put("kuaishouWorkId", data.workId == null ? "" : data.workId);
        result.extras.put("authorId", data.authorId == null ? "" : data.authorId);
        result.extras.put("publishTimestampMillis", data.publishTimestampMillis);
        result.extras.put("likeCount", data.likeCount);
        result.extras.put("viewCount", data.viewCount);
        result.extras.put("commentCount", data.commentCount);
        result.extras.put("shareCount", data.shareCount);
        result.extras.put("parserVariant", data.parserVariant == null ? "" : data.parserVariant);
        result.extras.put("mediaResources", new ArrayList<>(data.mediaResources));
        result.extras.put("singleImage", data.singleImage);
        result.extras.put("detailJson", result.detailJson);
        return result;
    }
}
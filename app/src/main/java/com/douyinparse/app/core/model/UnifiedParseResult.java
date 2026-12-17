package com.douyinparse.app.core.model;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;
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
    public String author = "";
    public String coverUrl = "";
    /** video / image / unknown（平台原始类型语义） */
    public String mediaType = "";
    public final List<UnifiedMediaItem> images = new ArrayList<>();
    public final List<UnifiedMediaItem> videos = new ArrayList<>();
    public final List<String> imageQualities = new ArrayList<>();
    public final List<String> videoQualities = new ArrayList<>();
    public int imageCount;
    public int videoCount;
    public final Map<String, Object> extras = new HashMap<>();

    /** 抖音原始扩展信息：Quality / Album / Live 与原有资源数据不丢失。 */
    public Aweme douyinAweme;
    /** 小红书数据结构占位；未获得迁移授权前不填充任何解析实现数据。 */
    public XhsWorkData xhsData;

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
        result.author = aweme.authorName == null ? "" : aweme.authorName;
        result.coverUrl = aweme.coverUrl == null ? "" : aweme.coverUrl;
        result.mediaType = aweme.isAlbum() ? "image" : "video";

        result.extras.put("aweme", aweme);
        result.extras.put("awemeId", aweme.awemeId);
        result.extras.put("rawType", aweme.contentType);
        result.extras.put("qualities", new ArrayList<>(aweme.qualities));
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
                    live.coverUrl = imageUrl;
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
}
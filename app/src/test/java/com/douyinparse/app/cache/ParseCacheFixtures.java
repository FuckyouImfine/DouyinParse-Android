package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.Album;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.model.XhsWorkData;

public final class ParseCacheFixtures {

    private ParseCacheFixtures() {
    }

    public static ParseCacheEntry douyinVideoEntry(String id, long fetchedAt) {
        Aweme aweme = new Aweme();
        aweme.awemeId = id;
        aweme.desc = "抖音视频标题";
        aweme.createTime = 1700000000L;
        aweme.authorName = "抖音作者";
        aweme.authorAvatar = "https://p3.douyinpic.com/avatar.jpeg";
        aweme.authorSecUid = "MS4wLjABAAAA";
        aweme.coverUrl = "https://p3.douyinpic.com/cover.jpeg";
        aweme.contentType = "video";
        aweme.durationMs = 15300L;
        aweme.diggCount = 100;
        aweme.commentCount = 20;
        aweme.shareCount = 3;
        aweme.qualities.add(new Quality("https://v26-web.douyinvod.com/1080.mp4",
                "1080p", 2400, "高清", "normal_1"));
        aweme.qualities.add(new Quality("https://v26-web.douyinvod.com/720.mp4",
                "720p", 1200, "标清", "normal_2"));
        String url = "https://www.douyin.com/video/" + id;
        UnifiedParseResult result = UnifiedParseResult.fromDouyin(url, url, aweme);
        return entry(PlatformType.DOUYIN, id, url, url, result, fetchedAt);
    }

    public static ParseCacheEntry douyinLiveAlbumEntry(String id, long fetchedAt, long expiresAt) {
        Aweme aweme = new Aweme();
        aweme.awemeId = id;
        aweme.desc = "Live 图集";
        aweme.authorName = "图集作者";
        aweme.coverUrl = "https://p3.douyinpic.com/album-cover.jpeg";
        aweme.contentType = "image";
        Album album = new Album();
        album.live = true;
        album.urls.add("https://v26-web.douyinvod.com/live-1.mp4?expires=" + (expiresAt / 1000L));
        album.urls.add("https://v26-web.douyinvod.com/live-2.mp4");
        album.coverUrls.add("https://p3.douyinpic.com/img-1.jpeg?x-expires=" + expiresAt);
        album.coverUrls.add("https://p3.douyinpic.com/img-2.jpeg");
        aweme.album = album;
        String url = "https://www.douyin.com/note/" + id;
        UnifiedParseResult result = UnifiedParseResult.fromDouyin(url, url, aweme);
        return entry(PlatformType.DOUYIN, id, url, url, result, fetchedAt);
    }

    public static ParseCacheEntry xhsEntry(String workId, long fetchedAt) {
        XhsWorkData data = new XhsWorkData();
        data.workId = workId;
        data.sourceUrl = "https://www.xiaohongshu.com/explore/" + workId;
        data.title = "小红书标题";
        data.description = "小红书正文";
        data.authorId = "user-1";
        data.authorName = "小红书作者";
        data.authorAvatar = "https://sns-avatar-qc.xhscdn.com/avatar.jpg";
        data.coverUrl = "https://sns-img-qc.xhscdn.com/cover.jpg?x-expires="
                + (fetchedAt + 3600000L);
        data.videoUrl = "https://sns-video-qc.xhscdn.com/video.mp4";
        data.mediaType = "gallery";
        data.workDetail = "{\"noteId\":\"" + workId + "\",\"type\":\"normal\"}";
        data.detailJson = "{\"raw\":true,\"workId\":\"" + workId + "\"}";
        data.tags.add("旅行");
        data.tags.add("美食");
        data.collectedCount = 12;
        data.likedCount = 34;
        data.commentCount = 5;
        data.shareCount = 2;

        UnifiedMediaItem image = new UnifiedMediaItem();
        image.url = "https://sns-img-qc.xhscdn.com/img-1.jpg";
        image.originalUrl = "https://sns-img-qc.xhscdn.com/img-1-original.jpg";
        image.thumbnailUrl = "https://sns-img-qc.xhscdn.com/img-1-thumb.jpg";
        image.coverUrl = image.thumbnailUrl;
        image.title = data.title;
        image.mediaType = "image";
        image.extension = ".jpg";
        image.mimeType = "image/jpeg";
        image.liveVideoUrl = "https://sns-video-qc.xhscdn.com/live-1.mp4";
        image.index = 0;
        image.extras.put("liveImage", Boolean.TRUE);
        image.extras.put("pairedImageUrl", image.url);
        data.mediaResources.add(image);

        UnifiedMediaItem video = new UnifiedMediaItem();
        video.url = data.videoUrl;
        video.originalUrl = data.videoUrl;
        video.mediaType = "video";
        video.extension = ".mp4";
        video.mimeType = "video/mp4";
        video.quality = "HD";
        video.bitRate = 1800;
        video.index = 1;
        video.extras.put("durationMs", 12000);
        data.mediaResources.add(video);

        String url = data.sourceUrl;
        UnifiedParseResult result = UnifiedParseResult.fromXhs(url, url, data);
        return entry(PlatformType.XHS, workId, url, url, result, fetchedAt);
    }

    public static ParseCacheEntry entry(PlatformType platform, String workId, String originalUrl,
                                        String resolvedUrl, UnifiedParseResult result,
                                        long fetchedAt) {
        ParseCacheEntry entry = new ParseCacheEntry();
        entry.platform = platform;
        entry.workId = workId;
        entry.cacheKey = ParseLinkIdentity.keyFor(platform, workId);
        entry.originalUrl = originalUrl;
        entry.normalizedUrl = originalUrl;
        entry.resolvedUrl = resolvedUrl;
        entry.fetchedAt = fetchedAt;
        entry.expiresAt = fetchedAt + ParseCachePolicy.CACHE_TTL_MS;
        entry.lastAccessAt = fetchedAt;
        entry.result = result;
        return entry;
    }
}
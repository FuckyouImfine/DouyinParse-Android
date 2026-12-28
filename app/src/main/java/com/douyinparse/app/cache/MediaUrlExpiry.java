package com.douyinparse.app.cache;

import com.douyinparse.app.core.Album;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.xhs.model.XhsWorkData;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.HttpUrl;

/**
 * 媒体 URL 生命周期判断：优先读取 URL 自身携带的明确过期参数，取全部媒体地址中最早的过期时间；
 * 无显式参数时由策略层给出 24 小时软提示，不自动刷新解析。
 */
public final class MediaUrlExpiry {

    private static final Set<String> EXPIRES_PARAMS = new HashSet<>(Arrays.asList(
            "expires", "x-expires", "x-amz-expires", "x-oss-expires", "x-tos-expires"));
    private static final long MIN_EPOCH_MS = 946684800000L; // 2000-01-01
    private static final long MAX_EPOCH_MS = 4102444800000L; // 2100-01-01

    private MediaUrlExpiry() {
    }

    public static long earliestExpiry(UnifiedParseResult result) {
        if (result == null) {
            return 0L;
        }
        long earliest = 0L;
        earliest = scan(earliest, result.coverUrl);
        for (UnifiedMediaItem item : result.images) {
            earliest = scanItem(earliest, item);
        }
        for (UnifiedMediaItem item : result.videos) {
            earliest = scanItem(earliest, item);
        }
        Aweme aweme = result.douyinAweme;
        if (aweme != null) {
            earliest = scan(earliest, aweme.coverUrl);
            if (aweme.qualities != null) {
                for (Quality quality : aweme.qualities) {
                    if (quality != null) {
                        earliest = scan(earliest, quality.url);
                    }
                }
            }
            Album album = aweme.album;
            if (album != null) {
                earliest = scanAll(earliest, album.urls);
                earliest = scanAll(earliest, album.coverUrls);
            }
        }
        XhsWorkData xhs = result.xhsData;
        if (xhs != null) {
            earliest = scan(earliest, xhs.coverUrl);
            earliest = scan(earliest, xhs.videoUrl);
            for (UnifiedMediaItem item : xhs.mediaResources) {
                earliest = scanItem(earliest, item);
            }
        }
        return earliest;
    }

    private static long scanItem(long earliest, UnifiedMediaItem item) {
        if (item == null) {
            return earliest;
        }
        earliest = scan(earliest, item.url);
        earliest = scan(earliest, item.originalUrl);
        earliest = scan(earliest, item.liveVideoUrl);
        return earliest;
    }

    private static long scanAll(long earliest, List<String> urls) {
        if (urls == null) {
            return earliest;
        }
        for (String url : urls) {
            earliest = scan(earliest, url);
        }
        return earliest;
    }

    /** 返回 URL 中显式过期时间（毫秒），未携带或非法时返回 0。 */
    public static long explicitExpiry(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return 0L;
        }
        HttpUrl parsed = HttpUrl.parse(rawUrl.trim());
        if (parsed == null) {
            return 0L;
        }
        long best = 0L;
        for (String name : parsed.queryParameterNames()) {
            if (!EXPIRES_PARAMS.contains(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String value = parsed.queryParameter(name);
            long normalized = normalizeEpoch(value);
            if (normalized > 0 && (best == 0L || normalized < best)) {
                best = normalized;
            }
        }
        return best;
    }

    private static long scan(long current, String url) {
        long explicit = explicitExpiry(url);
        if (explicit <= 0) {
            return current;
        }
        return current <= 0 ? explicit : Math.min(current, explicit);
    }

    private static long normalizeEpoch(String raw) {
        if (raw == null) {
            return 0L;
        }
        String value = raw.trim();
        if (!value.matches("^\\d{9,14}$")) {
            return 0L;
        }
        long number;
        try {
            number = Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
        long millis;
        if (number >= 100000000000L) {
            millis = number;
        } else {
            millis = number * 1000L;
        }
        if (millis < MIN_EPOCH_MS || millis > MAX_EPOCH_MS) {
            return 0L;
        }
        return millis;
    }
}
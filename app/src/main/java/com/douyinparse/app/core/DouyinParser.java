package com.douyinparse.app.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 抖音作品字段解析（移植自 douyin_video_parser.py 的 extract_* 系列方法）。
 */
public final class DouyinParser {

    private static final Pattern RATIO_PATTERN = Pattern.compile("(\\d+p)");
    private static final String[] ANIMATED_FIELDS = {
            "animated_url_list", "animated_url", "gif_url_list", "gif_url",
            "live_url_list", "live_url", "motion_url_list", "motion_url"
    };
    private static final String[] LIVE_URL_HINTS = {".gif", "animated", "motion"};

    private DouyinParser() {
    }

    public static Aweme parse(JSONObject aweme) {
        Aweme result = new Aweme();
        if (aweme == null) {
            return result;
        }
        result.awemeId = aweme.optString("aweme_id", "");
        result.desc = aweme.optString("desc", "");
        result.createTime = aweme.optLong("create_time", 0);

        JSONObject author = aweme.optJSONObject("author");
        if (author != null) {
            result.authorName = author.optString("nickname", "");
            result.authorSecUid = author.optString("sec_uid", "");
            result.authorAvatar = avatarOf(author);
        }

        JSONObject video = aweme.optJSONObject("video");
        if (video != null) {
            result.durationMs = video.optLong("duration", 0);
            JSONObject cover = video.optJSONObject("cover");
            if (cover != null) {
                result.coverUrl = first(cover.optJSONArray("url_list"));
            }
        }

        JSONObject stats = aweme.optJSONObject("statistics");
        if (stats != null) {
            result.diggCount = stats.optInt("digg_count", 0);
            result.commentCount = stats.optInt("comment_count", 0);
            result.shareCount = stats.optInt("share_count", 0);
        }

        result.contentType = contentType(aweme);
        if (result.isAlbum()) {
            result.album = extractAlbum(aweme);
            if (result.coverUrl == null && result.album != null && !result.album.urls.isEmpty()) {
                result.coverUrl = result.album.urls.get(0);
            }
        } else {
            result.qualities.addAll(extractQualities(aweme));
            if (result.coverUrl == null && !result.qualities.isEmpty()) {
                result.coverUrl = null;
            }
        }
        return result;
    }

    /** 视频 0/4，图集 2/68，其余看 images 字段。 */
    public static String contentType(JSONObject aweme) {
        int awemeType = aweme.optInt("aweme_type", 0);
        if (awemeType == 0 || awemeType == 4) {
            return "video";
        }
        if (awemeType == 2 || awemeType == 68) {
            return "image";
        }
        JSONArray images = aweme.optJSONArray("images");
        if (images != null && images.length() > 0) {
            return "image";
        }
        return "video";
    }

    public static List<Quality> extractQualities(JSONObject aweme) {
        List<Quality> qualities = new ArrayList<>();
        JSONObject video = aweme.optJSONObject("video");
        if (video == null) {
            return qualities;
        }
        JSONObject playAddr = video.optJSONObject("play_addr");
        JSONArray bitRateList = video.optJSONArray("bit_rate");
        JSONArray urlList = playAddr == null ? null : playAddr.optJSONArray("url_list");
        String uri = playAddr == null ? null : playAddr.optString("uri", null);

        // 1. bit_rate 列表最完整
        if (bitRateList != null && bitRateList.length() > 0) {
            for (int i = 0; i < bitRateList.length(); i++) {
                JSONObject info = bitRateList.optJSONObject(i);
                if (info == null) {
                    continue;
                }
                JSONObject brPlayAddr = info.optJSONObject("play_addr");
                JSONArray brUrls = brPlayAddr == null ? null : brPlayAddr.optJSONArray("url_list");
                String url = first(brUrls);
                if (url == null) {
                    continue;
                }
                int bitRate = info.optInt("bit_rate", 0);
                String gearName = info.optString("gear_name", "");
                String ratio = ratioOf(info);
                String label = bitRate > 0 ? ratio + " (" + (bitRate / 1000) + "Kbps)" : ratio;
                qualities.add(new Quality(noWatermark(url), ratio, bitRate, label, gearName));
            }
        }

        // 2. play_addr.url_list 兜底
        if (qualities.isEmpty()) {
            String url = first(urlList);
            if (url != null) {
                String ratio = "1080p";
                Matcher matcher = Pattern.compile("ratio=(\\d+p)").matcher(url.toLowerCase(Locale.ROOT));
                if (matcher.find()) {
                    ratio = matcher.group(1);
                }
                qualities.add(new Quality(noWatermark(url), ratio, 0, ratio, ""));
            }
        }

        // 3. 仅剩 uri 时按常见清晰度拼接
        if (qualities.isEmpty() && uri != null && !uri.isEmpty()) {
            for (String ratio : new String[]{"1080p", "720p", "540p", "480p", "360p"}) {
                String url = "https://aweme.snssdk.com/aweme/v1/play/?video_id=" + uri
                        + "&ratio=" + ratio + "&line=0";
                qualities.add(new Quality(url, ratio, 0, ratio, ""));
            }
        }

        // 先按 URL 去重，再按清晰度优先、码率其次排序
        Map<String, Quality> unique = new LinkedHashMap<>();
        for (Quality q : qualities) {
            if (!unique.containsKey(q.url)) {
                unique.put(q.url, q);
            }
        }
        List<Quality> list = new ArrayList<>(unique.values());
        list.sort((left, right) -> {
            int byRatio = Integer.compare(ratioOrder(right.ratio), ratioOrder(left.ratio));
            if (byRatio != 0) {
                return byRatio;
            }
            return Integer.compare(right.bitRate, left.bitRate);
        });

        // 同一清晰度只保留码率最高的一条，避免出现一排无法辨认的重复选项
        Set<String> seenRatio = new LinkedHashSet<>();
        List<Quality> distinct = new ArrayList<>();
        for (Quality q : list) {
            String key = q.ratio == null || q.ratio.isEmpty()
                    ? q.url : q.ratio.toLowerCase(Locale.ROOT);
            if (seenRatio.add(key)) {
                distinct.add(q);
            }
        }
        return distinct;
    }

    public static Album extractAlbum(JSONObject aweme) {
        JSONArray images = aweme.optJSONArray("images");
        if (images == null || images.length() == 0) {
            return null;
        }
        Set<String> liveUrls = new LinkedHashSet<>();
        Set<String> staticUrls = new LinkedHashSet<>();
        Set<String> watermarkUrls = new LinkedHashSet<>();
        Map<String, String> liveCoverByVideoPath = new LinkedHashMap<>();

        for (int i = 0; i < images.length(); i++) {
            JSONObject img = images.optJSONObject(i);
            if (img == null) {
                continue;
            }
            JSONObject imgVideo = img.optJSONObject("video");
            boolean hasVideo = imgVideo != null;
            boolean animated = img.optInt("live_photo_type", 0) == 1
                    || img.optInt("clip_type", 0) == 5
                    || hasVideo
                    || truthy(img, "is_animated")
                    || truthy(img, "animated")
                    || "animated".equalsIgnoreCase(img.optString("image_type"))
                    || "animated".equalsIgnoreCase(img.optString("type"))
                    || "gif".equalsIgnoreCase(img.optString("format"))
                    || "live".equalsIgnoreCase(img.optString("image_type"));

            // Live 图优先取视频地址，同时按当前图片索引保留静态封面。
            if (hasVideo && animated) {
                String coverUrl = first(img.optJSONArray("url_list"));
                String playUrl = null;
                JSONObject play = imgVideo.optJSONObject("play_addr");
                if (play != null) {
                    playUrl = first(play.optJSONArray("url_list"));
                }
                if (playUrl == null) {
                    JSONObject download = imgVideo.optJSONObject("download_addr");
                    if (download != null) {
                        playUrl = first(download.optJSONArray("url_list"));
                    }
                }
                if (playUrl != null) {
                    String videoUrl = cleanWatermark(playUrl);
                    liveUrls.add(videoUrl);
                    liveCoverByVideoPath.put(urlPathKey(videoUrl),
                            coverUrl != null ? coverUrl : videoUrl);
                    continue;
                }
            }

            for (String field : ANIMATED_FIELDS) {
                Object value = img.opt(field);
                if (value instanceof String) {
                    addIfNotEmpty(liveUrls, (String) value);
                } else if (value instanceof JSONArray) {
                    JSONArray array = (JSONArray) value;
                    for (int k = 0; k < array.length(); k++) {
                        addIfNotEmpty(liveUrls, array.optString(k, ""));
                    }
                }
            }

            if (!(hasVideo && animated)) {
                String url = first(img.optJSONArray("url_list"));
                if (url != null) {
                    if (isLiveIndicator(url, animated)) {
                        liveUrls.add(url);
                    } else {
                        staticUrls.add(url);
                    }
                }
                String downloadUrl = first(img.optJSONArray("download_url_list"));
                if (downloadUrl != null) {
                    watermarkUrls.add(downloadUrl);
                }
                String rawUrl = img.optString("url", "");
                if (!rawUrl.isEmpty()) {
                    if (isLiveIndicator(rawUrl, animated)) {
                        liveUrls.add(rawUrl);
                    } else if (!watermarkUrls.contains(rawUrl)) {
                        staticUrls.add(rawUrl);
                    }
                }
                String originUrl = img.optString("origin_url", "");
                if (!originUrl.isEmpty()) {
                    if (isLiveIndicator(originUrl, animated)) {
                        liveUrls.add(originUrl);
                    } else if (!watermarkUrls.contains(originUrl)) {
                        staticUrls.add(originUrl);
                    }
                }
            }
        }

        List<String> finalUrls;
        Album album = new Album();
        if (!liveUrls.isEmpty()) {
            finalUrls = new ArrayList<>(liveUrls);
            album.live = true;
        } else if (!staticUrls.isEmpty()) {
            finalUrls = new ArrayList<>(staticUrls);
        } else if (!watermarkUrls.isEmpty()) {
            finalUrls = new ArrayList<>(watermarkUrls);
        } else {
            return null;
        }

        Set<String> seenPaths = new LinkedHashSet<>();
        for (String url : finalUrls) {
            String path = urlPathKey(url);
            if (seenPaths.add(path)) {
                album.urls.add(url);
                if (album.live) {
                    String cover = liveCoverByVideoPath.get(path);
                    album.coverUrls.add(cover != null ? cover : url);
                }
            }
        }
        return album.urls.isEmpty() ? null : album;
    }

    // ---- 工具方法 ----

    private static String ratioOf(JSONObject info) {
        Object qualityType = info.opt("quality_type");
        String ratio = "";
        if (qualityType instanceof JSONObject) {
            ratio = ((JSONObject) qualityType).optString("name", "");
        } else if (qualityType != null) {
            Matcher matcher = RATIO_PATTERN.matcher(String.valueOf(qualityType).toLowerCase(Locale.ROOT));
            if (matcher.find()) {
                ratio = matcher.group(1);
            }
        }
        if (ratio.isEmpty()) {
            Matcher matcher = RATIO_PATTERN.matcher(info.optString("gear_name", "").toLowerCase(Locale.ROOT));
            if (matcher.find()) {
                ratio = matcher.group(1);
            }
        }
        if (ratio.isEmpty()) {
            int bitRate = info.optInt("bit_rate", 0);
            if (bitRate >= 2000000) {
                ratio = "1080p";
            } else if (bitRate >= 1000000) {
                ratio = "720p";
            } else if (bitRate >= 500000) {
                ratio = "540p";
            } else {
                ratio = "480p";
            }
        }
        return ratio;
    }

    private static String avatarOf(JSONObject author) {
        for (String key : new String[]{"avatar_thumb", "avatar_medium", "avatar_larger", "avatar_168x168"}) {
            JSONObject avatar = author.optJSONObject(key);
            if (avatar != null) {
                String url = first(avatar.optJSONArray("url_list"));
                if (url != null) {
                    return url;
                }
            }
        }
        return "";
    }

    private static boolean isLiveIndicator(String url, boolean animated) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (animated) {
            return true;
        }
        for (String hint : LIVE_URL_HINTS) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return lower.contains("format=gif") || lower.contains("animated=1")
                || lower.contains("motion=1") || lower.contains("type=animated")
                || lower.contains("is_animated=1") || lower.contains("live_photo");
    }

    private static String noWatermark(String url) {
        return url.replace("playwm", "play");
    }

    private static String urlPathKey(String url) {
        int query = url == null ? -1 : url.indexOf('?');
        return query >= 0 ? url.substring(0, query) : url;
    }

    private static String cleanWatermark(String url) {
        String cleaned = url;
        int index = cleaned.indexOf("&watermark=");
        if (index >= 0) {
            cleaned = cleaned.substring(0, index);
        }
        index = cleaned.indexOf("&logo_name=");
        if (index >= 0) {
            cleaned = cleaned.substring(0, index);
        }
        return cleaned;
    }

    static String first(JSONArray array) {
        if (array == null) {
            return null;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (!value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private static void addIfNotEmpty(Set<String> target, String value) {
        if (value != null && !value.isEmpty()) {
            target.add(value);
        }
    }

    private static boolean truthy(JSONObject object, String key) {
        Object value = object.opt(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue() == 1;
        }
        if (value instanceof String) {
            String text = (String) value;
            return "1".equals(text) || "true".equalsIgnoreCase(text);
        }
        return false;
    }

    private static int ratioOrder(String ratio) {
        switch (ratio) {
            case "1080p":
                return 5;
            case "720p":
                return 4;
            case "540p":
                return 3;
            case "480p":
                return 2;
            case "360p":
                return 1;
            default:
                return 0;
        }
    }
}
package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.Album;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.xhs.model.XhsWorkData;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * 缓存 payload 编解码：完整保留平台原始数据结构。
 * 抖音保存 Aweme / Quality / Album（含 Live 配对关系），小红书保存 XhsWorkData /
 * MediaResource / tags / workDetail / detailJson。
 */
public final class ParseCacheCodec {

    public static final String CODEC_VERSION = "parse-cache-codec-2";
    public static final String LEGACY_CODEC_VERSION = "parse-cache-codec-1";

    private ParseCacheCodec() {
    }

    public static String encode(ParseCacheEntry entry) {
        if (entry == null) {
            throw new IllegalArgumentException("entry == null");
        }
        try {
            JSONObject root = new JSONObject();
            root.put("codecVersion", CODEC_VERSION);
            root.put("schemaVersion", entry.schemaVersion);
            root.put("dataVersion", entry.dataVersion);
            put(root, "cacheKey", entry.cacheKey);
            put(root, "platform", entry.platform == null ? "" : entry.platform.id);
            put(root, "workId", entry.workId);
            put(root, "originalUrl", entry.originalUrl);
            put(root, "normalizedUrl", entry.normalizedUrl);
            put(root, "resolvedUrl", entry.resolvedUrl);
            put(root, "resolvedHost", entry.resolvedHost);
            root.put("redirectCount", entry.redirectCount);
            root.put("fetchedAt", entry.fetchedAt);
            root.put("expiresAt", entry.expiresAt);
            root.put("mediaUrlExpiresAt", entry.mediaUrlExpiresAt);
            put(root, "status", entry.status);
            root.put("lastAccessAt", entry.lastAccessAt);
            put(root, "lastErrorCode", entry.lastErrorCode);
            put(root, "lastErrorMessage", entry.lastErrorMessage);
            root.put("mediaUrlsStale", entry.mediaUrlsStale);
            JSONArray stale = new JSONArray();
            for (String url : entry.staleMediaUrls) {
                stale.put(url);
            }
            root.put("staleMediaUrls", stale);
            root.put("result", encodeResult(entry.result));
            return root.toString();
        } catch (JSONException e) {
            throw new IllegalStateException("缓存序列化失败", e);
        }
    }

    public static ParseCacheEntry decode(String payload) {
        if (payload == null || payload.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(payload);
            String codecVersion = root.optString("codecVersion", "");
            if (!CODEC_VERSION.equals(codecVersion)
                    && !LEGACY_CODEC_VERSION.equals(codecVersion)) {
                return null;
            }
            ParseCacheEntry entry = new ParseCacheEntry();
            entry.schemaVersion = root.optInt("schemaVersion", 0);
            entry.dataVersion = root.optInt("dataVersion", 0);
            entry.cacheKey = textOrEmpty(root, "cacheKey");
            entry.platform = PlatformType.fromId(textOrEmpty(root, "platform"));
            entry.workId = textOrEmpty(root, "workId");
            entry.originalUrl = textOrEmpty(root, "originalUrl");
            entry.normalizedUrl = textOrEmpty(root, "normalizedUrl");
            entry.resolvedUrl = textOrEmpty(root, "resolvedUrl");
            entry.resolvedHost = textOrEmpty(root, "resolvedHost");
            entry.redirectCount = root.optInt("redirectCount", 0);
            entry.fetchedAt = root.optLong("fetchedAt", 0L);
            entry.expiresAt = root.optLong("expiresAt", 0L);
            entry.mediaUrlExpiresAt = root.optLong("mediaUrlExpiresAt", 0L);
            entry.status = textOrEmpty(root, "status");
            entry.lastAccessAt = root.optLong("lastAccessAt", 0L);
            entry.lastErrorCode = textOrEmpty(root, "lastErrorCode");
            entry.lastErrorMessage = textOrEmpty(root, "lastErrorMessage");
            entry.mediaUrlsStale = root.optBoolean("mediaUrlsStale", false);
            JSONArray stale = root.optJSONArray("staleMediaUrls");
            if (stale != null) {
                for (int i = 0; i < stale.length(); i++) {
                    String url = stale.optString(i, "");
                    if (!url.isEmpty()) {
                        entry.staleMediaUrls.add(url);
                    }
                }
            }
            JSONObject resultObj = root.optJSONObject("result");
            if (resultObj == null) {
                return null;
            }
            entry.result = decodeResult(entry.platform, entry.originalUrl, entry.resolvedUrl, resultObj);
            return entry;
        } catch (JSONException e) {
            return null;
        }
    }

    private static JSONObject encodeResult(UnifiedParseResult result) throws JSONException {
        JSONObject out = new JSONObject();
        if (result == null) {
            out.put("platformType", "");
            return out;
        }
        put(out, "platformType", result.platformType == null ? "" : result.platformType.id);
        put(out, "originalUrl", result.originalUrl);
        put(out, "resolvedUrl", result.resolvedUrl);
        if (result.platformType == PlatformType.DOUYIN) {
            if (result.douyinAweme != null) {
                out.put("douyinAweme", encodeAweme(result.douyinAweme));
            }
        } else if (result.platformType == PlatformType.XHS) {
            if (result.xhsData != null) {
                out.put("xhsData", encodeXhs(result.xhsData));
            }
        } else if (result.platformType == PlatformType.KUAISHOU) {
            if (result.kuaishouData != null) {
                out.put("kuaishouData", encodeKuaishou(result.kuaishouData));
            }
        }
        return out;
    }

    private static UnifiedParseResult decodeResult(PlatformType platform, String originalUrl,
                                                   String resolvedUrl, JSONObject obj) throws JSONException {
        if (platform == PlatformType.DOUYIN) {
            JSONObject awemeObj = obj.optJSONObject("douyinAweme");
            if (awemeObj == null) {
                return null;
            }
            return UnifiedParseResult.fromDouyin(originalUrl, resolvedUrl, decodeAweme(awemeObj));
        }
        if (platform == PlatformType.XHS) {
            JSONObject xhsObj = obj.optJSONObject("xhsData");
            if (xhsObj == null) {
                return null;
            }
            return UnifiedParseResult.fromXhs(originalUrl, resolvedUrl, decodeXhs(xhsObj));
        }
        if (platform == PlatformType.KUAISHOU) {
            JSONObject kuaishouObj = obj.optJSONObject("kuaishouData");
            if (kuaishouObj == null) {
                return null;
            }
            return UnifiedParseResult.fromKuaishou(originalUrl, resolvedUrl,
                    decodeKuaishou(kuaishouObj));
        }
        return null;
    }

    private static JSONObject encodeAweme(Aweme aweme) throws JSONException {
        JSONObject o = new JSONObject();
        put(o, "awemeId", aweme.awemeId);
        put(o, "desc", aweme.desc);
        o.put("createTime", aweme.createTime);
        put(o, "authorName", aweme.authorName);
        put(o, "authorAvatar", aweme.authorAvatar);
        put(o, "authorSecUid", aweme.authorSecUid);
        put(o, "coverUrl", aweme.coverUrl);
        put(o, "contentType", aweme.contentType);
        o.put("durationMs", aweme.durationMs);
        o.put("diggCount", aweme.diggCount);
        o.put("commentCount", aweme.commentCount);
        o.put("shareCount", aweme.shareCount);
        JSONArray qualities = new JSONArray();
        for (Quality quality : aweme.qualities) {
            if (quality == null) {
                continue;
            }
            JSONObject q = new JSONObject();
            put(q, "url", quality.url);
            put(q, "ratio", quality.ratio);
            q.put("bitRate", quality.bitRate);
            put(q, "label", quality.label);
            put(q, "gearName", quality.gearName);
            qualities.put(q);
        }
        o.put("qualities", qualities);
        if (aweme.album != null) {
            JSONObject album = new JSONObject();
            album.put("urls", encodeStringArray(aweme.album.urls));
            album.put("coverUrls", encodeStringArray(aweme.album.coverUrls));
            album.put("live", aweme.album.live);
            o.put("album", album);
        } else {
            o.put("album", JSONObject.NULL);
        }
        return o;
    }

    private static Aweme decodeAweme(JSONObject o) throws JSONException {
        Aweme aweme = new Aweme();
        aweme.awemeId = textOrEmpty(o, "awemeId");
        aweme.desc = textOrEmpty(o, "desc");
        aweme.createTime = o.optLong("createTime", 0L);
        aweme.authorName = textOrEmpty(o, "authorName");
        aweme.authorAvatar = textOrEmpty(o, "authorAvatar");
        aweme.authorSecUid = textOrEmpty(o, "authorSecUid");
        aweme.coverUrl = text(o, "coverUrl");
        aweme.contentType = textOrEmpty(o, "contentType");
        aweme.durationMs = o.optLong("durationMs", 0L);
        aweme.diggCount = o.optInt("diggCount", 0);
        aweme.commentCount = o.optInt("commentCount", 0);
        aweme.shareCount = o.optInt("shareCount", 0);
        JSONArray qualities = o.optJSONArray("qualities");
        if (qualities != null) {
            for (int i = 0; i < qualities.length(); i++) {
                JSONObject q = qualities.optJSONObject(i);
                if (q == null) {
                    continue;
                }
                aweme.qualities.add(new Quality(
                        text(q, "url"),
                        text(q, "ratio"),
                        q.optInt("bitRate", 0),
                        text(q, "label"),
                        text(q, "gearName")));
            }
        }
        JSONObject albumObj = o.optJSONObject("album");
        if (albumObj != null) {
            Album album = new Album();
            album.urls.addAll(decodeStringArray(albumObj.optJSONArray("urls")));
            album.coverUrls.addAll(decodeStringArray(albumObj.optJSONArray("coverUrls")));
            album.live = albumObj.optBoolean("live", false);
            aweme.album = album;
        }
        return aweme;
    }

    private static JSONObject encodeXhs(XhsWorkData data) throws JSONException {
        JSONObject o = new JSONObject();
        put(o, "workId", data.workId);
        put(o, "sourceUrl", data.sourceUrl);
        put(o, "title", data.title);
        put(o, "description", data.description);
        put(o, "authorId", data.authorId);
        put(o, "authorName", data.authorName);
        put(o, "authorAvatar", data.authorAvatar);
        put(o, "coverUrl", data.coverUrl);
        put(o, "videoUrl", data.videoUrl);
        put(o, "mediaType", data.mediaType);
        if (data.workDetail == null) {
            put(o, "workDetailType", "null");
            put(o, "workDetailText", "");
        } else if (data.workDetail instanceof JSONObject) {
            put(o, "workDetailType", "object");
            put(o, "workDetailText", ((JSONObject) data.workDetail).toString());
        } else if (data.workDetail instanceof JSONArray) {
            put(o, "workDetailType", "array");
            put(o, "workDetailText", ((JSONArray) data.workDetail).toString());
        } else {
            put(o, "workDetailType", "string");
            put(o, "workDetailText", String.valueOf(data.workDetail));
        }
        JSONArray resources = new JSONArray();
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null) {
                resources.put(encodeMediaItem(item));
            }
        }
        o.put("mediaResources", resources);
        o.put("tags", encodeStringArray(data.tags));
        o.put("collectedCount", data.collectedCount);
        o.put("likedCount", data.likedCount);
        o.put("commentCount", data.commentCount);
        o.put("shareCount", data.shareCount);
        put(o, "detailJson", data.detailJson);
        return o;
    }

    private static XhsWorkData decodeXhs(JSONObject o) throws JSONException {
        XhsWorkData data = new XhsWorkData();
        data.workId = textOrEmpty(o, "workId");
        data.sourceUrl = textOrEmpty(o, "sourceUrl");
        data.title = textOrEmpty(o, "title");
        data.description = textOrEmpty(o, "description");
        data.authorId = textOrEmpty(o, "authorId");
        data.authorName = textOrEmpty(o, "authorName");
        data.authorAvatar = textOrEmpty(o, "authorAvatar");
        data.coverUrl = textOrEmpty(o, "coverUrl");
        data.videoUrl = textOrEmpty(o, "videoUrl");
        data.mediaType = textOrEmpty(o, "mediaType");
        String workType = o.optString("workDetailType", "string");
        String workText = textOrEmpty(o, "workDetailText");
        if ("null".equals(workType)) {
            data.workDetail = null;
        } else if ("object".equals(workType)) {
            try {
                data.workDetail = new JSONObject(workText);
            } catch (JSONException e) {
                data.workDetail = workText;
            }
        } else if ("array".equals(workType)) {
            try {
                data.workDetail = new JSONArray(workText);
            } catch (JSONException e) {
                data.workDetail = workText;
            }
        } else {
            data.workDetail = workText;
        }
        JSONArray resources = o.optJSONArray("mediaResources");
        if (resources != null) {
            for (int i = 0; i < resources.length(); i++) {
                JSONObject item = resources.optJSONObject(i);
                if (item != null) {
                    data.mediaResources.add(decodeMediaItem(item));
                }
            }
        }
        data.tags.addAll(decodeStringArray(o.optJSONArray("tags")));
        data.collectedCount = o.optInt("collectedCount", 0);
        data.likedCount = o.optInt("likedCount", 0);
        data.commentCount = o.optInt("commentCount", 0);
        data.shareCount = o.optInt("shareCount", 0);
        data.detailJson = textOrEmpty(o, "detailJson");
        return data;
    }

    private static JSONObject encodeKuaishou(KuaishouWorkData data) throws JSONException {
        JSONObject o = new JSONObject();
        put(o, "workId", data.workId);
        put(o, "sourceUrl", data.sourceUrl);
        put(o, "resolvedUrl", data.resolvedUrl);
        put(o, "canonicalUrl", data.canonicalUrl);
        put(o, "authorId", data.authorId);
        put(o, "authorName", data.authorName);
        put(o, "authorAvatar", data.authorAvatar);
        put(o, "title", data.title);
        put(o, "caption", data.caption);
        put(o, "coverUrl", data.coverUrl);
        put(o, "mediaType", data.mediaType);
        o.put("singleImage", data.singleImage);
        o.put("publishTimestampMillis", data.publishTimestampMillis);
        o.put("likeCount", data.likeCount);
        o.put("viewCount", data.viewCount);
        o.put("commentCount", data.commentCount);
        o.put("shareCount", data.shareCount);
        o.put("durationMs", data.durationMs);
        put(o, "parserVariant", data.parserVariant);
        put(o, "rawPhotoType", data.rawPhotoType);
        put(o, "detailJson", data.detailJson);
        JSONArray resources = new JSONArray();
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null) {
                resources.put(encodeMediaItem(item));
            }
        }
        o.put("mediaResources", resources);
        return o;
    }

    private static KuaishouWorkData decodeKuaishou(JSONObject o) throws JSONException {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = textOrEmpty(o, "workId");
        data.sourceUrl = textOrEmpty(o, "sourceUrl");
        data.resolvedUrl = textOrEmpty(o, "resolvedUrl");
        data.canonicalUrl = textOrEmpty(o, "canonicalUrl");
        data.authorId = textOrEmpty(o, "authorId");
        data.authorName = textOrEmpty(o, "authorName");
        data.authorAvatar = textOrEmpty(o, "authorAvatar");
        data.title = textOrEmpty(o, "title");
        data.caption = textOrEmpty(o, "caption");
        data.coverUrl = textOrEmpty(o, "coverUrl");
        data.mediaType = textOrEmpty(o, "mediaType");
        data.singleImage = o.optBoolean("singleImage", false);
        data.publishTimestampMillis = o.optLong("publishTimestampMillis", 0L);
        data.likeCount = o.optInt("likeCount", -1);
        data.viewCount = o.optInt("viewCount", -1);
        data.commentCount = o.optInt("commentCount", -1);
        data.shareCount = o.optInt("shareCount", -1);
        data.durationMs = o.optLong("durationMs", 0L);
        data.parserVariant = textOrEmpty(o, "parserVariant");
        data.rawPhotoType = textOrEmpty(o, "rawPhotoType");
        data.detailJson = textOrEmpty(o, "detailJson");
        JSONArray resources = o.optJSONArray("mediaResources");
        if (resources != null) {
            for (int i = 0; i < resources.length(); i++) {
                JSONObject item = resources.optJSONObject(i);
                if (item != null) {
                    data.mediaResources.add(decodeMediaItem(item));
                }
            }
        }
        return data;
    }

    private static JSONObject encodeMediaItem(UnifiedMediaItem item) throws JSONException {
        JSONObject o = new JSONObject();
        put(o, "url", item.url);
        put(o, "originalUrl", item.originalUrl);
        put(o, "thumbnailUrl", item.thumbnailUrl);
        put(o, "coverUrl", item.coverUrl);
        put(o, "title", item.title);
        put(o, "quality", item.quality);
        put(o, "mimeType", item.mimeType);
        put(o, "extension", item.extension);
        put(o, "mediaType", item.mediaType);
        put(o, "liveVideoUrl", item.liveVideoUrl);
        o.put("bitRate", item.bitRate);
        o.put("index", item.index);
        JSONObject extras = new JSONObject();
        for (java.util.Map.Entry<String, Object> e : item.extras.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            Object value = e.getValue();
            if (value instanceof String || value instanceof Boolean || value instanceof Number) {
                extras.put(e.getKey(), value);
            } else {
                extras.put(e.getKey(), String.valueOf(value));
            }
        }
        o.put("extras", extras);
        return o;
    }

    private static UnifiedMediaItem decodeMediaItem(JSONObject o) {
        UnifiedMediaItem item = new UnifiedMediaItem();
        item.url = textOrEmpty(o, "url");
        item.originalUrl = textOrEmpty(o, "originalUrl");
        item.thumbnailUrl = textOrEmpty(o, "thumbnailUrl");
        item.coverUrl = textOrEmpty(o, "coverUrl");
        item.title = textOrEmpty(o, "title");
        item.quality = textOrEmpty(o, "quality");
        item.mimeType = textOrEmpty(o, "mimeType");
        item.extension = textOrEmpty(o, "extension");
        item.mediaType = textOrEmpty(o, "mediaType");
        item.liveVideoUrl = textOrEmpty(o, "liveVideoUrl");
        item.bitRate = o.optInt("bitRate", 0);
        item.index = o.optInt("index", 0);
        JSONObject extras = o.optJSONObject("extras");
        if (extras != null) {
            Iterator<String> keys = extras.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = extras.opt(key);
                if (value != null && value != JSONObject.NULL) {
                    item.extras.put(key, value);
                }
            }
        }
        return item;
    }

    private static JSONArray encodeStringArray(Iterable<String> values) {
        JSONArray array = new JSONArray();
        if (values != null) {
            for (String value : values) {
                array.put(value == null ? JSONObject.NULL : value);
            }
        }
        return array;
    }

    private static java.util.List<String> decodeStringArray(JSONArray array) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                if (!array.isNull(i)) {
                    out.add(array.optString(i, ""));
                }
            }
        }
        return out;
    }

    private static void put(JSONObject o, String key, String value) throws JSONException {
        o.put(key, value == null ? JSONObject.NULL : value);
    }

    private static String text(JSONObject o, String key) {
        if (!o.has(key) || o.isNull(key)) {
            return null;
        }
        return o.optString(key, null);
    }

    private static String textOrEmpty(JSONObject o, String key) {
        String value = text(o, key);
        return value == null ? "" : value;
    }
}
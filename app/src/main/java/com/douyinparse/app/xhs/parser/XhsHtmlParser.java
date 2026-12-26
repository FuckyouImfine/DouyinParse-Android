package com.douyinparse.app.xhs.parser;

import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.xhs.model.XhsWorkData;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 小红书公开网页 HTML 解析器（独立 Java 实现）。
 * 解析规则参考 MIT 上游 Andy-SoulShell/xhs-downloader 的公开页面结构，版权声明见 THIRD_PARTY_NOTICES.md。
 * 只读取实际响应字段，不伪造标题、作者、媒体地址或互动数据。
 */
public final class XhsHtmlParser {

    public static final String INITIAL_STATE_PREFIX = "window.__INITIAL_STATE__";

    private static final Pattern SCRIPT = Pattern.compile(
            "<script[^>]*>(.*?)</script>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]");
    private static final Pattern EPHEMERAL_PREFIX =
            Pattern.compile("^\\d{12}/[0-9a-fA-F]{32}/");

    private XhsHtmlParser() {
    }

    public static XhsWorkData parse(String html, String sourceUrl, String workIdHint)
            throws XhsException {
        String script = extractInitialStateScript(html);
        JSONObject state = parseState(script);
        JSONObject note = selectNote(state, workIdHint);
        return mapNote(note, sourceUrl, workIdHint);
    }

    public static String extractInitialStateScript(String html) throws XhsException {
        if (html == null || html.trim().isEmpty()) {
            throw new XhsException("XHS_PARSE_EMPTY", "作品页面为空");
        }
        Matcher matcher = SCRIPT.matcher(html);
        String found = null;
        while (matcher.find()) {
            String body = matcher.group(1);
            if (body == null) {
                continue;
            }
            String trimmed = stripLeading(body);
            if (trimmed.startsWith(INITIAL_STATE_PREFIX)) {
                found = trimmed;
            }
        }
        if (found == null) {
            throw new XhsException("XHS_INITIAL_STATE_MISSING", "页面缺少作品初始状态");
        }
        return found;
    }

    public static JSONObject parseState(String script) throws XhsException {
        String raw = stripLeading(script == null ? "" : script);
        int eq = raw.indexOf('=');
        if (eq < 0) {
            throw new XhsException("XHS_PARSE_ERROR", "作品初始状态无法解析");
        }
        String payload = raw.substring(eq + 1).trim();
        while (payload.endsWith(";")) {
            payload = payload.substring(0, payload.length() - 1).trim();
        }
        if (payload.isEmpty()) {
            throw new XhsException("XHS_PARSE_ERROR", "作品初始状态无法解析");
        }
        String normalized = normalizeJsLiteral(payload);
        Object parsed;
        try {
            parsed = new JSONTokener(normalized).nextValue();
        } catch (JSONException | RuntimeException e) {
            throw new XhsException("XHS_PARSE_ERROR", "作品初始状态无法解析", e);
        }
        if (!(parsed instanceof JSONObject)) {
            throw new XhsException("XHS_PARSE_ERROR", "作品初始状态不是对象");
        }
        return (JSONObject) parsed;
    }

    /** 将页面里的 JS 字面量清洗为宽松 JSON：处理 undefined/NaN、单引号、尾逗号、new Set/Map。 */
    static String normalizeJsLiteral(String source) {
        String text = CONTROL.matcher(source).replaceAll("");
        text = replaceJsCollections(text);
        StringBuilder out = new StringBuilder(text.length() + 16);
        int i = 0;
        int len = text.length();
        while (i < len) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                i = appendQuoted(text, i, out);
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == '$') {
                int start = i;
                while (i < len && isIdent(text.charAt(i))) {
                    i++;
                }
                String word = text.substring(start, i);
                if ("undefined".equals(word) || "NaN".equals(word) || "Infinity".equals(word)) {
                    out.append("null");
                } else {
                    out.append(word);
                }
                continue;
            }
            if (c == '-' && text.startsWith("Infinity", i + 1)) {
                out.append("null");
                i += 9;
                continue;
            }
            if (c == ',') {
                int j = i + 1;
                while (j < len && Character.isWhitespace(text.charAt(j))) {
                    j++;
                }
                if (j < len && (text.charAt(j) == '}' || text.charAt(j) == ']')) {
                    i++;
                    continue;
                }
                out.append(c);
                i++;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String replaceJsCollections(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int len = text.length();
        while (i < len) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                int start = i;
                i = skipQuoted(text, i);
                out.append(text, start, Math.min(i, len));
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == '$') {
                int start = i;
                while (i < len && isIdent(text.charAt(i))) {
                    i++;
                }
                String word = text.substring(start, i);
                if ("new".equals(word)) {
                    int j = skipSpaces(text, i);
                    int ctorStart = j;
                    while (j < len && isIdent(text.charAt(j))) {
                        j++;
                    }
                    String ctor = text.substring(ctorStart, j);
                    int k = skipSpaces(text, j);
                    if (("Set".equals(ctor) || "Map".equals(ctor))
                            && k < len && text.charAt(k) == '(') {
                        int close = matchingParen(text, k);
                        if (close > 0) {
                            String inner = text.substring(k + 1, close).trim();
                            if ("Set".equals(ctor)) {
                                out.append(inner.startsWith("[") && inner.endsWith("]")
                                        ? inner : "[]");
                            } else {
                                out.append("{}");
                            }
                            i = close + 1;
                            continue;
                        }
                    }
                }
                out.append(word);
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int appendQuoted(String text, int start, StringBuilder out) {
        char quote = text.charAt(start);
        int i = start + 1;
        int len = text.length();
        StringBuilder content = new StringBuilder();
        boolean closed = false;
        while (i < len) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < len) {
                char next = text.charAt(i + 1);
                if (quote == '\'' && next == '\'') {
                    content.append('\'');
                } else if (quote == '\'' && next == '"') {
                    content.append("\\\"");
                } else {
                    content.append('\\').append(next);
                }
                i += 2;
                continue;
            }
            if (c == quote) {
                closed = true;
                i++;
                break;
            }
            if (quote == '\'' && c == '"') {
                content.append("\\\"");
            } else {
                content.append(c);
            }
            i++;
        }
        if (!closed) {
            out.append(quote);
            return start + 1;
        }
        out.append('"').append(content).append('"');
        return i;
    }

    private static int skipQuoted(String text, int start) {
        char quote = text.charAt(start);
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            i++;
        }
        return text.length();
    }

    private static int matchingParen(String text, int open) {
        int depth = 0;
        int i = open;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                i = skipQuoted(text, i);
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static int skipSpaces(String text, int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isIdent(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static String stripLeading(String value) {
        int i = 0;
        while (i < value.length() && Character.isWhitespace(value.charAt(i))) {
            i++;
        }
        return value.substring(i);
    }

    static JSONObject selectNote(JSONObject state, String workId) throws XhsException {
        JSONObject noteWrapper = state.optJSONObject("note");
        if (noteWrapper != null) {
            JSONObject map = noteWrapper.optJSONObject("noteDetailMap");
            if (map != null && map.length() > 0) {
                JSONObject entry = null;
                if (workId != null && !workId.isEmpty()) {
                    entry = map.optJSONObject(workId);
                }
                if (entry == null) {
                    Iterator<String> keys = map.keys();
                    String last = null;
                    while (keys.hasNext()) {
                        last = keys.next();
                    }
                    if (last != null) {
                        entry = map.optJSONObject(last);
                    }
                }
                JSONObject candidate = entry == null ? null : entry.optJSONObject("note");
                if (candidate != null) {
                    return candidate;
                }
            }
        }
        JSONObject noteData = state.optJSONObject("noteData");
        if (noteData != null) {
            JSONObject data = noteData.optJSONObject("data");
            JSONObject candidate = data == null ? null : data.optJSONObject("noteData");
            if (candidate != null) {
                return candidate;
            }
            candidate = noteData.optJSONObject("noteData");
            if (candidate != null) {
                return candidate;
            }
        }
        throw new XhsException("XHS_NO_NOTE", "初始状态中没有作品数据");
    }

    private static XhsWorkData mapNote(JSONObject note, String sourceUrl, String workIdHint)
            throws XhsException {
        XhsWorkData data = new XhsWorkData();
        data.sourceUrl = sourceUrl == null ? "" : sourceUrl;
        data.workId = firstNonEmpty(note.optString("noteId", ""), workIdHint,
                workIdFromUrl(sourceUrl));
        data.title = note.optString("title", "");
        data.description = note.optString("desc", "");

        JSONObject user = note.optJSONObject("user");
        if (user != null) {
            data.authorId = user.optString("userId", "");
            data.authorName = firstNonEmpty(user.optString("nickname", ""),
                    user.optString("nickName", ""));
            data.authorAvatar = firstNonEmpty(user.optString("avatar", ""),
                    user.optString("image", ""));
        }

        JSONArray tagList = note.optJSONArray("tagList");
        Set<String> seenTags = new LinkedHashSet<>();
        if (tagList != null) {
            for (int i = 0; i < tagList.length(); i++) {
                JSONObject tag = tagList.optJSONObject(i);
                if (tag == null) {
                    continue;
                }
                String name = tag.optString("name", "").trim();
                if (!name.isEmpty() && seenTags.add(name)) {
                    data.tags.add(name);
                }
            }
        }

        JSONObject interact = note.optJSONObject("interactInfo");
        if (interact != null) {
            data.likedCount = parseCount(interact.optString("likedCount", "0"));
            data.collectedCount = parseCount(interact.optString("collectedCount", "0"));
            data.commentCount = parseCount(interact.optString("commentCount", "0"));
            data.shareCount = parseCount(interact.optString("shareCount", "0"));
        }

        JSONArray imageList = note.optJSONArray("imageList");
        int imageCount = imageList == null ? 0 : imageList.length();
        String rawType = note.optString("type", "");
        String mediaType;
        if ("video".equals(rawType)) {
            mediaType = imageCount <= 1 ? "video" : "gallery";
        } else if ("normal".equals(rawType) && imageCount > 0) {
            mediaType = "image";
        } else {
            mediaType = "";
        }

        String videoUrl = selectVideoUrl(note);
        String previewUrl = firstPreviewUrl(imageList);
        if ("video".equals(mediaType) || "gallery".equals(mediaType)) {
            if (!videoUrl.isEmpty()) {
                UnifiedMediaItem video = new UnifiedMediaItem();
                video.url = videoUrl;
                video.originalUrl = videoUrl;
                video.coverUrl = previewUrl;
                video.thumbnailUrl = previewUrl;
                video.title = data.title;
                video.mediaType = "video";
                video.quality = "original";
                video.extension = DownloadNamingPolicy.resolveExtension(videoUrl, ".mp4");
                video.mimeType = DownloadNamingPolicy.mimeForExtension(video.extension);
                video.index = 0;
                data.mediaResources.add(video);
                data.videoUrl = videoUrl;
            }
        }

        if (!"video".equals(mediaType) && imageList != null) {
            for (int i = 0; i < imageList.length(); i++) {
                JSONObject image = imageList.optJSONObject(i);
                if (image == null) {
                    continue;
                }
                String rawFull = firstNonEmpty(image.optString("urlDefault", ""),
                        image.optString("url", ""));
                if (rawFull.isEmpty()) {
                    // 不把 urlPre 缩略图冒充原图；该条目缺失原图字段时跳过。
                    continue;
                }
                String original = stableImageUrl(rawFull);
                if (original.isEmpty()) {
                    continue;
                }
                String thumb = image.optString("urlPre", "");
                UnifiedMediaItem item = new UnifiedMediaItem();
                item.url = original;
                item.originalUrl = original;
                item.thumbnailUrl = thumb.isEmpty() ? previewUrl : thumb;
                item.coverUrl = item.thumbnailUrl;
                item.title = data.title;
                item.mediaType = "image";
                item.extension = DownloadNamingPolicy.resolveExtension(original, ".jpg");
                item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
                item.index = i;
                String live = liveVideoUrl(image);
                if (!live.isEmpty()) {
                    item.liveVideoUrl = live;
                    item.extras.put("liveImage", Boolean.TRUE);
                    UnifiedMediaItem liveItem = new UnifiedMediaItem();
                    liveItem.url = live;
                    liveItem.originalUrl = live;
                    liveItem.coverUrl = item.thumbnailUrl;
                    liveItem.thumbnailUrl = item.thumbnailUrl;
                    liveItem.title = data.title;
                    liveItem.mediaType = "live_video";
                    liveItem.extension = DownloadNamingPolicy.resolveExtension(live, ".mp4");
                    liveItem.mimeType = DownloadNamingPolicy.mimeForExtension(liveItem.extension);
                    liveItem.index = i;
                    data.mediaResources.add(liveItem);
                }
                data.mediaResources.add(item);
            }
        }

        if (data.mediaResources.isEmpty()) {
            throw new XhsException("XHS_NO_MEDIA", "作品页面未包含可解析的媒体资源");
        }
        if (mediaType.isEmpty()) {
            mediaType = data.videoUrl.isEmpty() ? "image" : "video";
        }
        data.mediaType = mediaType;
        data.coverUrl = !previewUrl.isEmpty() ? previewUrl : firstMediaCover(data);
        if (data.coverUrl.isEmpty()) {
            data.coverUrl = firstMediaUrl(data);
        }
        data.detailJson = note.toString();
        data.workDetail = data.detailJson;
        return data;
    }

    private static String selectVideoUrl(JSONObject note) {
        JSONObject video = note.optJSONObject("video");
        if (video == null) {
            return "";
        }
        JSONObject consumer = video.optJSONObject("consumer");
        String originKey = consumer == null ? "" : consumer.optString("originVideoKey", "");
        if (!originKey.isEmpty()) {
            return "https://sns-video-bd.xhscdn.com/" + decodeUrl(originKey);
        }
        JSONObject media = video.optJSONObject("media");
        JSONObject streams = media == null ? null : media.optJSONObject("stream");
        if (streams == null) {
            return "";
        }
        JSONObject best = null;
        double bestScore = -1;
        Iterator<String> keys = streams.keys();
        while (keys.hasNext()) {
            JSONArray group = streams.optJSONArray(keys.next());
            if (group == null) {
                continue;
            }
            for (int i = 0; i < group.length(); i++) {
                JSONObject item = group.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                double score = item.optDouble("height", 0) * 1000000d
                        + item.optDouble("videoBitrate", 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = item;
                }
            }
        }
        if (best == null) {
            return "";
        }
        JSONArray backups = best.optJSONArray("backupUrls");
        if (backups != null) {
            for (int i = 0; i < backups.length(); i++) {
                String backup = backups.optString(i, "");
                if (!backup.isEmpty()) {
                    return decodeUrl(backup);
                }
            }
        }
        return decodeUrl(best.optString("masterUrl", ""));
    }

    private static String firstPreviewUrl(JSONArray imageList) {
        if (imageList == null || imageList.length() == 0) {
            return "";
        }
        JSONObject first = imageList.optJSONObject(0);
        if (first == null) {
            return "";
        }
        String thumb = first.optString("urlPre", "");
        if (!thumb.isEmpty()) {
            // urlPre 常为明文 HTTP 的临时预览地址，会被 usesCleartextTraffic=false 拦截；
            // 归一为 HTTPS 稳定图片地址后再作为封面/缩略图使用。
            String stable = stableImageUrl(thumb);
            return !stable.isEmpty() ? stable : stableImageUrl(firstNonEmpty(
                    first.optString("urlDefault", ""), first.optString("url", "")));
        }
        String raw = firstNonEmpty(first.optString("urlDefault", ""), first.optString("url", ""));
        if (raw.isEmpty()) {
            return "";
        }
        return stableImageUrl(raw);
    }

    private static String liveVideoUrl(JSONObject image) {
        if (image == null) {
            return "";
        }
        // 新版笔记：imageList[].livePhoto.media.stream
        String url = streamMasterUrl(image.optJSONObject("livePhoto"));
        if (!url.isEmpty()) {
            return url;
        }
        // 旧版笔记：imageList[].stream
        url = streamMasterUrl(image);
        if (!url.isEmpty()) {
            return url;
        }
        // 兜底：部分笔记直接给出 livePhotoVideo / liveUrl 字段
        Object fallback = image.opt("livePhotoVideo");
        if (fallback instanceof String) {
            url = normalizeLiveUrl(decodeUrl((String) fallback));
            if (!url.isEmpty()) {
                return url;
            }
        }
        fallback = image.opt("liveUrl");
        if (fallback instanceof String) {
            url = normalizeLiveUrl(decodeUrl((String) fallback));
            if (!url.isEmpty()) {
                return url;
            }
        }
        return "";
    }

    /** 小红书返回的实况视频地址可能仍是 http://，统一升级为 https:// 以符合明文拦截策略。 */
    private static String normalizeLiveUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.regionMatches(true, 0, "http://", 0, 7)) {
            return "https://" + trimmed.substring(7);
        }
        return trimmed;
    }

    private static String streamMasterUrl(JSONObject holder) {
        if (holder == null) {
            return "";
        }
        JSONObject stream = holder.optJSONObject("stream");
        if (stream == null) {
            JSONObject media = holder.optJSONObject("media");
            stream = media == null ? null : media.optJSONObject("stream");
        }
        if (stream == null) {
            return "";
        }
        // 部分笔记按编码分组（h264/h265），部分笔记按画质档位分组（EF4/EF5/...）。
        // 统一遍历所有数组字段，读取第一个带 masterUrl 的视频流。
        for (Iterator<String> keys = stream.keys(); keys.hasNext(); ) {
            String key = keys.next();
            JSONArray array = stream.optJSONArray(key);
            if (array == null || array.length() == 0) {
                continue;
            }
            JSONObject first = array.optJSONObject(0);
            if (first == null) {
                continue;
            }
            String url = decodeUrl(first.optString("masterUrl", ""));
            if (url.isEmpty()) {
                JSONArray backup = first.optJSONArray("backupUrls");
                if (backup != null && backup.length() > 0) {
                    url = decodeUrl(backup.optString(0, ""));
                }
            }
            url = normalizeLiveUrl(url);
            if (!url.isEmpty()) {
                return url;
            }
        }
        return "";
    }

    public static String stableImageUrl(String rawUrl) {
        String decoded = decodeUrl(rawUrl);
        try {
            URI uri = URI.create(decoded);
            String path = uri.getPath() == null ? "" : uri.getPath();
            while (path.startsWith("/")) {
                path = path.substring(1);
            }
            path = EPHEMERAL_PREFIX.matcher(path).replaceFirst("");
            int bang = path.indexOf('!');
            if (bang >= 0) {
                path = path.substring(0, bang);
            }
            if (path.isEmpty()) {
                return "";
            }
            return "https://sns-img-bd.xhscdn.com/" + path;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static String decodeUrl(String value) {
        if (value == null) {
            return "";
        }
        String decoded = value.replace("\\u002F", "/")
                .replace("\\u0026", "&")
                .replace("\\/", "/");
        if (decoded.contains("%")) {
            try {
                decoded = URLDecoder.decode(decoded, StandardCharsets.UTF_8.name());
            } catch (Exception ignored) {
            }
        }
        return decoded;
    }

    private static int parseCount(String raw) {
        if (raw == null) {
            return 0;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || "-1".equals(value)) {
            return 0;
        }
        try {
            if (value.endsWith("万") || value.endsWith("w")) {
                String number = value.substring(0, value.length() - 1).trim();
                return (int) Math.round(Double.parseDouble(number) * 10000d);
            }
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String workIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        try {
            String path = URI.create(url).getPath();
            if (path == null) {
                return "";
            }
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            int slash = path.lastIndexOf('/');
            return slash >= 0 ? path.substring(slash + 1) : path;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static String firstMediaCover(XhsWorkData data) {
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item.coverUrl != null && !item.coverUrl.isEmpty()) {
                return item.coverUrl;
            }
            if (item.thumbnailUrl != null && !item.thumbnailUrl.isEmpty()) {
                return item.thumbnailUrl;
            }
        }
        return "";
    }

    private static String firstMediaUrl(XhsWorkData data) {
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item.url != null && !item.url.isEmpty()) {
                return item.url;
            }
        }
        return "";
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }
}
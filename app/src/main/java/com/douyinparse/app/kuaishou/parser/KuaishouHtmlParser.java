package com.douyinparse.app.kuaishou.parser;

import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.kuaishou.link.KuaishouLinkResolver;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPolicySnapshot;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlCheck;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlStatus;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 快手公开作品页 HTML 解析器（独立 Java 实现，仅使用公开协议字段名与真实结构样本测试）。
 *
 * - 支持 PC {@code window.__APOLLO_STATE__} 视频页与 App {@code window.INIT_STATE} 分享页；
 * - 不执行 JavaScript、不使用 eval、不调用 API 签名接口；
 * - 媒体 URL 统一委托 {@link KuaishouHostPolicy#checkMediaUrl(String, MediaPurpose, MediaPolicySnapshot)}
 *   校验：HTTPS、安全路径、精确 Host 且按视频/图片/封面用途分离。生产默认使用
 *   {@link KuaishouHostPolicy#PRODUCTION_MEDIA_POLICY}，禁止通配符、后缀推导与页面 Host 自动继承；
 * - PC 视频按 H264（videoResource.h264 -> photoUrl）优先、HEVC（videoResource.hevc ->
 *   photoH265Url）回退；每个清晰度表示先检查主地址再检查 backupUrl 备用地址；
 * - 无有效媒体返回 KUAISHOU_NO_MEDIA；存在媒体候选但均不在对应精确用途白名单返回
 *   KUAISHOU_MEDIA_UNTRUSTED；绝不伪造成功或返回不完整图集。
 */
public final class KuaishouHtmlParser {

    public static final int MAX_HTML_BYTES = 4 * 1024 * 1024;
    public static final int MAX_GALLERY_ITEMS = 100;
    public static final int MAX_DETAIL_JSON_CHARS = 64 * 1024;

    private static final Pattern PC_MARKER = Pattern.compile("window\\.__APOLLO_STATE__\\s*=");
    private static final Pattern APP_MARKER = Pattern.compile("window\\.INIT_STATE\\s*=");
    private static final Pattern SHARE_PHOTO_ID = Pattern.compile(
            "(?:^|[&?])photoId(?:=|%3D)([A-Za-z0-9_-]+)");
    private static final Pattern CONTROL = Pattern.compile(
            "[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]");

    private KuaishouHtmlParser() {
    }

    /** 生产入口：使用生产不可变媒体策略快照，按用途精确校验 Host。 */
    public static KuaishouWorkData parse(String html, String resolvedUrl, String expectedWorkId)
            throws KuaishouException {
        return parse(html, resolvedUrl, expectedWorkId, KuaishouHostPolicy.productionMediaPolicy());
    }

    /**
     * 可注入精确媒体信任集合的入口（仅用于测试或显式精确配置）。
     * 该集合构造统一测试快照，不会自动合并页面白名单或候选 CDN。
     */
    public static KuaishouWorkData parse(String html, String resolvedUrl, String expectedWorkId,
                                         Set<String> trustedMediaHosts) throws KuaishouException {
        return parse(html, resolvedUrl, expectedWorkId,
                KuaishouHostPolicy.mediaPolicyForHosts(trustedMediaHosts));
    }

    /** 使用指定不可变策略快照解析（解析、缓存、下载共享同一套规则）。 */
    public static KuaishouWorkData parse(String html, String resolvedUrl, String expectedWorkId,
                                         MediaPolicySnapshot mediaPolicy) throws KuaishouException {
        if (html == null || html.trim().isEmpty()) {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手作品页面为空");
        }
        if (html.getBytes(StandardCharsets.UTF_8).length > MAX_HTML_BYTES) {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手页面超过 4 MiB 上限");
        }
        if (!KuaishouLinkResolver.isValidWorkId(expectedWorkId)) {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手作品 ID 无效");
        }
        MediaPolicySnapshot policy = mediaPolicy == null
                ? KuaishouHostPolicy.productionMediaPolicy() : mediaPolicy;
        String pcJson = KuaishouJsonScanner.findMarkerObject(html, PC_MARKER,
                "window.__APOLLO_STATE__");
        if (pcJson != null) {
            return parsePc(pcJson, resolvedUrl, expectedWorkId, policy);
        }
        String appJson = KuaishouJsonScanner.findMarkerObject(html, APP_MARKER,
                "window.INIT_STATE");
        if (appJson != null) {
            return parseApp(appJson, resolvedUrl, expectedWorkId, policy);
        }
        throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手页面缺少作品状态对象");
    }

    private static KuaishouWorkData parsePc(String jsonText, String resolvedUrl,
                                            String expectedWorkId, MediaPolicySnapshot policy)
            throws KuaishouException {
        JSONObject root = parseJsonObject(jsonText);
        JSONObject client = root.optJSONObject("defaultClient");
        if (client == null) {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手页面缺少 defaultClient");
        }
        JSONObject photo = client.optJSONObject("VisionVideoDetailPhoto:" + expectedWorkId);
        if (photo == null) {
            throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手页面缺少作品媒体对象");
        }
        validatePhotoId(photo, expectedWorkId);

        List<VideoCandidate> candidates = collectPcVideoCandidates(photo);
        VideoCandidate chosen = null;
        boolean sawUntrusted = false;
        for (VideoCandidate candidate : candidates) {
            MediaUrlCheck check = checkMedia(candidate.url, MediaPurpose.VIDEO, policy);
            if (check.status == MediaUrlStatus.UNTRUSTED) {
                sawUntrusted = true;
            }
            if (check.status == MediaUrlStatus.TRUSTED) {
                chosen = candidate.withUrl(check.url);
                break;
            }
        }
        if (chosen == null) {
            if (sawUntrusted) {
                throw new KuaishouException("KUAISHOU_MEDIA_UNTRUSTED",
                        "快手媒体 Host 未确认，不能进入正式解析结果");
            }
            throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手页面无有效视频地址");
        }

        KuaishouWorkData data = baseData(resolvedUrl, expectedWorkId);
        data.parserVariant = "pc-html";
        data.rawPhotoType = text(photo, "photoType");
        data.caption = cleanText(text(photo, "caption"));
        data.title = data.caption;
        data.authorId = "";
        data.authorName = "";
        JSONObject author = findFirstAuthor(client);
        if (author != null) {
            data.authorId = text(author, "id");
            data.authorName = cleanText(text(author, "name"));
        }
        data.coverUrl = trustedCover(extractFirstCoverUrl(photo), MediaPurpose.COVER, policy);
        data.mediaType = "video";
        data.singleImage = false;
        data.publishTimestampMillis = optLong(photo, "timestamp", 0L);
        data.likeCount = optInt(photo, "realLikeCount", -1);
        data.viewCount = optInt(photo, "viewCount", -1);
        data.commentCount = -1;
        data.shareCount = -1;
        data.durationMs = optLong(photo, "duration", 0L);

        UnifiedMediaItem item = newMediaItem(chosen.url, "video", 0, data.caption,
                data.coverUrl, data.coverUrl);
        item.extension = DownloadNamingPolicy.resolveExtension(chosen.url, ".mp4");
        item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
        if (data.durationMs > 0L) {
            item.extras.put("durationMs", data.durationMs);
        }
        putVideoExtras(item, photo, chosen);
        data.mediaResources.add(item);
        data.detailJson = buildDetailJson(data);
        return data;
    }

    /**
     * PC 视频候选构造顺序：H264 清晰度表示（主链 + backupUrl） -> photoUrl 主链/备用链 ->
     * HEVC 清晰度表示（主链 + backupUrl） -> photoH265Url 主链/备用链。
     * 同一表示内主地址优先，主地址不可信或不可用时才检查该表示的备用地址。
     */
    private static List<VideoCandidate> collectPcVideoCandidates(JSONObject photo) {
        List<VideoCandidate> out = new ArrayList<>();
        LinkedHashSet<String> seenRaw = new LinkedHashSet<>();
        JSONObject videoResource = unwrapObject(photo.opt("videoResource"));
        List<String> topBackup = stringList(photo.opt("backupUrl"));
        if (videoResource != null) {
            appendRepresentationCandidates(out, seenRaw, unwrapObject(videoResource.opt("h264")),
                    "h264");
            appendSimpleCandidate(out, seenRaw, text(photo, "photoUrl"), topBackup, "h264",
                    "", optInt(photo, "width", 0), optInt(photo, "height", 0), 0L);
            appendRepresentationCandidates(out, seenRaw, unwrapObject(videoResource.opt("hevc")),
                    "hevc");
            appendSimpleCandidate(out, seenRaw, text(photo, "photoH265Url"), topBackup, "hevc",
                    "", optInt(photo, "width", 0), optInt(photo, "height", 0), 0L);
        } else {
            appendSimpleCandidate(out, seenRaw, text(photo, "photoUrl"), topBackup, "h264",
                    "", optInt(photo, "width", 0), optInt(photo, "height", 0), 0L);
            appendSimpleCandidate(out, seenRaw, text(photo, "photoH265Url"), topBackup, "hevc",
                    "", optInt(photo, "width", 0), optInt(photo, "height", 0), 0L);
        }
        return out;
    }

    private static void appendRepresentationCandidates(List<VideoCandidate> out,
                                                       Set<String> seenRaw,
                                                       JSONObject codecContainer,
                                                       String codec) {
        if (codecContainer == null) {
            return;
        }
        JSONArray adaptationSet = unwrapArray(codecContainer.opt("adaptationSet"));
        if (adaptationSet == null) {
            return;
        }
        for (int i = 0; i < adaptationSet.length(); i++) {
            JSONObject adaptation = unwrapObject(adaptationSet.opt(i));
            if (adaptation == null) {
                continue;
            }
            JSONArray representations = unwrapArray(adaptation.opt("representation"));
            if (representations == null) {
                continue;
            }
            for (int j = 0; j < representations.length(); j++) {
                JSONObject rep = unwrapObject(representations.opt(j));
                if (rep == null) {
                    continue;
                }
                String qualityLabel = text(rep, "qualityLabel");
                if (qualityLabel.isEmpty()) {
                    qualityLabel = text(rep, "qualityType");
                }
                int width = optInt(rep, "width", 0);
                int height = optInt(rep, "height", 0);
                long bitrate = optLong(rep, "avgBitrate", optLong(rep, "bitrate", 0L));
                appendSimpleCandidate(out, seenRaw, text(rep, "url"),
                        stringList(rep.opt("backupUrl")), codec, qualityLabel,
                        width, height, bitrate);
            }
        }
    }

    private static void appendSimpleCandidate(List<VideoCandidate> out, Set<String> seenRaw,
                                              String primary, List<String> backups,
                                              String codec, String qualityLabel,
                                              int width, int height, long bitrate) {
        addCandidate(out, seenRaw, primary, codec, qualityLabel, width, height, bitrate);
        if (backups != null) {
            for (String backup : backups) {
                addCandidate(out, seenRaw, backup, codec, qualityLabel, width, height, bitrate);
            }
        }
    }

    private static void addCandidate(List<VideoCandidate> out, Set<String> seenRaw, String raw,
                                     String codec, String qualityLabel,
                                     int width, int height, long bitrate) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty() || !seenRaw.add(trimmed)) {
            return;
        }
        out.add(new VideoCandidate(trimmed, codec, qualityLabel, width, height, bitrate));
    }

    private static KuaishouWorkData parseApp(String jsonText, String resolvedUrl,
                                             String expectedWorkId, MediaPolicySnapshot policy)
            throws KuaishouException {
        JSONObject root = parseJsonObject(jsonText);
        JSONObject content = findAppContent(root);
        JSONObject photo = content == null ? null : content.optJSONObject("photo");
        if (photo == null) {
            throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手 App 分享页缺少作品对象");
        }
        validatePhotoId(photo, expectedWorkId);
        String caption = cleanText(text(photo, "caption"));
        String coverTrusted = firstTrustedCover(photo, MediaPurpose.COVER, policy);

        KuaishouWorkData data = baseData(resolvedUrl, expectedWorkId);
        data.parserVariant = "app-html";
        data.rawPhotoType = text(photo, "photoType");
        data.caption = caption;
        data.title = caption;
        data.authorId = text(photo, "userEid");
        data.authorName = cleanText(text(photo, "userName"));
        data.coverUrl = coverTrusted;
        data.publishTimestampMillis = optLong(photo, "timestamp", 0L);
        data.likeCount = optInt(photo, "likeCount", -1);
        data.viewCount = optInt(photo, "viewCount", -1);
        data.commentCount = optInt(photo, "commentCount", -1);
        data.shareCount = optInt(photo, "shareCount", -1);
        data.durationMs = optLong(photo, "duration", optLong(photo, "durationMs", 0L));

        JSONObject ext = photo.optJSONObject("ext_params");
        if (ext == null) {
            ext = root.optJSONObject("ext_params");
        }
        JSONObject atlas = content.optJSONObject("atlas");
        if (atlas == null && ext != null) {
            atlas = ext.optJSONObject("atlas");
        }

        // 视频：真实 App 分享页 VIDEO 使用 mainMvUrls[{url}] 给出视频地址，ext_params 中没有 single/atlas。
        List<String> videoUrls = stringList(photo.opt("mainMvUrls"));
        boolean video = "VIDEO".equalsIgnoreCase(data.rawPhotoType) || !videoUrls.isEmpty();
        if (video) {
            appendAppVideo(data, photo, caption, videoUrls, policy);
            data.detailJson = buildDetailJson(data);
            return data;
        }

        // 图集：真实 HORIZONTAL_ATLAS 页面把 atlas 放在 photo 同级，且 photo.singlePicture 仍为 true；
        // 必须先按 atlas 解析，不能只凭 singlePicture 误判为单图而静默返回首张图片。
        if (atlas != null && !stringList(atlas.opt("list")).isEmpty()) {
            List<String> rawItems = stringList(atlas.opt("list"));
            if (rawItems.size() > MAX_GALLERY_ITEMS) {
                throw new KuaishouException("KUAISHOU_MEDIA_LIMIT_EXCEEDED",
                        "快手图集媒体数量超过 100 项上限");
            }
            List<String> cdnBases = atlasCdnBases(atlas.opt("cdn"));
            if (cdnBases.isEmpty()) {
                cdnBases = atlasCdnBases(atlas.opt("cdnList"));
            }
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < rawItems.size(); i++) {
                String raw = rawItems.get(i);
                MediaUrlCheck media = firstTrustedAtlasItem(cdnBases, raw, policy);
                if (media.status == MediaUrlStatus.UNTRUSTED) {
                    throw new KuaishouException("KUAISHOU_MEDIA_UNTRUSTED",
                            "快手图集存在未确认媒体 Host，不能返回不完整图集");
                }
                if (media.status != MediaUrlStatus.TRUSTED) {
                    throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手图集存在无效图片地址");
                }
                if (!seen.add(media.url)) {
                    continue;
                }
                int index = data.mediaResources.size();
                UnifiedMediaItem item = newMediaItem(media.url, "image", index, caption,
                        coverTrusted, coverTrusted);
                item.extension = DownloadNamingPolicy.resolveExtension(media.url, ".jpg");
                item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
                putAtlasDimensionExtras(item, atlas, i, photo);
                data.mediaResources.add(item);
                if (data.mediaResources.size() > MAX_GALLERY_ITEMS) {
                    throw new KuaishouException("KUAISHOU_MEDIA_LIMIT_EXCEEDED",
                            "快手图集媒体数量超过 100 项上限");
                }
            }
            if (data.mediaResources.isEmpty()) {
                throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手图集清洗后无有效媒体");
            }
            data.mediaType = "gallery";
            data.singleImage = false;
            data.detailJson = buildDetailJson(data);
            return data;
        }

        if (ext == null) {
            throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手 App 分享页缺少媒体扩展参数");
        }

        // 单图：真实页面 ext_params.single 为 JSONObject，旧合成夹具为 true；同时兼容 singlePicture 标志。
        if (isTruthy(ext.opt("single")) || isTrue(photo.opt("singlePicture"))) {
            MediaUrlCheck media = selectTrustedMedia(extractCoverCandidates(photo),
                    MediaPurpose.IMAGE, policy);
            if (media.status == MediaUrlStatus.UNTRUSTED) {
                throw new KuaishouException("KUAISHOU_MEDIA_UNTRUSTED",
                        "快手媒体 Host 未确认，不能进入正式解析结果");
            }
            if (media.status != MediaUrlStatus.TRUSTED) {
                throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手单图页面无有效图片地址");
            }
            data.mediaType = "image";
            data.singleImage = true;
            data.coverUrl = media.url;
            UnifiedMediaItem item = newMediaItem(media.url, "image", 0, caption,
                    media.url, media.url);
            item.extension = DownloadNamingPolicy.resolveExtension(media.url, ".jpg");
            item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
            putDimensionExtras(item, photo);
            data.mediaResources.add(item);
            data.detailJson = buildDetailJson(data);
            return data;
        }

        throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手图集页面缺少图集对象");
    }

    /**
     * 定位 App 分享页作品容器（含 photo，以及真实图集页与 photo 同级的 atlas）：
     * 真实页面 window.INIT_STATE 顶层是混淆接口名 -> {photo, atlas, result, counts, serialInfo}；
     * 旧夹具/精简响应则是 {"photo": {...}}。依次尝试：根对象 -> 顶层一层包装 -> 有界 BFS。
     */
    private static JSONObject findAppContent(JSONObject root) {
        if (root.optJSONObject("photo") != null) {
            return root;
        }
        java.util.Iterator<String> keys = root.keys();
        while (keys.hasNext()) {
            JSONObject wrapper = root.optJSONObject(keys.next());
            if (wrapper == null) {
                continue;
            }
            JSONObject photo = wrapper.optJSONObject("photo");
            if (photo != null && looksLikePhoto(photo)) {
                return wrapper;
            }
        }
        java.util.ArrayDeque<JSONObject> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        int depth = 0;
        while (!queue.isEmpty() && depth < 4) {
            int levelSize = queue.size();
            for (int i = 0; i < levelSize; i++) {
                JSONObject current = queue.poll();
                if (current == null) {
                    continue;
                }
                java.util.Iterator<String> it = current.keys();
                while (it.hasNext()) {
                    Object value = current.opt(it.next());
                    if (value instanceof JSONObject) {
                        JSONObject child = (JSONObject) value;
                        JSONObject photo = child.optJSONObject("photo");
                        if (photo != null && looksLikePhoto(photo)) {
                            return child;
                        }
                        queue.add(child);
                    } else if (value instanceof JSONArray) {
                        JSONArray array = (JSONArray) value;
                        for (int j = 0; j < array.length() && j < 8; j++) {
                            Object item = array.opt(j);
                            if (item instanceof JSONObject) {
                                JSONObject child = (JSONObject) item;
                                JSONObject photo = child.optJSONObject("photo");
                                if (photo != null && looksLikePhoto(photo)) {
                                    return child;
                                }
                                queue.add(child);
                            }
                        }
                    }
                }
            }
            depth++;
        }
        return null;
    }

    private static boolean looksLikePhoto(JSONObject photo) {
        return photo.has("photoType") || photo.has("photoId") || photo.has("ext_params")
                || photo.has("mainMvUrls");
    }

    private static void appendAppVideo(KuaishouWorkData data, JSONObject photo, String caption,
                                       List<String> videoUrls, MediaPolicySnapshot policy)
            throws KuaishouException {
        // App 视频候选：mainMvUrls（含对象形式 backupUrl）优先，随后复用 PC 结构的
        // videoResource h264/hevc 清晰度表示与 photoUrl/photoH265Url 各自主链及备用链。
        List<VideoCandidate> candidates = new ArrayList<>();
        LinkedHashSet<String> seenRaw = new LinkedHashSet<>();
        appendMainMvCandidates(candidates, seenRaw, photo.opt("mainMvUrls"));
        for (String u : videoUrls) {
            addCandidate(candidates, seenRaw, u, "h264", "", 0, 0, 0L);
        }
        for (VideoCandidate extra : collectPcVideoCandidates(photo)) {
            addCandidate(candidates, seenRaw, extra.url, extra.codec, extra.qualityLabel,
                    extra.width, extra.height, extra.bitrate);
        }
        VideoCandidate chosen = null;
        boolean sawUntrusted = false;
        for (VideoCandidate candidate : candidates) {
            MediaUrlCheck check = checkMedia(candidate.url, MediaPurpose.VIDEO, policy);
            if (check.status == MediaUrlStatus.UNTRUSTED) {
                sawUntrusted = true;
            }
            if (check.status == MediaUrlStatus.TRUSTED) {
                chosen = candidate.withUrl(check.url);
                break;
            }
        }
        if (chosen == null) {
            if (sawUntrusted) {
                throw new KuaishouException("KUAISHOU_MEDIA_UNTRUSTED",
                        "快手媒体 Host 未确认，不能进入正式解析结果");
            }
            throw new KuaishouException("KUAISHOU_NO_MEDIA", "快手页面无有效视频地址");
        }
        UnifiedMediaItem item = newMediaItem(chosen.url, "video", 0, caption,
                data.coverUrl, data.coverUrl);
        item.extension = DownloadNamingPolicy.resolveExtension(chosen.url, ".mp4");
        item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
        if (data.durationMs > 0L) {
            item.extras.put("durationMs", data.durationMs);
        }
        putVideoExtras(item, photo, chosen);
        data.mediaResources.add(item);
        data.mediaType = "video";
        data.singleImage = false;
    }

    private static void appendMainMvCandidates(List<VideoCandidate> out, Set<String> seenRaw,
                                               Object mainMvUrls) {
        if (!(mainMvUrls instanceof JSONArray)) {
            return;
        }
        JSONArray array = (JSONArray) mainMvUrls;
        for (int i = 0; i < array.length(); i++) {
            Object value = array.opt(i);
            if (value instanceof JSONObject) {
                JSONObject obj = (JSONObject) value;
                String qualityLabel = text(obj, "qualityLabel");
                if (qualityLabel.isEmpty()) {
                    qualityLabel = text(obj, "qualityType");
                }
                int width = optInt(obj, "width", 0);
                int height = optInt(obj, "height", 0);
                long bitrate = optLong(obj, "avgBitrate", optLong(obj, "bitrate", 0L));
                appendSimpleCandidate(out, seenRaw, text(obj, "url"),
                        stringList(obj.opt("backupUrl")), "h264", qualityLabel,
                        width, height, bitrate);
            } else {
                String url = objectUrlOrString(value);
                if (!url.isEmpty()) {
                    addCandidate(out, seenRaw, url, "h264", "", 0, 0, 0L);
                }
            }
        }
    }

    /** 图集 cdn 字段：真实页面为 host 数组（如 ["p2.a.yximgs.com"]），旧夹具为带协议前缀的字符串。 */
    private static List<String> atlasCdnBases(Object value) {
        List<String> bases = new ArrayList<>();
        if (value == null || value == JSONObject.NULL) {
            return bases;
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) {
                String base = atlasCdnHost(array.opt(i));
                if (!base.isEmpty() && !bases.contains(base)) {
                    bases.add(base);
                }
            }
            return bases;
        }
        String single = atlasCdnHost(value);
        if (!single.isEmpty()) {
            bases.add(single);
        }
        return bases;
    }

    /** 图集 cdn 项：真实页面 cdn 为 host 字符串，ext_params.atlas.cdnList 为 {"cdn": "host"} 对象。 */
    private static String atlasCdnHost(Object item) {
        if (item instanceof JSONObject) {
            JSONObject object = (JSONObject) item;
            String cdn = text(object, "cdn");
            return cdn.isEmpty() ? text(object, "url") : cdn;
        }
        return objectUrlOrString(item);
    }

    private static MediaUrlCheck firstTrustedAtlasItem(List<String> cdnBases, String raw,
                                                       MediaPolicySnapshot policy) {
        String item = raw == null ? "" : raw.trim();
        if (item.isEmpty()) {
            return KuaishouHostPolicy.checkMediaUrl("", MediaPurpose.IMAGE, policy);
        }
        String lower = item.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return checkMedia(item, MediaPurpose.IMAGE, policy);
        }
        boolean sawUntrusted = false;
        for (String base : cdnBases) {
            String candidate = joinAtlasUrl(base, item);
            MediaUrlCheck media = checkMedia(candidate, MediaPurpose.IMAGE, policy);
            if (media.status == MediaUrlStatus.TRUSTED) {
                return media;
            }
            if (media.status == MediaUrlStatus.UNTRUSTED) {
                sawUntrusted = true;
            }
        }
        return sawUntrusted
                ? KuaishouHostPolicy.untrustedResult()
                : KuaishouHostPolicy.invalidResult();
    }

    private static MediaUrlCheck selectTrustedMedia(List<String> candidates,
                                                    MediaPurpose purpose,
                                                    MediaPolicySnapshot policy) {
        boolean sawUntrusted = false;
        if (candidates != null) {
            for (String raw : candidates) {
                MediaUrlCheck check = checkMedia(raw, purpose, policy);
                if (check.status == MediaUrlStatus.TRUSTED) {
                    return check;
                }
                if (check.status == MediaUrlStatus.UNTRUSTED) {
                    sawUntrusted = true;
                }
            }
        }
        if (sawUntrusted) {
            return KuaishouHostPolicy.untrustedResult();
        }
        return KuaishouHostPolicy.invalidResult();
    }

    private static KuaishouWorkData baseData(String resolvedUrl, String workId) {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = workId;
        data.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
        data.sourceUrl = data.resolvedUrl;
        data.canonicalUrl = KuaishouLinkResolver.canonicalDetailUrl(workId);
        return data;
    }

    private static UnifiedMediaItem newMediaItem(String url, String mediaType, int index,
                                                  String title, String coverUrl,
                                                  String thumbnailUrl) {
        UnifiedMediaItem item = new UnifiedMediaItem();
        item.url = url;
        item.originalUrl = url;
        item.mediaType = mediaType;
        item.quality = "";
        item.index = index;
        item.title = title == null ? "" : title;
        item.coverUrl = coverUrl == null ? "" : coverUrl;
        item.thumbnailUrl = thumbnailUrl == null ? "" : thumbnailUrl;
        return item;
    }

    private static void putDimensionExtras(UnifiedMediaItem item, JSONObject photo) {
        if (item == null || photo == null) {
            return;
        }
        int width = optInt(photo, "width", 0);
        int height = optInt(photo, "height", 0);
        if (width > 0) {
            item.extras.put("width", width);
        }
        if (height > 0) {
            item.extras.put("height", height);
        }
    }

    /** 图集每张图片的尺寸来自 atlas.size[rawIndex].w/h，缺失时回退 photo 尺寸。 */
    private static void putAtlasDimensionExtras(UnifiedMediaItem item, JSONObject atlas,
                                                int rawIndex, JSONObject photo) {
        if (item == null) {
            return;
        }
        JSONArray sizes = atlas == null ? null : atlas.optJSONArray("size");
        if (sizes != null && rawIndex >= 0 && rawIndex < sizes.length()) {
            JSONObject size = sizes.optJSONObject(rawIndex);
            int width = optInt(size, "w", 0);
            int height = optInt(size, "h", 0);
            if (width > 0) {
                item.extras.put("width", width);
            }
            if (height > 0) {
                item.extras.put("height", height);
            }
        }
        if (!item.extras.containsKey("width") || !item.extras.containsKey("height")) {
            putDimensionExtras(item, photo);
        }
    }

    private static void putVideoExtras(UnifiedMediaItem item, JSONObject photo,
                                       VideoCandidate candidate) {
        putDimensionExtras(item, photo);
        if (candidate == null) {
            return;
        }
        if (!item.extras.containsKey("width") && candidate.width > 0) {
            item.extras.put("width", candidate.width);
        }
        if (!item.extras.containsKey("height") && candidate.height > 0) {
            item.extras.put("height", candidate.height);
        }
        if (!candidate.codec.isEmpty()) {
            item.extras.put("codec", candidate.codec);
        }
        if (!candidate.qualityLabel.isEmpty()) {
            item.extras.put("qualityLabel", candidate.qualityLabel);
        }
        if (candidate.bitrate > 0L) {
            item.extras.put("bitrate", candidate.bitrate);
        }
    }

    private static JSONObject findFirstAuthor(JSONObject client) {
        java.util.Iterator<String> keys = client.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key != null && key.startsWith("VisionVideoDetailAuthor:")) {
                JSONObject author = client.optJSONObject(key);
                if (author != null) {
                    return author;
                }
            }
        }
        return null;
    }

    private static void validatePhotoId(JSONObject photo, String expected) throws KuaishouException {
        boolean sawId = false;
        for (String key : new String[]{"photoId", "id", "awemeId"}) {
            String value = text(photo, key).trim();
            if (value.isEmpty()) {
                continue;
            }
            sawId = true;
            if (expected.equals(value)) {
                return;
            }
        }
        // 真实 App 分享页中 photo.photoId 为 19 位数字内部 ID，与分享 token 不同；
        // 页面 share_info 为 "userId=<eid>&photoId=<分享 token>"，用于把页面内容与链接 token 关联。
        String sharePhotoId = shareInfoPhotoId(text(photo, "share_info"));
        if (!sharePhotoId.isEmpty()) {
            sawId = true;
            if (expected.equals(sharePhotoId)) {
                return;
            }
        }
        if (sawId) {
            throw new KuaishouException("KUAISHOU_ID_MISMATCH", "快手页面作品 ID 与链接不一致");
        }
    }

    private static String shareInfoPhotoId(String shareInfo) {
        if (shareInfo == null || shareInfo.isEmpty()) {
            return "";
        }
        java.util.regex.Matcher matcher = SHARE_PHOTO_ID.matcher(shareInfo);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static JSONObject parseJsonObject(String jsonText) throws KuaishouException {
        try {
            return new JSONObject(jsonText);
        } catch (JSONException | RuntimeException e) {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手页面状态对象无法解析", e);
        }
    }

    private static String buildDetailJson(KuaishouWorkData data) throws KuaishouException {
        try {
            JSONObject out = new JSONObject();
            out.put("workId", data.workId);
            out.put("authorId", data.authorId);
            out.put("authorName", data.authorName);
            out.put("mediaType", data.mediaType);
            out.put("singleImage", data.singleImage);
            out.put("mediaCount", data.mediaResources.size());
            out.put("parserVariant", data.parserVariant);
            out.put("rawPhotoType", data.rawPhotoType);
            out.put("publishTimestampMillis", data.publishTimestampMillis);
            out.put("likeCount", data.likeCount);
            out.put("viewCount", data.viewCount);
            out.put("commentCount", data.commentCount);
            out.put("shareCount", data.shareCount);
            out.put("durationMs", data.durationMs);
            out.put("canonicalUrl", data.canonicalUrl);
            String json = out.toString();
            if (json.length() > MAX_DETAIL_JSON_CHARS) {
                throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手 detailJson 超过上限");
            }
            return json;
        } catch (JSONException e) {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手 detailJson 构建失败", e);
        }
    }

    private static MediaUrlCheck checkMedia(String raw, MediaPurpose purpose,
                                            MediaPolicySnapshot policy) {
        return KuaishouHostPolicy.checkMediaUrl(raw, purpose, policy);
    }

    private static String trustedCover(String raw, MediaPurpose purpose,
                                       MediaPolicySnapshot policy) {
        MediaUrlCheck cover = checkMedia(raw, purpose, policy);
        return cover.status == MediaUrlStatus.TRUSTED ? cover.url : "";
    }

    private static String firstTrustedCover(JSONObject photo, MediaPurpose purpose,
                                            MediaPolicySnapshot policy) {
        MediaUrlCheck cover = selectTrustedMedia(extractCoverCandidates(photo), purpose, policy);
        return cover.status == MediaUrlStatus.TRUSTED ? cover.url : "";
    }

    private static String extractFirstCoverUrl(JSONObject photo) {
        List<String> candidates = extractCoverCandidates(photo);
        return candidates.isEmpty() ? "" : candidates.get(0);
    }

    private static List<String> extractCoverCandidates(JSONObject photo) {
        List<String> out = new ArrayList<>();
        if (photo == null) {
            return out;
        }
        for (String value : stringList(photo.opt("coverUrls"))) {
            if (value != null && !value.trim().isEmpty() && !out.contains(value.trim())) {
                out.add(value.trim());
            }
        }
        String single = text(photo, "coverUrl");
        if (!single.isEmpty() && !out.contains(single)) {
            out.add(single);
        }
        return out;
    }

    private static JSONObject unwrapObject(Object value) {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            Object nested = object.opt("json");
            if (nested instanceof JSONObject) {
                return (JSONObject) nested;
            }
            return object;
        }
        return null;
    }

    private static JSONArray unwrapArray(Object value) {
        if (value instanceof JSONArray) {
            return (JSONArray) value;
        }
        if (value instanceof JSONObject) {
            Object nested = ((JSONObject) value).opt("json");
            if (nested instanceof JSONArray) {
                return (JSONArray) nested;
            }
        }
        return null;
    }

    private static List<String> stringList(Object value) {
        List<String> out = new ArrayList<>();
        if (value == null || value == JSONObject.NULL) {
            return out;
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) {
                Object item = array.opt(i);
                String text = objectUrlOrString(item);
                if (!text.isEmpty()) {
                    out.add(text);
                }
            }
            return out;
        }
        if (value instanceof JSONObject) {
            String url = text((JSONObject) value, "url");
            if (!url.isEmpty()) {
                out.add(url);
            }
            return out;
        }
        String text = value.toString().trim();
        if (!text.isEmpty()) {
            out.add(text);
        }
        return out;
    }

    private static String firstString(Object value) {
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) {
                String text = objectUrlOrString(array.opt(i));
                if (!text.isEmpty()) {
                    return text;
                }
            }
            return "";
        }
        if (value instanceof JSONObject) {
            return text((JSONObject) value, "url");
        }
        return value == null || value == JSONObject.NULL ? "" : value.toString().trim();
    }

    private static String objectUrlOrString(Object item) {
        if (item == null || item == JSONObject.NULL) {
            return "";
        }
        if (item instanceof JSONObject) {
            return text((JSONObject) item, "url");
        }
        return item.toString().trim();
    }

    private static String joinAtlasUrl(String cdnBase, String rawItem) {
        String item = rawItem == null ? "" : rawItem.trim();
        if (item.isEmpty()) {
            return "";
        }
        String lower = item.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return item;
        }
        String base = cdnBase == null ? "" : cdnBase.trim();
        if (base.isEmpty()) {
            return "";
        }
        if (!base.contains("://")) {
            base = "https://" + base;
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        while (item.startsWith("/")) {
            item = item.substring(1);
        }
        return base + "/" + item;
    }

    private static int optInt(JSONObject object, String key, int defaultValue) {
        if (object == null || !object.has(key) || object.isNull(key)) {
            return defaultValue;
        }
        Object value = object.opt(key);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static long optLong(JSONObject object, String key, long defaultValue) {
        if (object == null || !object.has(key) || object.isNull(key)) {
            return defaultValue;
        }
        Object value = object.opt(key);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static boolean isTrue(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0d;
        }
        if (value == null) {
            return false;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        return "true".equals(text) || "1".equals(text);
    }

    /** 真实页面 ext_params.single 为 JSONObject（含 cdnList 等字段），旧夹具为布尔 true。 */
    private static boolean isTruthy(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return false;
        }
        if (value instanceof JSONObject) {
            return ((JSONObject) value).length() > 0;
        }
        if (value instanceof JSONArray) {
            return ((JSONArray) value).length() > 0;
        }
        return isTrue(value);
    }

    private static String text(JSONObject object, String key) {
        if (object == null || !object.has(key) || object.isNull(key)) {
            return "";
        }
        Object value = object.opt(key);
        return value == null || value == JSONObject.NULL ? "" : String.valueOf(value).trim();
    }

    private static String cleanText(String value) {
        if (value == null) {
            return "";
        }
        return CONTROL.matcher(value).replaceAll("").trim();
    }

    private static final class VideoCandidate {
        private final String url;
        private final String codec;
        private final String qualityLabel;
        private final int width;
        private final int height;
        private final long bitrate;

        private VideoCandidate(String url, String codec, String qualityLabel,
                               int width, int height, long bitrate) {
            this.url = url;
            this.codec = codec == null ? "" : codec;
            this.qualityLabel = qualityLabel == null ? "" : qualityLabel;
            this.width = width;
            this.height = height;
            this.bitrate = bitrate;
        }

        private VideoCandidate withUrl(String trustedUrl) {
            return new VideoCandidate(trustedUrl, codec, qualityLabel, width, height, bitrate);
        }
    }
}
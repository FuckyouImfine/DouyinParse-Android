package com.douyinparse.app.cache;

import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.link.KuaishouLink;
import com.douyinparse.app.kuaishou.link.KuaishouLinkResolver;
import com.douyinparse.app.xhs.model.XhsWorkData;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * 缓存链接身份解析（纯本地、不联网）。只依据官方 host 白名单、明确路径/查询参数中的作品 ID
 * 建立身份，禁止相似字符串猜测；短链在未重定向前不生成缓存 Key。
 */
public final class LinkIdentityResolver {

    private static final Pattern DOUYIN_PATH_PATTERN = Pattern.compile(
            "^/(?:video|note|share/video|aweme/detail)/(\\d+)(?:/|$)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DOUYIN_QUERY_PATTERN = Pattern.compile(
            "^(?:video_id|aweme_id|note_id|modal_id)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern XHS_PATH_PATTERN = Pattern.compile(
            "^/(?:explore|discovery/item|search_result)/([A-Za-z0-9_-]+)(?:/|$)",
            Pattern.CASE_INSENSITIVE);

    private LinkIdentityResolver() {
    }

    /** 查询参数、fragment 语义保持不变，仅低层规范化 scheme/host/默认端口与 fragment。 */
    public static String normalizeAlias(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        HttpUrl parsed = HttpUrl.parse(trimmed);
        if (parsed == null) {
            return trimmed;
        }
        return parsed.newBuilder().fragment(null).build().toString();
    }

    /** 基于路由结果生成本地身份（短链不联网，因此 workId 为空）。 */
    public static ParseLinkIdentity fromRoute(PlatformRouteResult route) {
        if (route == null || !route.isSuccess()) {
            return ParseLinkIdentity.of(PlatformType.UNKNOWN, "", "", "", false);
        }
        String alias = normalizeAlias(route.normalizedUrl);
        boolean shortLink = PlatformDetector.requiresRedirectVerification(route);
        String workId = shortLink ? "" : extractWorkId(route.platform, route.normalizedUrl);
        return ParseLinkIdentity.of(route.platform, workId, alias, route.normalizedUrl, shortLink);
    }

    /** 用平台解析结果里的权威作品 ID 建立缓存身份。 */
    public static ParseLinkIdentity fromResult(PlatformType platform, UnifiedParseResult result,
                                               String normalizedUrl, String resolvedUrl) {
        String workId = authoritativeWorkId(platform, result);
        return ParseLinkIdentity.of(platform, workId, normalizeAlias(normalizedUrl),
                resolvedUrl == null ? "" : resolvedUrl, false);
    }

    public static String authoritativeWorkId(PlatformType platform, UnifiedParseResult result) {
        if (result == null || platform == null) {
            return "";
        }
        if (platform == PlatformType.DOUYIN) {
            if (result.douyinAweme == null || result.douyinAweme.awemeId == null) {
                return "";
            }
            return result.douyinAweme.awemeId.trim();
        }
        if (platform == PlatformType.XHS) {
            XhsWorkData data = result.xhsData;
            if (data == null || data.workId == null) {
                return "";
            }
            return data.workId.trim();
        }
        if (platform == PlatformType.KUAISHOU) {
            if (result.kuaishouData == null || result.kuaishouData.workId == null) {
                return "";
            }
            String workId = result.kuaishouData.workId.trim();
            // 快手作品 ID 同时存在纯数字 PC 作品 ID 与 App 分享 token（字母数字混合，8~24 位）。
            return KuaishouLinkResolver.isValidWorkId(workId) ? workId : "";
        }
        return "";
    }

    public static String extractWorkId(PlatformType platform, String url) {
        if (platform == null || url == null || url.trim().isEmpty()) {
            return "";
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        if (parsed == null) {
            return "";
        }
        if (platform == PlatformType.KUAISHOU) {
            KuaishouLink link = KuaishouLinkResolver.parse(parsed);
            if (link == null || link.isShortLink()) {
                return "";
            }
            return link.workId;
        }
        String host = parsed.host().toLowerCase(Locale.ROOT);
        if (PlatformDetector.requiresRedirectVerification(host)) {
            return "";
        }
        List<String> segments = parsed.pathSegments();
        String path = parsed.encodedPath();
        if (platform == PlatformType.DOUYIN) {
            Matcher matcher = DOUYIN_PATH_PATTERN.matcher(path);
            if (matcher.find()) {
                return matcher.group(1);
            }
            for (String name : parsed.queryParameterNames()) {
                if (DOUYIN_QUERY_PATTERN.matcher(name).matches()) {
                    String value = parsed.queryParameter(name);
                    if (value != null && value.matches("^\\d+$")) {
                        return value;
                    }
                }
            }
            return "";
        }
        if (platform == PlatformType.XHS) {
            Matcher matcher = XHS_PATH_PATTERN.matcher(path);
            if (matcher.find()) {
                return matcher.group(1);
            }
            if (segments.size() >= 2 && "discovery".equalsIgnoreCase(segments.get(0))
                    && "item".equalsIgnoreCase(segments.get(1)) && segments.size() >= 3) {
                return segments.get(2);
            }
            return "";
        }
        return "";
    }
}
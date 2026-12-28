package com.douyinparse.app.kuaishou.link;

import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * 快手链接解析器（纯本地，无网络）。
 *
 * 页面作用域 Host 必须精确命中 {@link KuaishouHostPolicy#PAGE_TRUSTED}（8 个精确 host，禁止通配子域）；
 * 媒体/下载作用域只能使用 {@link KuaishouHostPolicy#isMediaTrustedHost(String)}（生产默认空集，fail-closed），两个作用域不存在联合判断。
 */
public final class KuaishouLinkResolver {

    private static final Pattern V_SHORT_PATH = Pattern.compile("^/([A-Za-z0-9_-]{4,32})/?$");
    private static final Pattern F_SHORT_PATH = Pattern.compile("^/f/([A-Za-z0-9_-]{4,32})/?$");
    private static final Pattern DETAIL_PATH = Pattern.compile(
            "^/(short-video|fw/photo)/([A-Za-z0-9]{8,24})/?$");
    private static final Pattern WORK_ID = Pattern.compile("^[A-Za-z0-9]{8,24}$");
    private static final Pattern NUMERIC_WORK_ID = Pattern.compile("^[0-9]{8,24}$");
    private static final Pattern USER_ID = Pattern.compile("^[A-Za-z0-9_-]{4,32}$");
    private static final Pattern DOT_SEGMENT = Pattern.compile("(^|/)(\\.|%2e|\\.\\.|%2e%2e)(/|$)",
            Pattern.CASE_INSENSITIVE);

    private KuaishouLinkResolver() {
    }

    /** 页面作用域精确判断。 */
    public static boolean isKuaishouPageHost(String host) {
        return KuaishouHostPolicy.isPageTrustedHost(host);
    }

    /** 兼容别名：仅页面作用域使用，禁止用于媒体/下载。 */
    public static boolean isKuaishouHost(String host) {
        return isKuaishouPageHost(host);
    }

    /** 媒体/下载作用域精确判断（独立集合，初始为空，永不回退到页面白名单）。 */
    public static boolean isKuaishouMediaTrustedHost(String host) {
        return KuaishouHostPolicy.isMediaTrustedHost(host);
    }

    public static boolean isKuaishouMediaTrustedHost(String host,
                                                     java.util.Set<String> trustedMediaHosts) {
        return KuaishouHostPolicy.isMediaTrustedHost(host, trustedMediaHosts);
    }

    public static KuaishouLink.Result resolve(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.INVALID_URL, "链接为空");
        }
        String trimmed = rawUrl.trim();
        if (!hasSafeRawPath(trimmed)) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.UNSUPPORTED_PATH, "快手链接路径不受支持");
        }
        HttpUrl url = HttpUrl.parse(trimmed);
        if (url == null) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.INVALID_URL, "快手链接格式不正确");
        }
        return resolveHttpUrl(url);
    }

    public static KuaishouLink.Result resolve(HttpUrl url) {
        if (url == null) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.INVALID_URL, "链接为空");
        }
        return resolveHttpUrl(url);
    }

    /** 返回解析结果；失败返回 null，不抛出异常，不泄露原始 query/token。 */
    public static KuaishouLink parse(HttpUrl url) {
        KuaishouLink.Result result = resolve(url);
        return result.isSuccess() ? result.link : null;
    }

    public static boolean isShortLink(HttpUrl url) {
        KuaishouLink link = parse(url);
        return link != null && link.isShortLink();
    }

    public static boolean isDetailLink(HttpUrl url) {
        KuaishouLink link = parse(url);
        return link != null && link.isDetailLink();
    }

    public static boolean isShortLink(PlatformRouteResult route) {
        if (route == null || !route.isSuccess() || route.platform != PlatformType.KUAISHOU) {
            return false;
        }
        KuaishouLink link = parse(HttpUrl.parse(route.normalizedUrl));
        return link != null && link.isShortLink();
    }

    public static boolean isDetailLink(PlatformRouteResult route) {
        if (route == null || !route.isSuccess() || route.platform != PlatformType.KUAISHOU) {
            return false;
        }
        KuaishouLink link = parse(HttpUrl.parse(route.normalizedUrl));
        return link != null && link.isDetailLink();
    }

    /** 作品 ID 合法性：纯数字 PC 作品 ID 或 App 分享页 15~16 位字母数字 token（8~24 位）。 */
    public static boolean isValidWorkId(String workId) {
        return workId != null && WORK_ID.matcher(workId).matches();
    }

    public static String canonicalDetailUrl(String workId) {
        if (workId == null || !WORK_ID.matcher(workId).matches()) {
            return "";
        }
        if (NUMERIC_WORK_ID.matcher(workId).matches()) {
            return "https://www.kuaishou.com/short-video/" + workId;
        }
        // App 分享页 token（字母数字混合）只有 App 分享页地址可用，PC short-video 路径不接受 token。
        return "https://v.m.chenzhongtech.com/fw/photo/" + workId + "?photoId=" + workId;
    }

    private static KuaishouLink.Result resolveHttpUrl(HttpUrl url) {
        if (!"https".equals(url.scheme())) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.UNSUPPORTED_SCHEME,
                    "仅支持 https 快手链接");
        }
        if (!url.username().isEmpty() || !url.password().isEmpty()) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED,
                    "快手链接不支持 userinfo");
        }
        if (url.port() != HttpUrl.defaultPort("https")) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.INVALID_PORT,
                    "快手链接端口不受支持");
        }
        String host = KuaishouHostPolicy.normalizeHost(url.host());
        if (!KuaishouHostPolicy.isPageTrustedHost(host)) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                    PlatformRouteResult.describe(PlatformRouteResult.Error.UNSUPPORTED_HOST));
        }
        String path = url.encodedPath();
        if (!hasSafeEncodedPath(path)) {
            return KuaishouLink.Result.fail(PlatformRouteResult.Error.UNSUPPORTED_PATH,
                    "快手链接路径不受支持");
        }
        String normalized = url.newBuilder().fragment(null).build().toString();
        boolean vHost = "v.kuaishou.com".equals(host) || "v.kuaishou.cn".equals(host);
        boolean rootWebHost = "kuaishou.com".equals(host) || "www.kuaishou.com".equals(host)
                || "kuaishou.cn".equals(host) || "www.kuaishou.cn".equals(host);
        // App 分享页仅允许精确 host：v.m.chenzhongtech.com/.cn（不接受随机落地子域）。
        boolean appHost = KuaishouHostPolicy.isAppLandingHost(host);

        if (vHost) {
            Matcher matcher = V_SHORT_PATH.matcher(path);
            if (!matcher.matches()) {
                return unsupportedPath();
            }
            return KuaishouLink.Result.ok(new KuaishouLink(KuaishouLink.Type.SHORT_V_CODE,
                    "", "", matcher.group(1), normalized, ""));
        }
        if (appHost) {
            return resolveDetail(url, host, path, normalized, KuaishouLink.Type.APP_PHOTO);
        }
        if (rootWebHost) {
            Matcher fMatcher = F_SHORT_PATH.matcher(path);
            if (fMatcher.matches()) {
                return KuaishouLink.Result.ok(new KuaishouLink(KuaishouLink.Type.SHORT_F_CODE,
                        "", "", fMatcher.group(1), normalized, ""));
            }
            Matcher detailMatcher = DETAIL_PATH.matcher(path);
            if (detailMatcher.matches()) {
                String kind = detailMatcher.group(1);
                KuaishouLink.Type type = "short-video".equals(kind)
                        ? KuaishouLink.Type.PC_VIDEO : KuaishouLink.Type.WEB_PHOTO;
                return resolveDetail(url, host, path, normalized, type);
            }
            return unsupportedPath();
        }
        return KuaishouLink.Result.fail(PlatformRouteResult.Error.UNSUPPORTED_HOST,
                PlatformRouteResult.describe(PlatformRouteResult.Error.UNSUPPORTED_HOST));
    }

    private static KuaishouLink.Result resolveDetail(HttpUrl url, String host, String path,
                                                     String normalized, KuaishouLink.Type type) {
        Matcher matcher = DETAIL_PATH.matcher(path);
        if (!matcher.matches()) {
            return unsupportedPath();
        }
        String expectedKind = type == KuaishouLink.Type.PC_VIDEO ? "short-video" : "fw/photo";
        if (!expectedKind.equals(matcher.group(1))) {
            return unsupportedPath();
        }
        String workId = matcher.group(2);
        if (!WORK_ID.matcher(workId).matches()) {
            return unsupportedPath();
        }
        boolean photoLink = type != KuaishouLink.Type.PC_VIDEO;
        if (photoLink) {
            List<String> photoIds = url.queryParameterValues("photoId");
            if (photoIds != null && !photoIds.isEmpty()) {
                for (String value : photoIds) {
                    if (value == null || !workId.equals(value)) {
                        return KuaishouLink.Result.fail(PlatformRouteResult.Error.KUAISHOU_ID_MISMATCH,
                                "快手链接作品 ID 不一致");
                    }
                }
            }
        }
        String authorId = "";
        List<String> userIds = url.queryParameterValues("userId");
        if (userIds != null && !userIds.isEmpty()) {
            for (String value : userIds) {
                if (value == null || !USER_ID.matcher(value).matches()) {
                    return KuaishouLink.Result.fail(PlatformRouteResult.Error.INVALID_URL,
                            "快手 userId 参数格式不正确");
                }
            }
            authorId = userIds.get(0);
        }
        return KuaishouLink.Result.ok(new KuaishouLink(type, workId, authorId, "",
                normalized, canonicalDetailUrl(workId)));
    }

    private static KuaishouLink.Result unsupportedPath() {
        return KuaishouLink.Result.fail(PlatformRouteResult.Error.UNSUPPORTED_PATH,
                "快手链接路径不受支持");
    }

    /**
     * 在 OkHttp 规范化之前检查原始 URI 路径，阻断编码斜杠、反斜杠与点段穿越。
     */
    private static boolean hasSafeRawPath(String rawUrl) {
        try {
            URI uri = new URI(rawUrl);
            String rawPath = uri.getRawPath();
            if (rawPath == null || rawPath.isEmpty()) {
                return false;
            }
            String lower = rawPath.toLowerCase(Locale.ROOT);
            if (lower.contains("%2f") || lower.contains("%5c") || rawPath.contains("\\")
                    || rawPath.contains("//")) {
                return false;
            }
            return !DOT_SEGMENT.matcher(rawPath).find();
        } catch (URISyntaxException | RuntimeException e) {
            return false;
        }
    }

    private static boolean hasSafeEncodedPath(String path) {
        if (path == null || path.isEmpty() || !path.startsWith("/")) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("%2f") || lower.contains("%5c") || path.contains("\\")
                || path.contains("//")) {
            return false;
        }
        return !DOT_SEGMENT.matcher(path).find();
    }
}
package com.douyinparse.app.core.security;

import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * URL 安全校验策略：
 * 1) 从分享文案提取单个候选链接；
 * 2) 只允许 http/https；
 * 3) 拒绝 userinfo（防 douyin.com@evil.com）、非法端口、伪 host；
 * 4) 只依据 URI hostname 判断，绝不从 query 参数里的 URL 推导平台。
 */
public final class UrlValidationPolicy {

    private static final String URL_CHARS =
            "A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%";
    private static final Pattern CANDIDATE_URL = Pattern.compile(
            "(?i)(?:[a-z][a-z0-9+.-]*://[" + URL_CHARS + "]+"
                    + "|(?<![@\\w.-])(?:[a-z0-9-]+\\.)+[a-z]{2,}"
                    + "(?:/[" + URL_CHARS + "]*)?)");
    private static final String TRAILING_PUNCTUATION =
            ".,;:!?，。；：！？、）】》」』)]}\"'…";

    /**
     * 已确认支持 HTTPS 的平台自有域名：App 禁止全局明文 HTTP，但分享文案/短链常见 http:// 形态。
     * 对这些精确白名单域名在解析前升级为 https，既满足 usesCleartextTraffic=false，也不放宽最终域名校验。
     */
    private static final Set<String> HTTPS_UPGRADE_HOSTS = new HashSet<>(Arrays.asList(
            "douyin.com", "www.douyin.com", "m.douyin.com", "v.douyin.com",
            "iesdouyin.com", "www.iesdouyin.com",
            "xiaohongshu.com", "www.xiaohongshu.com", "xhslink.com", "xhslink.cn",
            "kuaishou.com", "www.kuaishou.com", "v.kuaishou.com",
            "kuaishou.cn", "www.kuaishou.cn", "v.kuaishou.cn",
            "v.m.chenzhongtech.com", "v.m.chenzhongtech.cn"));

    private UrlValidationPolicy() {
    }

    public static final class Result {
        public final PlatformRouteResult.Error error;
        public final String candidate;
        public final String normalizedUrl;
        public final String host;
        public final int port;

        private Result(PlatformRouteResult.Error error, String candidate, String normalizedUrl,
                       String host, int port) {
            this.error = error;
            this.candidate = candidate == null ? "" : candidate;
            this.normalizedUrl = normalizedUrl == null ? "" : normalizedUrl;
            this.host = host == null ? "" : host;
            this.port = port;
        }

        public boolean isValid() {
            return error == PlatformRouteResult.Error.OK;
        }

        public String errorCode() {
            return isValid() ? null : error.name();
        }
    }

    /** 校验分享文案/URL。 */
    public static Result validate(CharSequence text) {
        if (text == null || text.toString().trim().isEmpty()) {
            return fail(PlatformRouteResult.Error.EMPTY, null, null, null, -1);
        }
        List<String> candidates = extractCandidates(text.toString());
        if (candidates.isEmpty()) {
            return fail(PlatformRouteResult.Error.INVALID_URL, null, null, null, -1);
        }
        if (candidates.size() > 1) {
            return fail(PlatformRouteResult.Error.MULTIPLE_URLS, candidates.get(0), null, null, -1);
        }
        Result single = validateSingle(candidates.get(0));
        if (!single.isValid()) {
            return single;
        }
        if (containsEmbeddedSecondLink(candidates.get(0))) {
            return fail(PlatformRouteResult.Error.MULTIPLE_URLS, candidates.get(0), null, null, -1);
        }
        return single;
    }

    /**
     * 检测被 URL 字符集吞进单个候选的第二个链接，例如英文逗号/分号连接或 path 中嵌入了
     * 新的 http(s):// URL；这类输入必须按多链接拒绝。
     */
    private static boolean containsEmbeddedSecondLink(String candidate) {
        if (candidate == null) {
            return false;
        }
        String lower = candidate.toLowerCase(Locale.ROOT);
        int first = lower.indexOf("://");
        if (first >= 0) {
            // query 参数值中的嵌套 URL（?url=https://...）不是多链接，交由 host 白名单拒绝；
            // 其余位置（path 内、逗号/分号后）夹带的第二个链接必须按多链接拒绝。
            int searchFrom = first + 1;
            while (searchFrom < lower.length()) {
                int next = lower.indexOf("http://", searchFrom);
                int nextHttps = lower.indexOf("https://", searchFrom);
                if (next < 0 || (nextHttps >= 0 && nextHttps < next)) {
                    next = nextHttps;
                }
                if (next < 0) {
                    break;
                }
                char before = next > 0 ? lower.charAt(next - 1) : ' ';
                boolean queryValue = before == '=' || before == '&' || before == '?';
                if (!queryValue) {
                    return true;
                }
                searchFrom = next + 4;
            }
        }
        // 无 scheme 的候选（如 www.xiaohongshu.com/explore/a;www.xiaohongshu.com/explore/b）
        // 也必须识别英文逗号/分号后的第二个类域名链接。
        String[] segments = candidate.split("[,;，；]");
        if (segments.length > 1) {
            for (int i = 1; i < segments.length; i++) {
                String segment = segments[i].trim();
                if (segment.matches("(?i)^(?:https?://)?(?:[a-z0-9-]+\\.)+[a-z]{2,}.*$")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 用于重定向每一跳的严格校验（必须已经是完整 URL）。 */
    public static Result validateUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return fail(PlatformRouteResult.Error.EMPTY, null, null, null, -1);
        }
        String trimmed = trimTrailingPunctuation(url.trim());
        if (trimmed == null || trimmed.isEmpty()) {
            return fail(PlatformRouteResult.Error.INVALID_URL, null, null, null, -1);
        }
        return validateSingle(trimmed);
    }

    private static Result validateSingle(String candidate) {
        String withScheme = candidate;
        if (!candidate.contains("://")) {
            withScheme = "https://" + candidate;
        }
        URI uri;
        try {
            uri = new URI(withScheme);
        } catch (URISyntaxException e) {
            return fail(PlatformRouteResult.Error.INVALID_URL, candidate, null, null, -1);
        }

        String scheme = uri.getScheme();
        if (scheme == null) {
            return fail(PlatformRouteResult.Error.INVALID_URL, candidate, null, null, -1);
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return fail(PlatformRouteResult.Error.UNSUPPORTED_SCHEME, candidate, null, null, -1);
        }

        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority != null && rawAuthority.contains("@")) {
            return fail(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED, candidate, null, null, -1);
        }
        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            return fail(PlatformRouteResult.Error.USERINFO_NOT_ALLOWED, candidate, null, null, -1);
        }

        // 仅对白名单平台域名做 http -> https 升级；其他 http 目标仍由后续平台白名单/下载策略拒绝。
        if ("http".equals(scheme)) {
            String upgradeHost = uri.getHost();
            if (upgradeHost != null
                    && (HTTPS_UPGRADE_HOSTS.contains(upgradeHost.toLowerCase(Locale.ROOT))
                        || KuaishouHostPolicy.isPageTrustedHost(upgradeHost))) {
                return validateSingle(upgradeToHttps(uri, upgradeHost));
            }
        }

        int port = uri.getPort();
        if (port != -1) {
            boolean validPort = ("http".equals(scheme) && port == 80)
                    || ("https".equals(scheme) && port == 443);
            if (!validPort) {
                return fail(PlatformRouteResult.Error.INVALID_PORT, candidate, null, null, port);
            }
        }

        String host = uri.getHost();
        if (host == null || host.trim().isEmpty()) {
            // Android Uri 对某些带 userinfo/反斜杠的畸形输入会返回空，统一视为非法。
            return fail(PlatformRouteResult.Error.INVALID_URL, candidate, null, null, port);
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".") || host.startsWith(".") || host.contains("..")
                || !host.matches("[a-z0-9.-]+")) {
            return fail(PlatformRouteResult.Error.INVALID_URL, candidate, null, null, port);
        }
        return new Result(PlatformRouteResult.Error.OK, candidate, withScheme, host, port);
    }

    private static String upgradeToHttps(URI uri, String host) {
        StringBuilder out = new StringBuilder("https://").append(host.toLowerCase(Locale.ROOT));
        int port = uri.getPort();
        if (port != -1 && port != 80) {
            out.append(':').append(port);
        }
        if (uri.getRawPath() != null) {
            out.append(uri.getRawPath());
        }
        if (uri.getRawQuery() != null) {
            out.append('?').append(uri.getRawQuery());
        }
        if (uri.getRawFragment() != null) {
            out.append('#').append(uri.getRawFragment());
        }
        return out.toString();
    }

    private static Result fail(PlatformRouteResult.Error error, String candidate,
                               String normalizedUrl, String host, int port) {
        return new Result(error, candidate, normalizedUrl, host, port);
    }

    public static List<String> extractCandidates(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null) {
            return urls;
        }
        Matcher matcher = CANDIDATE_URL.matcher(text);
        while (matcher.find()) {
            String candidate = trimTrailingPunctuation(matcher.group());
            if (candidate != null && !candidate.isEmpty()) {
                urls.add(candidate);
            }
        }
        return urls;
    }

    private static String trimTrailingPunctuation(String url) {
        if (url == null) {
            return null;
        }
        int end = url.length();
        while (end > 0 && TRAILING_PUNCTUATION.indexOf(url.charAt(end - 1)) >= 0) {
            end--;
        }
        return end == 0 ? null : url.substring(0, end);
    }
}
package com.douyinparse.app.core.security;

import com.douyinparse.app.core.platform.PlatformRouteResult;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
        return validateSingle(candidates.get(0));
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
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty() || !host.matches("[a-z0-9.-]+") || host.startsWith(".")
                || host.endsWith(".") || host.contains("..")) {
            return fail(PlatformRouteResult.Error.INVALID_URL, candidate, null, null, port);
        }
        return new Result(PlatformRouteResult.Error.OK, candidate, withScheme, host, port);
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
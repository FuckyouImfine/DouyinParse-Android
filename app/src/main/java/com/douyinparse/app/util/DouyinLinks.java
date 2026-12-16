package com.douyinparse.app.util;

import com.douyinparse.app.R;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 抖音分享链接提取与严格域名白名单校验。 */
public final class DouyinLinks {

    public enum Status {
        VALID,
        EMPTY,
        INVALID,
        NON_DOUYIN,
        MIXED
    }

    private static final Set<String> ALLOWED_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "v.douyin.com",
                    "www.douyin.com",
                    "douyin.com",
                    "m.douyin.com",
                    "www.iesdouyin.com",
                    "iesdouyin.com"
            )));

    private static final String URL_CHARS =
            "A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%";

    /**
     * 优先匹配带协议 URL，其次匹配裸域名。这样 https://example.com/?url=douyin.com
     * 只会被识别为一个候选链接，并按 hostname=example.com 拒绝。
     * 仅匹配 ASCII URL 字符，避免把链接后未加空格的中文文案吞进链接。
     */
    private static final Pattern CANDIDATE_URL = Pattern.compile(
            "(?i)(?:[a-z][a-z0-9+.-]*://[" + URL_CHARS + "]+"
                    + "|(?<![@\\w.-])(?:[a-z0-9-]+\\.)+[a-z]{2,}"
                    + "(?:/[" + URL_CHARS + "]*)?)");

    private static final String TRAILING_PUNCTUATION =
            ".,;:!?，。；：！？、）】》」』)]}\"'…";

    private DouyinLinks() {
    }

    public static final class ValidationResult {
        public final Status status;
        /** 从输入中提取到的原始候选 URL（已去除尾部标点）。 */
        public final String rawUrl;
        /** 补全协议后的规范化 URL，仅在校验通过时有值。 */
        public final String normalizedUrl;
        /** 小写 hostname，用于白名单校验与测试。 */
        public final String host;

        private ValidationResult(Status status, String rawUrl, String normalizedUrl, String host) {
            this.status = status;
            this.rawUrl = rawUrl;
            this.normalizedUrl = normalizedUrl;
            this.host = host;
        }

        public boolean isValid() {
            return status == Status.VALID;
        }

        public int messageRes() {
            switch (status) {
                case VALID:
                    return 0;
                case EMPTY:
                    return R.string.parse_link_empty;
                case NON_DOUYIN:
                    return R.string.parse_link_non_douyin;
                case MIXED:
                    return R.string.parse_link_mixed;
                case INVALID:
                default:
                    return R.string.parse_link_invalid_format;
            }
        }
    }

    /**
     * 统一校验入口：自动剪贴板识别、手动粘贴和解析按钮都必须调用此方法。
     */
    public static ValidationResult validate(CharSequence text) {
        if (text == null || text.toString().trim().isEmpty()) {
            return new ValidationResult(Status.EMPTY, null, null, null);
        }

        String rawText = text.toString();
        List<String> candidates = extractCandidates(rawText);
        if (candidates.isEmpty()) {
            return new ValidationResult(Status.INVALID, null, null, null);
        }
        if (candidates.size() > 1) {
            return new ValidationResult(Status.MIXED, candidates.get(0), null, null);
        }

        String candidate = candidates.get(0);
        String withScheme = candidate;
        if (!candidate.contains("://")) {
            withScheme = "https://" + candidate;
        }

        URI uri;
        try {
            uri = new URI(withScheme);
        } catch (URISyntaxException e) {
            return new ValidationResult(Status.INVALID, candidate, null, null);
        }

        String scheme = uri.getScheme();
        if (scheme == null) {
            return new ValidationResult(Status.INVALID, candidate, null, null);
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return new ValidationResult(Status.INVALID, candidate, null, null);
        }

        String host = uri.getHost();
        if (host == null || host.trim().isEmpty()) {
            return new ValidationResult(Status.INVALID, candidate, null, null);
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty()) {
            return new ValidationResult(Status.INVALID, candidate, null, null);
        }
        if (!ALLOWED_HOSTS.contains(host)) {
            return new ValidationResult(Status.NON_DOUYIN, candidate, null, host);
        }
        return new ValidationResult(Status.VALID, candidate, withScheme, host);
    }

    private static List<String> extractCandidates(String text) {
        List<String> urls = new ArrayList<>();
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

    /** 兼容旧调用：仅返回通过白名单校验的原始候选链接。 */
    public static String extract(CharSequence text) {
        ValidationResult result = validate(text);
        return result.isValid() ? result.rawUrl : null;
    }

    public static boolean containsDouyinLink(CharSequence text) {
        return validate(text).isValid();
    }
}
package com.douyinparse.app.core.platform;

import com.douyinparse.app.core.security.UrlValidationPolicy;
import com.douyinparse.app.kuaishou.link.KuaishouLink;
import com.douyinparse.app.kuaishou.link.KuaishouLinkResolver;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 平台识别器：仅使用明确的官方 hostname 白名单，不支持通配符、后缀包含或 query 参数推断。
 */
public final class PlatformDetector {

    private static final Set<String> DOUYIN_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "douyin.com",
                    "www.douyin.com",
                    "m.douyin.com",
                    "v.douyin.com",
                    "iesdouyin.com",
                    "www.iesdouyin.com"
            )));

    private static final Set<String> XHS_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "xiaohongshu.com",
                    "www.xiaohongshu.com",
                    "xhslink.com",
                    "xhslink.cn"
            )));

    private static final Set<String> DOUYIN_SHORT_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("v.douyin.com")));

    private static final Set<String> XHS_SHORT_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("xhslink.com", "xhslink.cn")));

    private PlatformDetector() {
    }

    public static PlatformRouteResult detect(CharSequence input) {
        UrlValidationPolicy.Result validation = UrlValidationPolicy.validate(input);
        return map(validation, input == null ? "" : input.toString());
    }

    /** 仅用于已经是单个完整 URL 的重定向目标。 */
    public static PlatformRouteResult detectDirect(String url) {
        UrlValidationPolicy.Result validation = UrlValidationPolicy.validateUrl(url);
        return map(validation, url == null ? "" : url);
    }

    private static PlatformRouteResult map(UrlValidationPolicy.Result validation, String original) {
        if (!validation.isValid()) {
            return PlatformRouteResult.failure(PlatformType.UNKNOWN, original,
                    validation.normalizedUrl, validation.host, validation.error,
                    PlatformRouteResult.describe(validation.error));
        }
        String host = validation.host;
        PlatformType platform = PlatformType.UNKNOWN;
        if (DOUYIN_HOSTS.contains(host)) {
            platform = PlatformType.DOUYIN;
        } else if (XHS_HOSTS.contains(host)) {
            platform = PlatformType.XHS;
        } else if (KuaishouHostPolicy.isPageTrustedHost(host)) {
            platform = PlatformType.KUAISHOU;
        }
        if (platform == PlatformType.UNKNOWN) {
            return PlatformRouteResult.failure(PlatformType.UNKNOWN, original,
                    validation.normalizedUrl, host, PlatformRouteResult.Error.UNSUPPORTED_HOST,
                    PlatformRouteResult.describe(PlatformRouteResult.Error.UNSUPPORTED_HOST));
        }
        if (platform == PlatformType.KUAISHOU) {
            KuaishouLink.Result link = KuaishouLinkResolver.resolve(validation.normalizedUrl);
            if (!link.isSuccess()) {
                return PlatformRouteResult.failure(PlatformType.KUAISHOU, original,
                        validation.normalizedUrl, host, link.error, link.message);
            }
        }
        return PlatformRouteResult.ok(platform, original, validation.normalizedUrl, host);
    }

    /** 短链接 host 必须经过安全重定向验证（每一跳重新识别平台）。 */
    public static boolean requiresRedirectVerification(String host) {
        return host != null && (DOUYIN_SHORT_HOSTS.contains(host) || XHS_SHORT_HOSTS.contains(host));
    }

    /**
     * route-aware 短链判断：快手只有页面作用域下经 {@link KuaishouLinkResolver} 确认的短链才需要重定向，
     * 直接详情链接不额外发起重复请求。
     */
    public static boolean requiresRedirectVerification(PlatformRouteResult route) {
        if (route == null || !route.isSuccess()) {
            return false;
        }
        if (route.platform == PlatformType.KUAISHOU) {
            return KuaishouLinkResolver.isShortLink(route);
        }
        return requiresRedirectVerification(route.host);
    }

    /** 快手页面作用域精确 Host 判断（不得用于媒体/下载放行）。 */
    public static boolean isKuaishouPageTrustedHost(String host) {
        return KuaishouHostPolicy.isPageTrustedHost(host);
    }

    /** 快手媒体/下载作用域精确 Host 判断（初始为空，不得回退到页面白名单）。 */
    public static boolean isKuaishouMediaTrustedHost(String host) {
        return KuaishouHostPolicy.isMediaTrustedHost(host);
    }

    public static Set<String> douyinHosts() {
        return DOUYIN_HOSTS;
    }

    public static Set<String> xhsHosts() {
        return XHS_HOSTS;
    }
}
package com.douyinparse.app.download;

import com.douyinparse.app.core.platform.PlatformType;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

import okhttp3.HttpUrl;

/**
 * 下载域名白名单与逐跳重定向策略。
 * - 每一跳都必须仍是当前平台的可信域名；
 * - 拒绝非 http/https、userinfo、非默认端口；
 * - 仅平台自有域名携带 Referer，CDN 域名不携带平台 Referer。
 */
public final class DownloadRedirectPolicy {

    public static final int MAX_REDIRECTS = 5;

    private static final String[] DOUYIN_TRUSTED = {
            "douyin.com", "iesdouyin.com", "douyinvod.com", "douyinpic.com",
            "bytecdn.cn", "byteimg.com", "snssdk.com", "amemv.com",
            "zjcdn.com", "ibytedtos.com", "pstatp.com", "ixigua.com"
    };

    private static final String[] XHS_TRUSTED = {
            "xiaohongshu.com", "xhslink.com", "xhslink.cn", "xhscdn.com"
    };

    private static final String[] DOUYIN_PLATFORM = {"douyin.com", "iesdouyin.com"};
    private static final String[] XHS_PLATFORM = {"xiaohongshu.com"};

    private DownloadRedirectPolicy() {
    }

    public static HttpUrl validateInitial(String url, PlatformType platform) throws IOException {
        if (url == null || url.trim().isEmpty()) {
            throw new IOException("下载地址为空");
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        if (parsed == null) {
            throw new IOException("非法下载地址");
        }
        parsed = upgradeToHttpsIfTrusted(parsed, platform);
        validate(parsed, platform, "初始地址");
        return parsed;
    }

    public static HttpUrl resolveRedirect(HttpUrl current, String location, PlatformType platform)
            throws IOException {
        if (location == null || location.trim().isEmpty()) {
            throw new IOException("重定向缺少 Location");
        }
        HttpUrl next = current.resolve(location.trim());
        if (next == null) {
            throw new IOException("非法重定向目标");
        }
        next = upgradeToHttpsIfTrusted(next, platform);
        validate(next, platform, "重定向目标");
        return next;
    }

    /**
     * 逐跳解析并检测循环：next 已在 visited 中出现时直接失败关闭（REDIRECT_LOOP）。
     * visited 由调用方在首跳前放入初始 URL。
     */
    public static HttpUrl resolveRedirect(HttpUrl current, String location, PlatformType platform,
                                          Set<String> visited) throws IOException {
        HttpUrl next = resolveRedirect(current, location, platform);
        if (visited != null && !visited.add(next.toString())) {
            throw new IOException("REDIRECT_LOOP: 下载重定向出现循环");
        }
        return next;
    }

    /**
     * 已确认可信域名支持 HTTPS：http 默认端口（80/缺省）升级为 https，避免依赖全局明文流量；
     * 显式非 80 端口不升级，由 validate 以非 https/非法端口拒绝。
     */
    private static HttpUrl upgradeToHttpsIfTrusted(HttpUrl url, PlatformType platform) {
        if (!"http".equals(url.scheme()) || url.port() != 80) {
            return url;
        }
        if (!isTrusted(platform, normalize(url.host()))) {
            return url;
        }
        return url.newBuilder().scheme("https").port(443).build();
    }

    public static void validate(HttpUrl url, PlatformType platform, String stage) throws IOException {
        if (!"https".equals(url.scheme())) {
            throw new IOException(stage + "仅支持 https（禁止明文 HTTP）");
        }
        if (url.username() != null && !url.username().isEmpty()
                || url.password() != null && !url.password().isEmpty()) {
            throw new IOException(stage + "禁止 userinfo");
        }
        int defaultPort = "https".equals(url.scheme()) ? 443 : 80;
        if (url.port() != defaultPort) {
            throw new IOException(stage + "仅允许默认端口");
        }
        String host = normalize(url.host());
        if (!isTrusted(platform, host)) {
            throw new IOException(stage + "不在平台可信域名白名单: " + host);
        }
    }

    public static boolean isTrusted(PlatformType platform, String host) {
        String normalized = normalize(host);
        if (platform == PlatformType.XHS) {
            return matchesSuffix(normalized, XHS_TRUSTED);
        }
        if (platform == PlatformType.DOUYIN) {
            return matchesSuffix(normalized, DOUYIN_TRUSTED);
        }
        return false;
    }

    /** 只有平台自有域名才允许附带平台 Referer；CDN 域名不发送平台 Referer。 */
    public static boolean isPlatformOwnedHost(PlatformType platform, String host) {
        String normalized = normalize(host);
        if (platform == PlatformType.XHS) {
            return matchesSuffix(normalized, XHS_PLATFORM);
        }
        if (platform == PlatformType.DOUYIN) {
            return matchesSuffix(normalized, DOUYIN_PLATFORM);
        }
        return false;
    }

    public static String userAgent(PlatformType platform) {
        if (platform == PlatformType.XHS) {
            return "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36";
        }
        return com.douyinparse.app.core.DouyinApi.UA;
    }

    public static String referer(PlatformType platform) {
        return platform == PlatformType.XHS
                ? "https://www.xiaohongshu.com/" : "https://www.douyin.com/";
    }

    private static boolean matchesSuffix(String host, String[] suffixes) {
        for (String suffix : suffixes) {
            if (host.equals(suffix) || host.endsWith("." + suffix)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String host) {
        String value = host == null ? "" : host.toLowerCase(Locale.ROOT);
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }
}
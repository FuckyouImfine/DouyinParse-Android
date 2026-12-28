package com.douyinparse.app.download;

import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlCheck;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlStatus;

import java.io.IOException;
import java.util.Set;

import okhttp3.HttpUrl;

/**
 * 下载域名白名单与逐跳重定向策略。
 * - 每一跳都必须仍是当前平台的可信域名；
 * - 拒绝非 http/https、userinfo、非默认端口、尾随点及非法规范化 host；
 * - 快手统一复用 {@link KuaishouHostPolicy#checkMediaUrl(String, MediaPurpose)} 与生产不可变策略快照，
 *   按视频/图片用途精确校验 Host 与安全路径，禁止页面白名单、后缀推导与跨用途放行；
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
        return validateInitial(url, platform, null);
    }

    /**
     * 快手下载必须传入任务真实用途（视频/图片）；旧无用途入口对快手 fail-closed，
     * 避免视频 Host 与图片 Host 相互越权。
     */
    public static HttpUrl validateInitial(String url, PlatformType platform, MediaPurpose purpose)
            throws IOException {
        if (url == null || url.trim().isEmpty()) {
            throw new IOException("下载地址为空");
        }
        if (platform == PlatformType.KUAISHOU) {
            // 必须先用原始字符串做与解析器/缓存相同的安全路径校验，不能让 HttpUrl 先规范化掉点段。
            HttpUrl rawTrusted = validateKuaishouRaw(url.trim(), purpose, "初始地址");
            if (rawTrusted != null) {
                return rawTrusted;
            }
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        if (parsed == null) {
            throw new IOException("非法下载地址");
        }
        if (platform == PlatformType.KUAISHOU) {
            return validateKuaishou(parsed, purpose, "初始地址");
        }
        parsed = upgradeToHttpsIfTrusted(parsed, platform, purpose);
        validate(parsed, platform, "初始地址", purpose);
        return parsed;
    }

    public static HttpUrl resolveRedirect(HttpUrl current, String location, PlatformType platform)
            throws IOException {
        return resolveRedirect(current, location, platform, (MediaPurpose) null);
    }

    public static HttpUrl resolveRedirect(HttpUrl current, String location, PlatformType platform,
                                          MediaPurpose purpose) throws IOException {
        if (current == null) {
            throw new IOException("当前下载地址为空");
        }
        if (location == null || location.trim().isEmpty()) {
            throw new IOException("重定向缺少 Location");
        }
        String target = location.trim();
        if (platform == PlatformType.KUAISHOU) {
            if (target.contains("://")) {
                // 绝对 Location 先在原始字符串上校验，禁止编码点段先被 HttpUrl 规范化绕过。
                return validateKuaishouRaw(target, purpose,
                        target.toLowerCase(java.util.Locale.ROOT).startsWith("https://")
                                ? "重定向目标" : "重定向目标");
            }
            if (purpose == null) {
                throw new IOException("重定向目标缺少快手媒体用途，拒绝放行");
            }
            if (!KuaishouHostPolicy.isSafeRelativeMediaLocation(target)) {
                throw new IOException("重定向目标不符合安全要求（非法相对路径或编码）");
            }
        }
        HttpUrl next = current.resolve(target);
        if (next == null) {
            throw new IOException("非法重定向目标");
        }
        if (platform == PlatformType.KUAISHOU) {
            return validateKuaishou(next, purpose, "重定向目标");
        }
        next = upgradeToHttpsIfTrusted(next, platform, purpose);
        validate(next, platform, "重定向目标", purpose);
        return next;
    }

    /**
     * 逐跳解析并检测循环：next 已在 visited 中出现时直接失败关闭（REDIRECT_LOOP）。
     * visited 由调用方在首跳前放入初始 URL。
     */
    public static HttpUrl resolveRedirect(HttpUrl current, String location, PlatformType platform,
                                          Set<String> visited) throws IOException {
        return resolveRedirect(current, location, platform, visited, (MediaPurpose) null);
    }

    public static HttpUrl resolveRedirect(HttpUrl current, String location, PlatformType platform,
                                          Set<String> visited, MediaPurpose purpose)
            throws IOException {
        HttpUrl next = resolveRedirect(current, location, platform, purpose);
        if (visited != null && !visited.add(next.toString())) {
            throw new IOException("REDIRECT_LOOP: 下载重定向出现循环");
        }
        return next;
    }

    /**
     * 已确认可信域名支持 HTTPS：http 默认端口（80/缺省）升级为 https，避免依赖全局明文流量；
     * 显式非 80 端口不升级，由 validate 以非 https/非法端口拒绝。快手不走升级路径，必须直接 HTTPS。
     */
    private static HttpUrl upgradeToHttpsIfTrusted(HttpUrl url, PlatformType platform,
                                                   MediaPurpose purpose) {
        if (!"http".equals(url.scheme()) || url.port() != 80) {
            return url;
        }
        if (!isTrusted(platform, normalize(url.host()), purpose)) {
            return url;
        }
        return url.newBuilder().scheme("https").port(443).build();
    }

    public static void validate(HttpUrl url, PlatformType platform, String stage) throws IOException {
        validate(url, platform, stage, null);
    }

    public static void validate(HttpUrl url, PlatformType platform, String stage,
                                MediaPurpose purpose) throws IOException {
        if (url == null) {
            throw new IOException(stage + "为空");
        }
        if (platform == PlatformType.KUAISHOU) {
            validateKuaishou(url, purpose, stage);
            return;
        }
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
        if (!isTrusted(platform, host, purpose)) {
            throw new IOException(stage + "不在平台可信域名白名单: " + host);
        }
    }

    private static HttpUrl validateKuaishou(HttpUrl url, MediaPurpose purpose, String stage)
            throws IOException {
        if (purpose == null) {
            throw new IOException(stage + "缺少快手媒体用途，拒绝放行");
        }
        return validateKuaishouRaw(url.toString(), purpose, stage);
    }

    private static HttpUrl validateKuaishouRaw(String rawUrl, MediaPurpose purpose, String stage)
            throws IOException {
        if (purpose == null) {
            throw new IOException(stage + "缺少快手媒体用途，拒绝放行");
        }
        MediaUrlCheck check = KuaishouHostPolicy.checkMediaUrl(rawUrl, purpose);
        if (check.status == MediaUrlStatus.INVALID) {
            throw new IOException(stage + "不符合安全要求（仅限 HTTPS、默认端口、无 userinfo、"
                    + "安全路径与精确可信 Host）");
        }
        if (check.status != MediaUrlStatus.TRUSTED) {
            String host = "";
            try {
                HttpUrl parsed = HttpUrl.parse(rawUrl);
                host = parsed == null ? "" : normalize(parsed.host());
            } catch (RuntimeException ignored) {
            }
            throw new IOException(stage + "不在平台可信域名白名单: " + host);
        }
        HttpUrl trusted = HttpUrl.parse(check.url);
        if (trusted == null) {
            throw new IOException(stage + "不是合法下载地址");
        }
        return trusted;
    }

    public static boolean isTrusted(PlatformType platform, String host) {
        return isTrusted(platform, host, null);
    }

    public static boolean isTrusted(PlatformType platform, String host, MediaPurpose purpose) {
        String normalized = normalize(host);
        if (normalized.isEmpty()) {
            return false;
        }
        if (platform == PlatformType.KUAISHOU) {
            // 快手只认用途明确的独立精确媒体信任集合；无用途调用 fail-closed。
            return purpose != null
                    && KuaishouHostPolicy.isMediaTrustedHost(normalized, purpose);
        }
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
        if (normalized.isEmpty()) {
            return false;
        }
        if (platform == PlatformType.KUAISHOU) {
            // 仅页面作用域精确判断；只影响是否允许携带 Referer，不构成媒体/下载放行依据。
            return KuaishouHostPolicy.isPageTrustedHost(normalized);
        }
        if (platform == PlatformType.XHS) {
            return matchesSuffix(normalized, XHS_PLATFORM);
        }
        if (platform == PlatformType.DOUYIN) {
            return matchesSuffix(normalized, DOUYIN_PLATFORM);
        }
        return false;
    }

    public static String userAgent(PlatformType platform) {
        return UnifiedUserAgent.VALUE;
    }

    public static String referer(PlatformType platform) {
        if (platform == PlatformType.KUAISHOU) {
            return "https://www.kuaishou.com/";
        }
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

    /**
     * 与媒体策略统一使用同一 Host 规范化：大小写归一，但拒绝尾随点、前后点、连续点、
     * 非法字符与 IPv4 字面量；不再静默去掉尾随点（修复 D-01）。
     */
    private static String normalize(String host) {
        return KuaishouHostPolicy.normalizeHost(host);
    }
}
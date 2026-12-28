package com.douyinparse.app.kuaishou.security;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * 快手 Host 信任策略（作用域分离，fail-closed）。
 *
 * - 页面信任：仅 {@link #PAGE_TRUSTED} 的 8 个精确 host，不做任何子域通配。
 *   只用于输入识别、短链每跳重定向、页面 GET、页面内重定向与页面 Referer。
 * - 媒体信任：按真实用途分为视频、图片、封面三个精确 Host 集合；生产集合只包含
 *   经真实样本及 HTTP 验证的精确 Host，禁止通配符、后缀推导或自动继承页面/候选 Host。
 * - 解析、缓存、下载统一复用 {@link #checkMediaUrl(String, MediaPurpose, MediaPolicySnapshot)}
 *   与 {@link #PRODUCTION_MEDIA_POLICY}，避免各模块维护不一致的白名单或路径校验。
 */
public final class KuaishouHostPolicy {

    /** 媒体 URL 的真实用途。 */
    public enum MediaPurpose {
        VIDEO,
        IMAGE,
        COVER
    }

    public enum MediaUrlStatus {
        INVALID,
        UNTRUSTED,
        TRUSTED
    }

    /** 共享媒体 URL 校验结果：只返回规范化后的 URL，不返回原始未校验文本。 */
    public static final class MediaUrlCheck {
        public final MediaUrlStatus status;
        public final String url;

        private MediaUrlCheck(MediaUrlStatus status, String url) {
            this.status = status;
            this.url = url == null ? "" : url;
        }

        public boolean isTrusted() {
            return status == MediaUrlStatus.TRUSTED;
        }

        private static MediaUrlCheck invalid() {
            return new MediaUrlCheck(MediaUrlStatus.INVALID, "");
        }

        private static MediaUrlCheck untrusted() {
            return new MediaUrlCheck(MediaUrlStatus.UNTRUSTED, "");
        }

        private static MediaUrlCheck trusted(String url) {
            return new MediaUrlCheck(MediaUrlStatus.TRUSTED, url);
        }
    }

    /** 调用方在候选列表中已确认所有候选均不可信时使用；不会伪造 TRUSTED 结果。 */
    public static MediaUrlCheck untrustedResult() {
        return MediaUrlCheck.untrusted();
    }

    /** 调用方在候选列表为空或无合法候选时使用；不会伪造 TRUSTED 结果。 */
    public static MediaUrlCheck invalidResult() {
        return MediaUrlCheck.invalid();
    }

    /**
     * 完整的不可变媒体策略快照。解析、缓存、下载在单次操作中持有同一个实例，
     * 不读取可变静态集合；后续如果引入远程清单，也只需整体原子替换快照引用。
     */
    public static final class MediaPolicySnapshot {
        private final Set<String> videoHosts;
        private final Set<String> imageHosts;
        private final Set<String> coverHosts;

        public MediaPolicySnapshot(Set<String> videoHosts,
                                   Set<String> imageHosts,
                                   Set<String> coverHosts) {
            this.videoHosts = normalizeHostSet(videoHosts);
            this.imageHosts = normalizeHostSet(imageHosts);
            this.coverHosts = normalizeHostSet(coverHosts);
        }

        /** 仅供测试显式注入精确集合：同一集合同时用于三种用途，生产不得使用。 */
        public static MediaPolicySnapshot uniform(Set<String> hosts) {
            Set<String> copy = normalizeHostSet(hosts);
            return new MediaPolicySnapshot(copy, copy, copy);
        }

        public Set<String> hostsFor(MediaPurpose purpose) {
            if (purpose == MediaPurpose.VIDEO) {
                return videoHosts;
            }
            if (purpose == MediaPurpose.IMAGE) {
                return imageHosts;
            }
            if (purpose == MediaPurpose.COVER) {
                return coverHosts;
            }
            return Collections.emptySet();
        }

        public boolean isTrusted(MediaPurpose purpose, String host) {
            String normalized = normalizeHost(host);
            if (normalized.isEmpty() || purpose == null || CDN_CANDIDATES.contains(normalized)) {
                return false;
            }
            return hostsFor(purpose).contains(normalized);
        }
    }

    /** 页面作用域精确白名单（8 个 host）。 */
    public static final Set<String> PAGE_TRUSTED = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "kuaishou.com",
                    "www.kuaishou.com",
                    "v.kuaishou.com",
                    "kuaishou.cn",
                    "www.kuaishou.cn",
                    "v.kuaishou.cn",
                    "v.m.chenzhongtech.com",
                    "v.m.chenzhongtech.cn"
            )));

    /**
     * 视频媒体精确 Host（真实两例视频样本的 photoUrl/photoH265Url 主链及 backupUrl 备用链，
     * 均已取得 HTTP 206 video/mp4 证据）。不做任何通配或父域推导。
     */
    public static final Set<String> VIDEO_MEDIA_TRUSTED = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com",
                    "k0u3by39ycy16zw240ex964xea00x71bxx16z.djvod.ndcimgs.com",
                    "v1.kwaicdn.com",
                    "v23-3.kwaicdn.com"
            )));

    /**
     * 图片媒体精确 Host（真实单图样本与真实 HORIZONTAL_ATLAS 图集样本的 cdn 数组
     * 均只包含 p2.a.yximgs.com / p23.a.yximgs.com，且已有 HTTP 206 image/jpeg 证据）。
     * 图集每张图片的 cdn 候选仍按当前策略逐个精确校验，未命中时 fail-closed。
     */
    public static final Set<String> IMAGE_MEDIA_TRUSTED = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "p2.a.yximgs.com",
                    "p23.a.yximgs.com"
            )));

    /** 封面精确 Host（真实视频封面 HTTP 206 image/jpeg 证据；与视频媒体集合分离）。 */
    public static final Set<String> COVER_MEDIA_TRUSTED = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "p2.a.yximgs.com",
                    "p23.a.yximgs.com"
            )));

    /**
     * 生产媒体策略唯一快照。解析、缓存、下载统一使用该不可变实例。
     */
    public static final MediaPolicySnapshot PRODUCTION_MEDIA_POLICY = new MediaPolicySnapshot(
            VIDEO_MEDIA_TRUSTED, IMAGE_MEDIA_TRUSTED, COVER_MEDIA_TRUSTED);

    /**
     * 兼容旧接口的精确 Host 并集，仅供只读诊断/兼容测试，不得用于按用途放行判断。
     * 生产解析、缓存、下载必须使用 {@link #PRODUCTION_MEDIA_POLICY} 与用途参数。
     */
    public static final Set<String> MEDIA_TRUSTED = Collections.unmodifiableSet(
            unionHosts(VIDEO_MEDIA_TRUSTED, IMAGE_MEDIA_TRUSTED, COVER_MEDIA_TRUSTED));

    /** 候选 CDN 根域：只用于协议核对，绝不作为生产放行依据。 */
    public static final Set<String> CDN_CANDIDATES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "kwimgs.com",
                    "yximgs.com",
                    "kwaicdn.com"
            )));

    private static final Pattern DOT_SEGMENT = Pattern.compile(
            "(^|/)(\\.|%2e|\\.\\.|%2e%2e)(/|$)", Pattern.CASE_INSENSITIVE);

    private KuaishouHostPolicy() {
    }

    public static MediaPolicySnapshot productionMediaPolicy() {
        return PRODUCTION_MEDIA_POLICY;
    }

    /** 测试或显式精确配置构造完整快照（统一写入三个用途）。 */
    public static MediaPolicySnapshot mediaPolicyForHosts(Set<String> hosts) {
        return MediaPolicySnapshot.uniform(hosts);
    }

    /** 返回某用途的精确 Host 集合（只读）。 */
    public static Set<String> trustedHostsFor(MediaPurpose purpose) {
        return PRODUCTION_MEDIA_POLICY.hostsFor(purpose);
    }

    /** 是否为 App 分享页精确 host（仅 v.m.chenzhongtech.com/.cn，不接受随机落地子域）。 */
    public static boolean isAppLandingHost(String host) {
        String normalized = normalizeHost(host);
        return "v.m.chenzhongtech.com".equals(normalized)
                || "v.m.chenzhongtech.cn".equals(normalized);
    }

    /** 页面作用域判断：仅 8 个精确 host，fail-closed。 */
    public static boolean isPageTrustedHost(String host) {
        String normalized = normalizeHost(host);
        return !normalized.isEmpty() && PAGE_TRUSTED.contains(normalized);
    }

    /**
     * 不带用途的兼容判断：仅检查三个生产集合的并集，无法区分视频/图片用途。
     * 仅用于兼容旧诊断；生产解析、缓存、下载必须调用带 {@link MediaPurpose} 的重载。
     */
    public static boolean isMediaTrustedHost(String host) {
        return isMediaTrustedHost(host, MEDIA_TRUSTED);
    }

    /** 用途明确的媒体/下载作用域判断（生产快照）。 */
    public static boolean isMediaTrustedHost(String host, MediaPurpose purpose) {
        return PRODUCTION_MEDIA_POLICY.isTrusted(purpose, host);
    }

    /** 用途明确的快照判断（命名区分旧 Set 重载，避免 null 歧义）。 */
    public static boolean isMediaTrustedHostInSnapshot(String host, MediaPurpose purpose,
                                                       MediaPolicySnapshot snapshot) {
        return snapshot != null && snapshot.isTrusted(purpose, host);
    }

    /**
     * 使用显式媒体信任集合判断（供旧测试注入依赖使用）。
     * 集合内只做精确相等匹配，不支持任何通配符、子域推导或内置后缀规则。
     */
    public static boolean isMediaTrustedHost(String host, Set<String> trustedMediaHosts) {
        String normalized = normalizeHost(host);
        if (normalized.isEmpty() || trustedMediaHosts == null || trustedMediaHosts.isEmpty()) {
            return false;
        }
        if (CDN_CANDIDATES.contains(normalized)) {
            return false;
        }
        for (String trusted : trustedMediaHosts) {
            if (normalized.equals(normalizeHost(trusted))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 统一媒体 URL 校验入口（生产快照）：HTTPS、无 userinfo、默认端口、安全路径、精确用途 Host。
     * 解析器、缓存校验器、下载重定向策略都必须复用本方法。
     */
    public static MediaUrlCheck checkMediaUrl(String raw, MediaPurpose purpose) {
        return checkMediaUrl(raw, purpose, PRODUCTION_MEDIA_POLICY);
    }

    public static MediaUrlCheck checkMediaUrl(String raw, MediaPurpose purpose,
                                              MediaPolicySnapshot snapshot) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty() || !hasAsciiAuthority(trimmed)
                || !isSafeMediaPath(trimmed)) {
            return MediaUrlCheck.invalid();
        }
        HttpUrl parsed = HttpUrl.parse(trimmed);
        if (parsed == null || !"https".equals(parsed.scheme())
                || !parsed.username().isEmpty() || !parsed.password().isEmpty()
                || parsed.fragment() != null
                || parsed.port() != HttpUrl.defaultPort("https")) {
            return MediaUrlCheck.invalid();
        }
        String host = normalizeHost(parsed.host());
        if (host.isEmpty()) {
            return MediaUrlCheck.invalid();
        }
        if (snapshot == null || !snapshot.isTrusted(purpose, host)) {
            return MediaUrlCheck.untrusted();
        }
        return MediaUrlCheck.trusted(parsed.toString());
    }

    /** 路径安全边界：禁止编码斜杠/反斜杠、反斜杠、重复斜杠和点段穿越。 */
    public static boolean isSafeMediaPath(String rawUrl) {
        try {
            URI uri = new URI(rawUrl);
            String rawPath = uri.getRawPath();
            if (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) {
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

    /** 相对重定向 Location 的原始路径安全检查（在 HttpUrl 规范化点段前执行）。 */
    public static boolean isSafeRelativeMediaLocation(String location) {
        if (location == null) {
            return false;
        }
        String target = location.trim();
        if (target.isEmpty() || target.startsWith("//")
                || target.contains("://") || target.contains("\\")) {
            return false;
        }
        int cut = target.length();
        int query = target.indexOf('?');
        if (query >= 0) {
            cut = Math.min(cut, query);
        }
        int fragment = target.indexOf('#');
        if (fragment >= 0) {
            cut = Math.min(cut, fragment);
        }
        String rawPath = target.substring(0, cut);
        if (rawPath.isEmpty()) {
            return false;
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")
                || rawPath.contains("//")) {
            return false;
        }
        for (String segment : rawPath.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    /** 拒绝原始 authority 中的非 ASCII 字符（全角点/Unicode IDN 不得被静默规范化成可信 Host）。 */
    private static boolean hasAsciiAuthority(String rawUrl) {
        int scheme = rawUrl.indexOf("://");
        if (scheme < 0) {
            return false;
        }
        int start = scheme + 3;
        int end = rawUrl.length();
        for (int i = start; i < end; i++) {
            char c = rawUrl.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
            if (c > 0x7f) {
                return false;
            }
        }
        return end > start;
    }

    /**
     * Host 规范化：只做小写转换；空值、前后空白、尾点、IP 字面量一律不视为可信。
     */
    public static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.endsWith(".") || value.startsWith(".")
                || value.contains("..") || !value.matches("[a-z0-9.-]+")
                || value.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return "";
        }
        return value;
    }

    private static Set<String> normalizeHostSet(Set<String> source) {
        Set<String> normalized = new LinkedHashSet<>();
        if (source == null) {
            return Collections.unmodifiableSet(normalized);
        }
        for (String host : source) {
            String value = normalizeHost(host);
            if (!value.isEmpty()) {
                normalized.add(value);
            }
        }
        return Collections.unmodifiableSet(normalized);
    }

    @SafeVarargs
    private static Set<String> unionHosts(Set<String>... sets) {
        Set<String> union = new HashSet<>();
        if (sets != null) {
            for (Set<String> set : sets) {
                if (set != null) {
                    union.addAll(set);
                }
            }
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(union));
    }
}
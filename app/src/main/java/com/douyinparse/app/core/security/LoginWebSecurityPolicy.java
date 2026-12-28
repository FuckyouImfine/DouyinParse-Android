package com.douyinparse.app.core.security;

import android.net.Uri;
import android.webkit.WebSettings;

import com.douyinparse.app.core.platform.PlatformType;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 登录 WebView 统一 URL 安全策略（SEC-03）。
 *
 * - 主框架只允许各平台明确官方 Host 的 HTTPS 页面（无通配符、无 userinfo、默认 443 端口）；
 * - 非 http/https（含 intent://、snssdk1128://、javascript:、file:、content:、data:）一律拒绝，
 *   不解析 Intent，也不启动任意 scheme 的外部 Activity；
 * - 抖音短信模式下的外部 http/https 仅允许交给系统浏览器打开，扫码模式直接阻止；
 * - 日志诊断只输出 scheme + host，不输出完整 URI、路径、查询参数、fragment 或 userinfo。
 */
public final class LoginWebSecurityPolicy {

    public enum Action {
        ALLOW_IN_WEBVIEW,
        OPEN_EXTERNAL,
        BLOCK
    }

    private static final Set<String> DOUYIN_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "douyin.com",
                    "www.douyin.com",
                    "m.douyin.com",
                    "sso.douyin.com",
                    "passport.douyin.com",
                    "iesdouyin.com",
                    "www.iesdouyin.com"
            )));

    private static final Set<String> XHS_HOSTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "xiaohongshu.com",
                    "www.xiaohongshu.com",
                    "login.xiaohongshu.com"
            )));

    private LoginWebSecurityPolicy() {
    }

    public static Set<String> allowedHosts(PlatformType platform) {
        if (platform == PlatformType.DOUYIN) {
            return DOUYIN_HOSTS;
        }
        if (platform == PlatformType.XHS) {
            return XHS_HOSTS;
        }
        return Collections.emptySet();
    }

    public static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        return host.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isAllowedMainFrameHost(PlatformType platform, String host) {
        String normalized = normalizeHost(host);
        if (normalized.isEmpty() || normalized.endsWith(".")) {
            return false;
        }
        return allowedHosts(platform).contains(normalized);
    }

    private static boolean isDefaultHttpsPort(Uri uri) {
        int port = uri.getPort();
        return port == -1 || port == 443;
    }

    public static boolean isAllowedMainFrameUri(PlatformType platform, Uri uri) {
        if (uri == null) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getUserInfo() != null) {
            return false;
        }
        return isAllowedMainFrameHost(platform, uri.getHost()) && isDefaultHttpsPort(uri);
    }

    public static boolean isAllowedMainFrameUrl(PlatformType platform, String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        try {
            return isAllowedMainFrameUri(platform, Uri.parse(url));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static Action decide(PlatformType platform, Uri uri, boolean qrMode) {
        if (uri == null || platform == null) {
            return Action.BLOCK;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            // intent、snssdk1128、javascript、file、content、data 等一律拒绝。
            return Action.BLOCK;
        }
        if (uri.getUserInfo() != null) {
            return Action.BLOCK;
        }
        if (isAllowedMainFrameUri(platform, uri)) {
            return Action.ALLOW_IN_WEBVIEW;
        }
        if (platform == PlatformType.XHS) {
            return Action.BLOCK;
        }
        // 抖音：外部 http/https 不进入已携带登录态的 WebView；扫码模式不离开登录页，
        // 短信模式仅允许交给系统浏览器打开。
        return qrMode ? Action.BLOCK : Action.OPEN_EXTERNAL;
    }

    public static boolean isSafeExternalHttpUri(Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        if (uri.getUserInfo() != null) {
            return false;
        }
        String host = normalizeHost(uri.getHost());
        return !host.isEmpty() && !host.endsWith(".");
    }

    /** 仅返回 scheme://host，绝不拼接用户信息、路径、查询串或 fragment。 */
    public static String sanitizeUriForLog(Uri uri) {
        if (uri == null) {
            return "(null)";
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = normalizeHost(uri.getHost());
        if (scheme.isEmpty()) {
            return "(invalid)";
        }
        if (host.isEmpty()) {
            return scheme + "://(redacted)";
        }
        if (!host.matches("^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$")) {
            return "(invalid)";
        }
        return scheme + "://" + host;
    }

    public static String sanitizeUrlForLog(String url) {
        if (url == null || url.trim().isEmpty()) {
            return "(empty)";
        }
        try {
            return sanitizeUriForLog(Uri.parse(url));
        } catch (RuntimeException e) {
            return "(invalid)";
        }
    }

    public static boolean isXhsLoginPageUrl(String url) {
        return isAllowedMainFrameUrl(PlatformType.XHS, url);
    }

    /**
     * 统一收紧登录 WebView 设置：关闭混合内容兼容模式与 file/content 访问，禁止脚本自动开窗，
     * 仅允许由用户手势触发的受控弹窗（抖音登录页）；不添加任何 JavaScriptInterface。
     */
    @SuppressWarnings("deprecation")
    public static void applySecureSettings(WebSettings settings, boolean supportPopups) {
        if (settings == null) {
            return;
        }
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(supportPopups);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSafeBrowsingEnabled(true);
    }

    /** 统一拦截响应：仅用于阻止 main-frame 加载非白名单 URL，不返回任何页面内容。 */
    public static android.webkit.WebResourceResponse blockedMainFrameResponse() {
        return new android.webkit.WebResourceResponse(
                "text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
    }
}
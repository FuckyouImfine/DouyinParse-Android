package com.douyinparse.app.account;

import android.webkit.CookieManager;

import com.douyinparse.app.core.cookie.WebViewCookieCleanupSession;
import com.douyinparse.app.core.platform.PlatformType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录 WebView 与业务层之间的桥：
 * - UI/Activity 不直接读写 SharedPreferences 或保存 Cookie；
 * - 仅读取/清理当前平台域名下的 WebView Cookie，不触碰另一平台；
 * - 禁止记录 Cookie 原文。
 */
public final class WebLoginCookieBridge {

    public interface CleanupCallback {
        void onComplete(WebViewCookieCleanupSession.Result result);
    }

    private static final String DOUYIN_LOGIN_URL =
            "https://www.douyin.com/login_page?service=https%3A%2F%2Fwww.douyin.com";
    private static final String DOUYIN_SSO_URL = "https://sso.douyin.com/";
    private static final String XHS_HOME_URL = "https://www.xiaohongshu.com/";
    private static final String XHS_EXPLORE_URL = "https://www.xiaohongshu.com/explore";

    private final PlatformCookieRepository repository;

    public WebLoginCookieBridge(PlatformCookieRepository repository) {
        this.repository = repository;
    }

    /** 配置 WebView Cookie 接收策略；具体 CookieManager 细节不暴露给 UI 层。 */
    public void prepareWebViewCookies(android.webkit.WebView webView) {
        CookieManager manager = CookieManager.getInstance();
        manager.setAcceptCookie(true);
        manager.setAcceptThirdPartyCookies(webView, true);
    }

    public void clearWebViewSession(PlatformType platform, CleanupCallback callback) {
        repository.clearWebViewSession(platform, result -> {
            if (callback != null) {
                callback.onComplete(result);
            }
        });
    }

    /** 收集当前平台 WebView 中已有的 Cookie 请求头；不记录、不展示。 */
    public String collectCookie(PlatformType platform) {
        CookieManager manager = CookieManager.getInstance();
        Map<String, String> pairs = new LinkedHashMap<>();
        if (platform == PlatformType.DOUYIN) {
            mergeCookie(pairs, safeGetCookie(manager, DOUYIN_LOGIN_URL));
            mergeCookie(pairs, safeGetCookie(manager, DOUYIN_SSO_URL));
        } else if (platform == PlatformType.XHS) {
            mergeCookie(pairs, safeGetCookie(manager, XHS_HOME_URL));
            mergeCookie(pairs, safeGetCookie(manager, XHS_EXPLORE_URL));
        }
        if (pairs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String pair : pairs.values()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(pair);
        }
        return sb.toString();
    }

    public boolean hasSession(PlatformType platform, String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return false;
        }
        for (String part : cookie.split(";")) {
            String pair = part.trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (value.isEmpty()) {
                continue;
            }
            if (platform == PlatformType.DOUYIN
                    && ("sessionid".equals(name) || "sessionid_ss".equals(name))) {
                return true;
            }
            if (platform == PlatformType.XHS && "web_session".equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 刷新 WebView Cookie 到磁盘；只暴露给业务桥，UI 层不直接接触 CookieManager。
     */
    public void flushCookies() {
        try {
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) {
            // WebView 尚未初始化或测试环境不支持 flush 时忽略。
        }
    }

    /**
     * 登录成功后保存当前平台凭据并 flush WebView Cookie；保存结果由仓库统一校验和落地。
     */
    public PlatformCookieRepository.SaveResult saveCapturedCookie(PlatformType platform, String cookie) {
        flushCookies();
        return repository.saveCookie(platform, cookie);
    }

    private static String safeGetCookie(CookieManager manager, String url) {
        try {
            return manager.getCookie(url);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void mergeCookie(Map<String, String> target, String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return;
        }
        for (String part : cookie.split(";")) {
            String pair = part.trim();
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq > 0 ? pair.substring(0, eq).trim() : pair;
            String value = eq > 0 ? pair.substring(eq + 1).trim() : "";
            if (value.isEmpty()) {
                continue;
            }
            target.put(name, pair);
        }
    }
}
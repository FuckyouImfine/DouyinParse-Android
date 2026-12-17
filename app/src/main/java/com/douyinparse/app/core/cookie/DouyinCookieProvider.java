package com.douyinparse.app.core.cookie;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.Prefs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** 抖音 Cookie：复用既有 Prefs 存储键，保证老版本登录态升级后不丢失。 */
public final class DouyinCookieProvider implements PlatformCookieProvider {

    @Override
    public PlatformType platform() {
        return PlatformType.DOUYIN;
    }

    @Override
    public String getCookie(Context context) {
        return context == null ? "" : Prefs.getCookie(context);
    }

    @Override
    public void saveCookie(Context context, String cookie) {
        if (context != null) {
            Prefs.setCookie(context, cookie == null ? "" : cookie);
        }
    }

    @Override
    public void clearCookie(Context context) {
        if (context != null) {
            Prefs.setCookie(context, "");
        }
    }

    public static final long COOKIE_CLEANUP_TIMEOUT_MS = 8000L;

    public interface CleanupCallback {
        void onComplete(WebViewCookieCleanupSession.Result result);
    }

    /** 读取指定 URL 下可见的 Cookie 文本，便于单测注入不同 Path 的 Cookie 视图。 */
    interface CookieSnapshot {
        String getCookie(String url);
    }

    private static final String[] WEBVIEW_HOSTS = {
            "douyin.com", "www.douyin.com", "m.douyin.com", "v.douyin.com",
            "passport.douyin.com", "sso.douyin.com",
            "iesdouyin.com", "www.iesdouyin.com"
    };

    private static final String[] KNOWN_COOKIE_NAMES = {
            "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "uid_tt", "uid_tt_ss",
            "ttwid", "odin_tt", "s_v_web_id", "msToken", "webid", "passport_csrf_token",
            "passport_csrf_token_default", "passport_mid", "passport_auth_status",
            "passport_auth_status_ss", "sid_ucp_v1", "ssid_ucp_v1", "UIFID", "UIFID_TEMP",
            "__ac_nonce", "__ac_signature"
    };

    /** 除根路径外，抖音页面可能写入 Cookie 的平台路径；仅对实际发现的 Cookie 名生成删除条目。 */
    private static final String[] NESTED_PATHS = {"/passport/", "/web/", "/aweme/"};

    /**
     * 仅清理抖音相关域名/子域/Path 的 WebView Cookie（不使用全局 removeAllCookies）。
     * 等待所有 setCookie 回调完成或有限超时后才 flush；超时则跳过 flush 并返回失败诊断，
     * 绝不报告完全成功，也不触碰小红书域名 Cookie。
     */
    public void clearWebViewSession(CleanupCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> startClearWebViewSession(callback, main));
            return;
        }
        startClearWebViewSession(callback, main);
    }

    private void startClearWebViewSession(CleanupCallback callback, Handler main) {
        CookieManager manager;
        try {
            manager = CookieManager.getInstance();
        } catch (RuntimeException e) {
            deliver(callback, new WebViewCookieCleanupSession.Result(
                    WebViewCookieCleanupSession.Status.UNAVAILABLE,
                    0, 0, 0, 0, 0, false, false, true, false,
                    "COOKIE_MANAGER_UNAVAILABLE: " + e.getClass().getSimpleName()));
            return;
        }

        List<WebViewCookieCleanupSession.Entry> entries = buildEntries(url -> {
            try {
                return manager.getCookie(url);
            } catch (RuntimeException e) {
                return null;
            }
        });
        AtomicBoolean callbackDelivered = new AtomicBoolean(false);
        final Runnable[] timeoutRef = new Runnable[1];
        WebViewCookieCleanupSession.Listener listener = result -> main.post(() -> {
            if (callbackDelivered.compareAndSet(false, true)) {
                if (timeoutRef[0] != null) {
                    main.removeCallbacks(timeoutRef[0]);
                }
                deliver(callback, result);
            }
        });
        WebViewCookieCleanupSession session = new WebViewCookieCleanupSession(
                new WebViewCookieCleanupSession.Sink() {
                    @Override
                    public void setCookie(String url, String value,
                                          WebViewCookieCleanupSession.Callback cb) {
                        manager.setCookie(url, value,
                                success -> cb.onResult(Boolean.TRUE.equals(success)));
                    }

                    @Override
                    public void flush() {
                        manager.flush();
                    }
                }, listener);
        timeoutRef[0] = session::onTimeout;
        main.postDelayed(timeoutRef[0], COOKIE_CLEANUP_TIMEOUT_MS);
        session.start(entries);
    }

    static List<WebViewCookieCleanupSession.Entry> buildEntries(CookieSnapshot snapshot) {
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> known = new LinkedHashSet<>(Arrays.asList(KNOWN_COOKIE_NAMES));
        for (String host : WEBVIEW_HOSTS) {
            String base = "https://" + host;
            Set<String> rootNames = new LinkedHashSet<>(known);
            rootNames.addAll(parseCookieNames(safeGet(snapshot, base + "/")));
            for (String name : rootNames) {
                addEntry(entries, seen, base + "/", deletion(name, "/", null));
                String domain = canonicalDomainFor(host);
                if (domain != null) {
                    addEntry(entries, seen, base + "/", deletion(name, "/", domain));
                }
            }
            for (String nested : NESTED_PATHS) {
                Set<String> nestedNames = parseCookieNames(safeGet(snapshot, base + nested));
                nestedNames.removeAll(rootNames);
                if (nestedNames.isEmpty()) {
                    continue;
                }
                String pathWithoutSlash = nested.substring(0, nested.length() - 1);
                String[] paths = {pathWithoutSlash, nested};
                for (String name : nestedNames) {
                    for (String path : paths) {
                        addEntry(entries, seen, base + nested, deletion(name, path, null));
                        String domain = canonicalDomainFor(host);
                        if (domain != null) {
                            addEntry(entries, seen, base + nested, deletion(name, path, domain));
                        }
                    }
                }
            }
        }
        return entries;
    }

    private static String safeGet(CookieSnapshot snapshot, String url) {
        if (snapshot == null) {
            return null;
        }
        try {
            return snapshot.getCookie(url);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Set<String> parseCookieNames(String cookieHeader) {
        Set<String> names = new LinkedHashSet<>();
        if (cookieHeader == null) {
            return names;
        }
        for (String part : cookieHeader.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                String name = part.substring(0, eq).trim();
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private static String canonicalDomainFor(String host) {
        if ("douyin.com".equals(host)) {
            return ".douyin.com";
        }
        if ("iesdouyin.com".equals(host)) {
            return ".iesdouyin.com";
        }
        return null;
    }

    private static String deletion(String name, String path, String domain) {
        StringBuilder out = new StringBuilder(name).append("=; Path=").append(path);
        if (domain != null) {
            out.append("; Domain=").append(domain);
        }
        out.append("; Max-Age=0; Secure");
        return out.toString();
    }

    private static void addEntry(List<WebViewCookieCleanupSession.Entry> entries, Set<String> seen,
                                 String url, String value) {
        if (seen.add(url + "|" + value)) {
            entries.add(new WebViewCookieCleanupSession.Entry(url, value));
        }
    }

    private static void deliver(CleanupCallback callback, WebViewCookieCleanupSession.Result result) {
        if (callback != null) {
            try {
                callback.onComplete(result);
            } catch (RuntimeException ignored) {
                // 回调异常不能破坏清理状态机或主线程消息循环。
            }
        }
    }
}

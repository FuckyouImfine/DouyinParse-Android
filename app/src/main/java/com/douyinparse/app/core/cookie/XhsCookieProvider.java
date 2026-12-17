package com.douyinparse.app.core.cookie;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import com.douyinparse.app.core.platform.PlatformType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** 小红书独立 Cookie 存储，与抖音存储键、文件完全隔离。 */
public final class XhsCookieProvider implements PlatformCookieProvider {

    public static final long COOKIE_CLEANUP_TIMEOUT_MS = 8000L;

    public interface CleanupCallback {
        void onComplete(WebViewCookieCleanupSession.Result result);
    }

    /** 读取指定 URL 下可见的 Cookie 文本，便于单测注入不同 Path 的 Cookie 视图。 */
    public interface CookieSource {
        String getCookie(String url);
    }

    private static final String PREFS_NAME = "xhs_platform_cookie";
    private static final String KEY_COOKIE = "xhs_cookie";
    private static final String[] WEBVIEW_HOSTS = {
            "xiaohongshu.com", "www.xiaohongshu.com"
    };
    private static final String[] KNOWN_COOKIE_NAMES = {
            "web_session", "web_session_sec", "a1", "webId", "gid", "xsecappid",
            "customerClientId", "abRequestId", "loadts", "acw_tc", "websectiga",
            "sec_poison_id", "unread", "x-user-id", "galaxy_creator_session_id"
    };
    private static final String[] NESTED_PATHS = {"/explore/", "/api/sns/web/"};

    @Override
    public PlatformType platform() {
        return PlatformType.XHS;
    }

    @Override
    public String getCookie(Context context) {
        if (context == null) {
            return "";
        }
        return prefs(context).getString(KEY_COOKIE, "");
    }

    @Override
    public void saveCookie(Context context, String cookie) {
        if (context != null) {
            prefs(context).edit().putString(KEY_COOKIE, cookie == null ? "" : cookie).apply();
        }
    }

    @Override
    public void clearCookie(Context context) {
        if (context != null) {
            prefs(context).edit().remove(KEY_COOKIE).apply();
        }
    }

    /**
     * 仅清理小红书相关域名/子域/Path 的 WebView Cookie，不触碰抖音域名。
     * 等待全部 setCookie 回调完成后才 flush，再交付结果；超时/失败明确标记，不伪装成功。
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

    public static List<WebViewCookieCleanupSession.Entry> buildEntries(CookieSource snapshot) {
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> known = new LinkedHashSet<>(Arrays.asList(KNOWN_COOKIE_NAMES));
        for (String host : WEBVIEW_HOSTS) {
            String base = "https://" + host;
            Set<String> rootNames = new LinkedHashSet<>(known);
            rootNames.addAll(parseCookieNames(safeGet(snapshot, base + "/")));
            for (String name : rootNames) {
                addEntry(entries, seen, base + "/", deletion(name, "/", null));
                if ("xiaohongshu.com".equals(host)) {
                    addEntry(entries, seen, base + "/", deletion(name, "/", ".xiaohongshu.com"));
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
                        if ("xiaohongshu.com".equals(host)) {
                            addEntry(entries, seen, base + nested,
                                    deletion(name, path, ".xiaohongshu.com"));
                        }
                    }
                }
            }
        }
        return entries;
    }

    private static String safeGet(CookieSource snapshot, String url) {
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
            }
        }
    }

    private SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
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

/** 快手独立 Cookie 存储，与抖音、小红书存储键和文件完全隔离。 */
public final class KuaishouCookieProvider implements PlatformCookieProvider {

    public static final String PREFS_NAME = "kuaishou_platform_cookie";
    public static final String KEY_COOKIE = "kuaishou_cookie";
    public static final long COOKIE_CLEANUP_TIMEOUT_MS = 8000L;

    public interface CleanupCallback {
        void onComplete(WebViewCookieCleanupSession.Result result);
    }

    /** 读取指定 URL 下可见的 Cookie 文本，便于单测注入不同 Path 的 Cookie 视图。 */
    public interface CookieSource {
        String getCookie(String url);
    }

    // 仅用于清理快手自有 WebView 会话，不参与网络发送 Host 判断。
    private static final String[] WEBVIEW_HOSTS = {
            "www.kuaishou.com", "kuaishou.com", "v.kuaishou.com",
            "www.kuaishou.cn", "kuaishou.cn", "v.kuaishou.cn",
            "v.m.chenzhongtech.com", "v.m.chenzhongtech.cn"
    };
    private static final String[] KNOWN_COOKIE_NAMES = {
            "did", "didv", "userId", "passToken", "kuaishou.web.cp.api",
            "kuaishou.live.web_st", "kuaishou.server.web_st",
            "kuaishou.server.webday7_st", "kuaishou.web.day7_st",
            "clientid", "client_key", "web_st", "kwpsec", "kpf", "kpn", "kpfid"
    };
    private static final String[] NESTED_PATHS = {"/short-video/", "/fw/photo/"};

    @Override
    public PlatformType platform() {
        return PlatformType.KUAISHOU;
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
     * 仅清理快手自有域名/Path 的 WebView Cookie，不触碰抖音、小红书域名。
     * 无条目时仍执行 flush 并返回完整成功结果，避免 Cookie Center 误报 UNAVAILABLE。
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
                if ("kuaishou.com".equals(host) || "kuaishou.cn".equals(host)) {
                    addEntry(entries, seen, base + "/", deletion(name, "/", "." + host));
                }
            }
            for (String nested : NESTED_PATHS) {
                Set<String> nestedNames = new LinkedHashSet<>(
                        parseCookieNames(safeGet(snapshot, base + nested)));
                nestedNames.removeAll(rootNames);
                if (nestedNames.isEmpty()) {
                    continue;
                }
                String pathWithoutSlash = nested.substring(0, nested.length() - 1);
                String[] paths = {pathWithoutSlash, nested};
                for (String name : nestedNames) {
                    for (String path : paths) {
                        addEntry(entries, seen, base + nested, deletion(name, path, null));
                        if ("kuaishou.com".equals(host) || "kuaishou.cn".equals(host)) {
                            addEntry(entries, seen, base + nested,
                                    deletion(name, path, "." + host));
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
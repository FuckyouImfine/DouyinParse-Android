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

    public static final long COOKIE_CLEANUP_TIMEOUT_MS = 3000L;

    public interface CleanupCallback {
        void onComplete(WebViewCookieCleanupSession.Result result);
    }

    private static final String[] WEBVIEW_HOSTS = {
            "douyin.com", "www.douyin.com", "m.douyin.com", "v.douyin.com",
            "iesdouyin.com", "www.iesdouyin.com", "passport.douyin.com", "sso.douyin.com"
    };

    private static final String[] KNOWN_COOKIE_NAMES = {
            "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "uid_tt", "uid_tt_ss",
            "ttwid", "odin_tt", "s_v_web_id", "msToken", "webid", "passport_csrf_token",
            "passport_csrf_token_default", "passport_mid", "passport_auth_status",
            "passport_auth_status_ss", "sid_ucp_v1", "ssid_ucp_v1", "UIFID", "UIFID_TEMP",
            "__ac_nonce", "__ac_signature"
    };

    /**
     * 仅清理抖音相关域名/子域/Path 的 WebView Cookie（不使用全局 removeAllCookies）。
     * 等待所有 setCookie 回调完成或有限超时后才 flush；超时则跳过 flush 并返回失败诊断，
     * 绝不报告完全成功，也不触碰小红书域名 Cookie。
     */
    public void clearWebViewSession(CleanupCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        CookieManager manager;
        try {
            manager = CookieManager.getInstance();
        } catch (RuntimeException e) {
            deliver(callback, new WebViewCookieCleanupSession.Result(
                    0, 0, 0, 0, 0, true, false, true, false,
                    "COOKIE_MANAGER_UNAVAILABLE: " + e.getClass().getSimpleName()));
            return;
        }

        List<WebViewCookieCleanupSession.Entry> entries = buildEntries(manager);
        AtomicBoolean callbackDelivered = new AtomicBoolean(false);
        final Runnable[] timeoutRef = new Runnable[1];
        WebViewCookieCleanupSession.Listener listener = result -> {
            if (callbackDelivered.compareAndSet(false, true)) {
                if (timeoutRef[0] != null) {
                    main.removeCallbacks(timeoutRef[0]);
                }
                deliver(callback, result);
            }
        };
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

    private static List<WebViewCookieCleanupSession.Entry> buildEntries(CookieManager manager) {
        List<WebViewCookieCleanupSession.Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> known = new LinkedHashSet<>(Arrays.asList(KNOWN_COOKIE_NAMES));
        for (String host : WEBVIEW_HOSTS) {
            String url = "https://" + host + "/";
            Set<String> names = new LinkedHashSet<>(known);
            try {
                String existing = manager.getCookie(url);
                if (existing != null) {
                    for (String part : existing.split(";")) {
                        int eq = part.indexOf('=');
                        if (eq > 0) {
                            String name = part.substring(0, eq).trim();
                            if (!name.isEmpty()) {
                                names.add(name);
                            }
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // 读取旧 Cookie 名称失败时仍清理已知登录 Cookie 名。
            }
            String domain = null;
            if (host.equals("douyin.com") || host.endsWith(".douyin.com")) {
                domain = ".douyin.com";
            } else if (host.equals("iesdouyin.com") || host.endsWith(".iesdouyin.com")) {
                domain = ".iesdouyin.com";
            }
            for (String name : names) {
                addEntry(entries, seen, url, name + "=; Path=/; Max-Age=0");
                if (domain != null) {
                    addEntry(entries, seen, url,
                            name + "=; Path=/; Domain=" + domain + "; Max-Age=0");
                }
            }
        }
        return entries;
    }

    private static void addEntry(List<WebViewCookieCleanupSession.Entry> entries, Set<String> seen,
                                 String url, String value) {
        if (seen.add(url + "|" + value)) {
            entries.add(new WebViewCookieCleanupSession.Entry(url, value));
        }
    }

    private static void deliver(CleanupCallback callback, WebViewCookieCleanupSession.Result result) {
        if (callback != null) {
            callback.onComplete(result);
        }
    }
}
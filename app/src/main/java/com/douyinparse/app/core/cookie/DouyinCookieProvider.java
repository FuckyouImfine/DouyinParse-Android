package com.douyinparse.app.core.cookie;

import android.content.Context;
import android.webkit.CookieManager;

import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.Prefs;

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

    /**
     * 仅清理抖音域名下已知 Cookie 名（不使用全局 removeAllCookies），
     * 避免误清小红书等其它平台未来 WebView 登录态。
     */
    public void clearWebViewSession() {
        try {
            CookieManager manager = CookieManager.getInstance();
            String[] urls = {"https://www.douyin.com/", "https://douyin.com/"};
            String[] names = {"sessionid", "sessionid_ss", "sid_tt", "ttwid", "odin_tt",
                    "s_v_web_id", "UIFID", "UIFID_TEMP"};
            for (String url : urls) {
                for (String name : names) {
                    manager.setCookie(url, name + "=; Path=/; Max-Age=0");
                }
            }
            manager.flush();
        } catch (RuntimeException ignored) {
            // WebView 不可用时不影响已保存业务 Cookie 的平台隔离清理。
        }
    }
}
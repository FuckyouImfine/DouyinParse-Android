package com.douyinparse.app.core.cookie;

import android.content.Context;
import android.content.SharedPreferences;

import com.douyinparse.app.core.platform.PlatformType;

/** 小红书独立 Cookie 存储，与抖音存储键、文件完全隔离；登录实现暂不迁移。 */
public final class XhsCookieProvider implements PlatformCookieProvider {

    private static final String PREFS_NAME = "xhs_platform_cookie";
    private static final String KEY_COOKIE = "xhs_cookie";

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

    private SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
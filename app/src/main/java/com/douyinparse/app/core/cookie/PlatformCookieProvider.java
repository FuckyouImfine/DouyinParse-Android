package com.douyinparse.app.core.cookie;

import android.content.Context;

import com.douyinparse.app.core.platform.PlatformType;

/** 平台独立 Cookie Provider；日志严禁输出 Cookie 值。 */
public interface PlatformCookieProvider {

    PlatformType platform();

    String getCookie(Context context);

    void saveCookie(Context context, String cookie);

    void clearCookie(Context context);
}
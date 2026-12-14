package com.douyinparse.app.util;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {

    private static final String NAME = "douyin_prefs";
    private static final String KEY_COOKIE = "cookie";
    private static final String KEY_PAGES = "max_pages";
    private static final String KEY_DESKTOP_UA = "desktop_ua";
    private static final String KEY_QR_DEFAULT_APPLIED = "qr_default_applied";
    private static final String KEY_AUTO_CLIP = "auto_clipboard";
    private static final String KEY_NICKNAME = "nickname";
    private static final String KEY_AVATAR = "avatar";

    private Prefs() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static String getCookie(Context context) {
        return sp(context).getString(KEY_COOKIE, "");
    }

    public static void setCookie(Context context, String cookie) {
        sp(context).edit().putString(KEY_COOKIE, cookie == null ? "" : cookie).apply();
    }

    public static int getMaxPages(Context context) {
        return sp(context).getInt(KEY_PAGES, 1);
    }

    public static void setMaxPages(Context context, int pages) {
        sp(context).edit().putInt(KEY_PAGES, pages).apply();
    }

    /** 登录页默认用桌面版 UA 打开抖音网页（扫码登录更稳定）。 */
    public static boolean isDesktopUa(Context context) {
        return sp(context).getBoolean(KEY_DESKTOP_UA, true);
    }

    public static void setDesktopUa(Context context, boolean desktop) {
        sp(context).edit().putBoolean(KEY_DESKTOP_UA, desktop).apply();
    }

    /**
     * 1.3.3 首次打开登录页时强制落到扫码入口，避免老版本记住的「手机版」把扫码藏起来。
     * 只执行一次，之后仍尊重用户在「扫码登录 / 短信登录」之间的选择。
     */
    public static void applyQrDefaultOnce(Context context) {
        SharedPreferences preferences = sp(context);
        if (preferences.getBoolean(KEY_QR_DEFAULT_APPLIED, false)) {
            return;
        }
        preferences.edit()
                .putBoolean(KEY_QR_DEFAULT_APPLIED, true)
                .putBoolean(KEY_DESKTOP_UA, true)
                .apply();
    }

    /** 回到解析页时自动读取剪贴板里的抖音链接。 */
    public static boolean isAutoClipboard(Context context) {
        return sp(context).getBoolean(KEY_AUTO_CLIP, true);
    }

    public static void setAutoClipboard(Context context, boolean enabled) {
        sp(context).edit().putBoolean(KEY_AUTO_CLIP, enabled).apply();
    }

    /** 登录后缓存的抖音昵称 / 头像，取不到时界面回退到「已登录抖音」。 */
    public static String getNickname(Context context) {
        return sp(context).getString(KEY_NICKNAME, "");
    }

    public static String getAvatar(Context context) {
        return sp(context).getString(KEY_AVATAR, "");
    }

    public static void setProfile(Context context, String nickname, String avatar) {
        sp(context).edit()
                .putString(KEY_NICKNAME, nickname == null ? "" : nickname)
                .putString(KEY_AVATAR, avatar == null ? "" : avatar)
                .apply();
    }

    public static void clearProfile(Context context) {
        sp(context).edit().remove(KEY_NICKNAME).remove(KEY_AVATAR).apply();
    }
}
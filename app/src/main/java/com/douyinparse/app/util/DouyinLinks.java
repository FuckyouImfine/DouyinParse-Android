package com.douyinparse.app.util;

import android.text.TextUtils;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从抖音分享文案或裸链接中提取可解析 URL。 */
public final class DouyinLinks {

    private static final Pattern DOUYIN_URL = Pattern.compile(
            "(?:https?://)?"
                    + "(?:[A-Za-z0-9-]+\\.)*"
                    + "(?:douyin\\.com|iesdouyin\\.com)/"
                    + "[^\\s，。！？；、）】》」』\"'<>]+",
            Pattern.CASE_INSENSITIVE);

    private static final String TRAILING_PUNCTUATION =
            ".,;:!?，。；：！？、）】》」』\"'…";

    private DouyinLinks() {
    }

    public static String extract(CharSequence text) {
        if (TextUtils.isEmpty(text)) {
            return null;
        }
        Matcher matcher = DOUYIN_URL.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        String url = matcher.group();
        if (url == null) {
            return null;
        }

        int end = url.length();
        while (end > 0 && TRAILING_PUNCTUATION.indexOf(url.charAt(end - 1)) >= 0) {
            end--;
        }
        url = url.substring(0, end);
        return url.isEmpty() ? null : url;
    }

    public static boolean containsDouyinLink(CharSequence text) {
        return extract(text) != null;
    }
}

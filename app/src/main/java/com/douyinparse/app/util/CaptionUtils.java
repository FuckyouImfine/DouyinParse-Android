package com.douyinparse.app.util;

import java.util.regex.Pattern;

/** 文案展示与复制相关的文本处理。 */
public final class CaptionUtils {

    /** 匹配 #话题 / ＃话题，保留话题后面的标点。 */
    private static final Pattern HASHTAG = Pattern.compile(
            "[#＃][\\p{L}\\p{N}_\\-·\\p{So}\\p{Sk}]+");

    private CaptionUtils() {
    }

    /**
     * 复制用文案：去掉 #话题 标签，压缩多余空白；没有正文时返回空串。
     */
    public static String forCopy(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replace("\u200B", "").replace("\uFEFF", "");
        text = HASHTAG.matcher(text).replaceAll(" ");
        text = text.replace('\u3000', ' ');
        text = text.replaceAll("[\\t\\x0B\\f\\r]+", " ");
        text = text.replaceAll(" +", " ");
        text = text.replaceAll(" *\\n *", "\n");
        text = text.replaceAll("\\n{2,}", "\n");
        text = text.replaceAll("\\s+([，。！？、；：])", "$1");
        text = text.replaceAll("([，。！？、；：])\\1+", "$1");
        return text.trim();
    }
}
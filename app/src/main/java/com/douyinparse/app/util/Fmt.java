package com.douyinparse.app.util;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Fmt {

    private Fmt() {
    }

    public static String count(int value) {
        if (value >= 10000) {
            return String.format(Locale.CHINA, "%.1fw", value / 10000.0);
        }
        return String.valueOf(value);
    }

    public static String date(long seconds) {
        if (seconds <= 0) {
            return "";
        }
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
        return format.format(new Date(seconds * 1000L));
    }

    /** 生成安全的文件名（去掉路径与非法字符）。 */
    public static String fileName(String text, String fallback) {
        String base = text == null ? "" : text.trim();
        if (base.isEmpty()) {
            base = fallback;
        }
        base = base.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (base.isEmpty()) {
            base = fallback;
        }
        if (base.length() > 40) {
            base = base.substring(0, 40);
        }
        return base;
    }

    public static String bytes(long value) {
        if (value <= 0) {
            return "0 B";
        }
        if (value < 1024) {
            return value + " B";
        }
        double kb = value / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.CHINA, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.CHINA, "%.1f MB", mb);
        }
        return String.format(Locale.CHINA, "%.2f GB", mb / 1024.0);
    }

    public static String speed(long bytesPerSecond) {
        if (bytesPerSecond <= 0) {
            return "";
        }
        return bytes(bytesPerSecond) + "/s";
    }

    public static String extension(String url, boolean image) {
        String lower = url == null ? "" : url.toLowerCase(Locale.ROOT);
        String path = lower.contains("?") ? lower.substring(0, lower.indexOf('?')) : lower;
        if (!image) {
            return ".mp4";
        }
        if (path.endsWith(".png")) {
            return ".png";
        }
        if (path.endsWith(".webp")) {
            return ".webp";
        }
        if (path.endsWith(".gif")) {
            return ".gif";
        }
        if (path.endsWith(".heic")) {
            return ".heic";
        }
        return ".jpg";
    }

    public static String mime(String extension) {
        switch (extension) {
            case ".png":
                return "image/png";
            case ".webp":
                return "image/webp";
            case ".gif":
                return "image/gif";
            case ".heic":
                return "image/heic";
            case ".mp4":
                return "video/mp4";
            default:
                return "image/jpeg";
        }
    }
}
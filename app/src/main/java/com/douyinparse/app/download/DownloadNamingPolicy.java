package com.douyinparse.app.download;

import com.douyinparse.app.core.platform.PlatformType;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 全局统一下载命名策略（强制规则）：
 * IMG_ + 恰好五位随机数字（00000-99999，允许前导零）+ 原始扩展名。
 * 不包含标题、作者、平台名；冲突重新生成；严禁覆盖已有文件。
 */
public final class DownloadNamingPolicy {

    public static final String PREFIX = "IMG_";
    public static final int MAX_ALLOCATE_ATTEMPTS = 1000;

    private static final Object IN_FLIGHT_LOCK = new Object();
    private static final Set<String> IN_FLIGHT = new HashSet<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    private DownloadNamingPolicy() {
    }

    public interface RandomSource {
        int nextInt(int bound);
    }

    public interface NameAvailability {
        boolean exists(String fileName) throws IOException;
    }

    /** 默认安全随机数实现，生成 IMG_#####.ext。 */
    public static String generateCandidate(String extension) {
        return generateCandidate(extension, bound -> RANDOM.nextInt(bound));
    }

    public static String generateCandidate(String extension, RandomSource random) {
        String ext = normalizeExtension(extension);
        int bound = 100000;
        int number = random == null ? RANDOM.nextInt(bound) : random.nextInt(bound);
        number = Math.floorMod(number, bound);
        return String.format(Locale.ROOT, "IMG_%05d%s", number, ext);
    }

    /** 保留真实扩展名并规范为小写带点形式；仅接受安全字母数字扩展名。 */
    public static String normalizeExtension(String extension) {
        String ext = extension == null ? "" : extension.trim().toLowerCase(Locale.ROOT);
        if (ext.isEmpty()) {
            throw new IllegalArgumentException("extension is empty");
        }
        if (!ext.startsWith(".")) {
            ext = "." + ext;
        }
        if (!ext.matches("\\.[a-z0-9]{1,10}")) {
            throw new IllegalArgumentException("unsupported extension: " + extension);
        }
        return ext;
    }

    /** 从 URL path 提取真实扩展名（忽略 query/fragment）；失败时使用 fallback。 */
    public static String resolveExtension(String url, String fallback) {
        String path = url == null ? "" : url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int fragment = path.indexOf('#');
        if (fragment >= 0) {
            path = path.substring(0, fragment);
        }
        int slash = path.lastIndexOf('/');
        String segment = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = segment.lastIndexOf('.');
        if (dot >= 0 && dot < segment.length() - 1) {
            String candidate = "." + segment.substring(dot + 1).toLowerCase(Locale.ROOT);
            if (candidate.matches("\\.[a-z0-9]{1,10}")) {
                return candidate;
            }
        }
        try {
            return normalizeExtension(fallback);
        } catch (IllegalArgumentException e) {
            return ".bin";
        }
    }

    public static String mimeForExtension(String extension) {
        String ext;
        try {
            ext = normalizeExtension(extension);
        } catch (IllegalArgumentException e) {
            ext = ".bin";
        }
        switch (ext) {
            case ".png":
                return "image/png";
            case ".webp":
                return "image/webp";
            case ".gif":
                return "image/gif";
            case ".heic":
            case ".heif":
                return "image/heic";
            case ".mp4":
                return "video/mp4";
            case ".mov":
                return "video/quicktime";
            case ".m4v":
                return "video/mp4";
            case ".jpeg":
            case ".jpg":
                return "image/jpeg";
            default:
                return "application/octet-stream";
        }
    }

    public static boolean isValidFileName(String fileName) {
        return fileName != null && fileName.matches("^IMG_\\d{5}\\.[a-z0-9]{1,10}$");
    }

    /** 平台保存目录：抖音「猫の梦」、小红书「红书解析」。 */
    public static String folderFor(PlatformType platformType) {
        return platformType == PlatformType.XHS ? "红书解析" : "猫の梦";
    }

    /**
     * 在进程内保留一个未占用且不存在的候选名。
     * 调用方必须在完成创建/发布或失败清理后调用 {@link #releaseReservedName(String)}。
     */
    public static String reserveUniqueName(String extension, NameAvailability availability)
            throws IOException {
        return reserveUniqueName(extension, availability,
                bound -> RANDOM.nextInt(bound));
    }

    public static String reserveUniqueName(String extension, NameAvailability availability,
                                           RandomSource random) throws IOException {
        if (availability == null) {
            throw new IOException("缺少文件名校验器");
        }
        String ext = normalizeExtension(extension);
        synchronized (IN_FLIGHT_LOCK) {
            for (int i = 0; i < MAX_ALLOCATE_ATTEMPTS; i++) {
                String candidate = generateCandidate(ext, random);
                if (IN_FLIGHT.contains(candidate)) {
                    continue;
                }
                if (availability.exists(candidate)) {
                    continue;
                }
                IN_FLIGHT.add(candidate);
                return candidate;
            }
        }
        throw new IOException("无法生成不冲突的文件名");
    }

    public static void releaseReservedName(String fileName) {
        if (fileName == null) {
            return;
        }
        synchronized (IN_FLIGHT_LOCK) {
            IN_FLIGHT.remove(fileName);
        }
    }
}
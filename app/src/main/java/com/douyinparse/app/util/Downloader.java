package com.douyinparse.app.util;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import com.douyinparse.app.download.DownloadNamingPolicy;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.util.Locale;

/**
 * 下载文件提交层：
 * - Android 10+：MediaStore IS_PENDING=1 写入；Android 11+ 使用 setIncludePending 查询校验
 *   pending 记录，发布失败关闭并只删除当前任务自己的记录。
 * - Android 8/9：同目录临时文件完整写入校验，硬链接无覆盖发布 + 发布后复核；不支持硬链接时
 *   CREATE_NEW 独占创建并明确标记非原子/可见性风险。
 * - 所有文件名统一由 DownloadNamingPolicy 生成，绝不覆盖已有文件。
 */
public final class Downloader {

    public interface Progress {
        void onProgress(long done, long total);
    }

    public static final class SavedFile {
        public final String fileName;
        public final long bytes;
        public final boolean atomicPublish;
        public final boolean visibilityRisk;
        public final boolean tempCleanupFailed;
        public final String publishState;
        public final String diagnostic;
        /** 是否已确认写入 MediaStore 并可被媒体库看到；旧版公共目录路径仅异步请求扫描，不确认可见。 */
        public final boolean mediaLibraryVisibilityConfirmed;

        SavedFile(String fileName, long bytes, boolean atomicPublish, boolean visibilityRisk,
                  boolean tempCleanupFailed, String publishState, String diagnostic,
                  boolean mediaLibraryVisibilityConfirmed) {
            this.fileName = fileName;
            this.bytes = bytes;
            this.atomicPublish = atomicPublish;
            this.visibilityRisk = visibilityRisk;
            this.tempCleanupFailed = tempCleanupFailed;
            this.publishState = publishState == null ? "" : publishState;
            this.diagnostic = diagnostic == null ? "" : diagnostic;
            this.mediaLibraryVisibilityConfirmed = mediaLibraryVisibilityConfirmed;
        }
    }

    /** 下载失败分类：调用方按异常类型/错误码处理，不依赖 message 字符串匹配。 */
    public static final class DownloadFailureException extends IOException {
        public enum Code {
            MEDIASTORE_NAME_CONFLICT,
            MEDIASTORE_VERIFY_FAILED,
            MEDIASTORE_QUERY_FAILED,
            FILE_PUBLISH_FAILED
        }

        public final Code code;

        DownloadFailureException(Code code, String detail) {
            super(code.name() + ": " + (detail == null ? "" : detail));
            this.code = code;
        }

        DownloadFailureException(Code code, String detail, Throwable cause) {
            super(code.name() + ": " + (detail == null ? "" : detail), cause);
            this.code = code;
        }
    }

    /** 同目录同名记录查询结果；用于一次查询同时验证数量、_ID、DISPLAY_NAME 与 RELATIVE_PATH。 */
    static final class MediaStoreQueryResult {
        final int count;
        final long id;
        final String displayName;
        final String relativePath;

        MediaStoreQueryResult(int count, long id, String displayName, String relativePath) {
            this.count = count;
            this.id = id;
            this.displayName = displayName;
            this.relativePath = relativePath;
        }
    }

    /** 硬链接发布后的复核失败：禁止报告成功；归属不明时保留路径并携带诊断。 */
    public static final class PublishVerifyException extends IOException {
        public static final String STATE = "PUBLISH_VERIFY_FAILED";
        public final boolean ownershipConfirmed;

        PublishVerifyException(String diagnostic, boolean ownershipConfirmed) {
            super("PUBLISH_VERIFY_FAILED: " + diagnostic);
            this.ownershipConfirmed = ownershipConfirmed;
        }
    }

    /**
     * Android 10+ MediaStore 插入后的记录校验：
     * - 记录数必须恰好为 1；0 条说明 pending 记录不可见或记录丢失，必须失败关闭而不是当作冲突重试；
     * - 查询到的 _ID 必须是本次 insert 返回的 pending 记录；
     * - DISPLAY_NAME 必须与预期文件名一致（系统因冲突自动改名视为可重试名称冲突）；
     * - RELATIVE_PATH 必须与目标目录一致。
     */
    static void validateMediaStorePostInsert(long expectedId, String expectedName, String expectedPath,
                                              int sameNameCount, long actualId, String actualName,
                                              String actualPath) throws IOException {
        if (sameNameCount <= 0) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "同目录同名记录数=" + sameNameCount + "，无法确认已插入的 pending 记录");
        }
        if (sameNameCount > 1) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT,
                    "同目录同名记录数=" + sameNameCount);
        }
        if (actualId != expectedId) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "同名记录不是本次插入的 pending 记录: expectedId=" + expectedId
                            + " actualId=" + actualId);
        }
        if (actualName == null || actualName.trim().isEmpty()) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "无法读取 DISPLAY_NAME");
        }
        if (actualPath == null || actualPath.trim().isEmpty()) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "无法读取 RELATIVE_PATH");
        }
        if (!expectedPath.equals(actualPath)) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "RELATIVE_PATH 不一致: expected=" + expectedPath + " actual=" + actualPath);
        }
        if (!expectedName.equals(actualName)) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT,
                    "返回名称与请求不一致: " + expectedName + " -> " + actualName);
        }
    }

    private static final int MAX_NAME_ATTEMPTS = 20;

    private Downloader() {
    }

    public static SavedFile save(Context context, InputStream input, String extension, String mime,
                                 boolean image, long contentLength, String folder,
                                 Progress progress) throws IOException {
        try (InputStream in = input) {
            String safeFolder = sanitizeFolder(folder);
            String ext = DownloadNamingPolicy.normalizeExtension(extension);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return saveToMediaStore(context, in, ext, mime, image, contentLength,
                        safeFolder, progress);
            }
            return saveToLegacyFile(context, in, ext, mime, image, contentLength,
                    safeFolder, progress);
        }
    }

    private static SavedFile saveToMediaStore(Context context, InputStream in, String ext,
                                              String mime, boolean image, long contentLength,
                                              String folder, Progress progress) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri collection = image
                ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        String relativePath = (image ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES)
                + "/" + folder + "/";

        DownloadFailureException lastConflict = null;
        for (int attempt = 0; attempt < MAX_NAME_ATTEMPTS; attempt++) {
            String fileName = DownloadNamingPolicy.reserveUniqueName(ext,
                    candidate -> mediaStoreNameExists(resolver, collection, candidate, relativePath));
            Uri uri = null;
            boolean published = false;
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                try {
                    uri = resolver.insert(collection, values);
                } catch (RuntimeException e) {
                    throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                            "无法在相册中创建文件: " + e.getClass().getSimpleName(), e);
                }
                if (uri == null) {
                    throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                            "无法在相册中创建文件");
                }

                long insertedId = parseInsertedIdOrThrow(uri);
                MediaStoreQueryResult inserted = querySameNameOrThrow(
                        resolver, collection, fileName, relativePath);
                try {
                    validateMediaStorePostInsert(insertedId, fileName, relativePath,
                            inserted.count, inserted.id, inserted.displayName, inserted.relativePath);
                } catch (DownloadFailureException conflict) {
                    if (conflict.code == DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT) {
                        // 仅确认冲突时才删除本次 pending 行并重新生成名称。
                        lastConflict = conflict;
                        continue;
                    }
                    throw conflict;
                }

                long bytes;
                try {
                    OutputStream out;
                    try {
                        out = resolver.openOutputStream(uri);
                    } catch (RuntimeException e) {
                        throw new DownloadFailureException(
                                DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                                "无法打开相册输出流: " + e.getClass().getSimpleName(), e);
                    }
                    if (out == null) {
                        throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                                "无法写入相册");
                    }
                    try (OutputStream output = out) {
                        bytes = copy(in, output, contentLength, progress);
                    }
                    if (bytes <= 0) {
                        throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                                "下载内容为空");
                    }
                    if (contentLength > 0 && bytes != contentLength) {
                        throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                                "下载长度不一致");
                    }
                } catch (DownloadFailureException e) {
                    throw e;
                } catch (IOException e) {
                    throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                            "文件写入失败: " + e.getClass().getSimpleName(), e);
                }

                // 发布前再次校验名称、路径与唯一性：写入期间若出现同名记录，失败关闭并仅删除本次 pending 行。
                MediaStoreQueryResult ready = querySameNameOrThrow(
                        resolver, collection, fileName, relativePath);
                validateMediaStorePostInsert(insertedId, fileName, relativePath,
                        ready.count, ready.id, ready.displayName, ready.relativePath);

                ContentValues finish = new ContentValues();
                finish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                int updated;
                try {
                    updated = resolver.update(uri, finish, null, null);
                } catch (RuntimeException e) {
                    throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                            "相册文件发布失败: " + e.getClass().getSimpleName(), e);
                }
                if (updated <= 0) {
                    throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                            "相册文件发布失败");
                }
                published = true;
                return new SavedFile(fileName, bytes, true, false, false,
                        "MEDIASTORE_VERIFIED", "", true);
            } catch (DownloadFailureException e) {
                throw e;
            } catch (IOException e) {
                throw new DownloadFailureException(DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                        "文件写入或发布失败: " + e.getClass().getSimpleName(), e);
            } finally {
                if (!published && uri != null) {
                    // 只删除本次 insert 返回的自己的 pending 记录，绝不按文件名批量删除。
                    try {
                        resolver.delete(uri, null, null);
                    } catch (RuntimeException ignored) {
                        // 清理失败不覆盖原始失败原因；禁止将其宣称为已发布文件。
                    }
                }
                DownloadNamingPolicy.releaseReservedName(fileName);
            }
        }
        String lastReason = lastConflict == null ? "未知冲突" : lastConflict.getMessage();
        throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT,
                "连续 " + MAX_NAME_ATTEMPTS + " 次发生名称冲突；最后原因: " + lastReason);
    }

    private static long parseInsertedIdOrThrow(Uri uri) throws DownloadFailureException {
        String segment = uri.getLastPathSegment();
        try {
            long id = Long.parseLong(segment);
            if (id < 0) {
                throw new NumberFormatException("negative id");
            }
            return id;
        } catch (RuntimeException e) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "无法解析插入记录 ID: " + segment, e);
        }
    }

    /**
     * Android 11（API 30）起集合查询默认排除 IS_PENDING=1 记录；校验刚插入的 pending 行时
     * 必须使用包含 pending 的查询 URI。API 30 以下保持原集合 URI，避免调用不存在的 API。
     */
    static Uri pendingInclusiveQueryUri(Uri collection) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return MediaStore.setIncludePending(collection);
        }
        return collection;
    }

    private static boolean mediaStoreNameExists(ContentResolver resolver, Uri collection,
                                                String fileName, String relativePath)
            throws IOException {
        return countSameNameOrThrow(resolver, collection, fileName, relativePath) > 0;
    }

    /** 保留该方法作为同名校验入口：查询使用 pending-inclusive URI 并统计记录数。 */
    private static int countSameNameOrThrow(ContentResolver resolver, Uri collection,
                                             String fileName, String relativePath)
            throws IOException {
        return querySameNameOrThrow(resolver, collection, fileName, relativePath).count;
    }

    /**
     * 一次查询同时读取 _ID、DISPLAY_NAME、RELATIVE_PATH，替代原单条 URI 名称查询，
     * 避免重复查询并确保 pending 可见性语义在 Android 11+ 一致。
     */
    private static MediaStoreQueryResult querySameNameOrThrow(ContentResolver resolver, Uri collection,
                                                             String fileName, String relativePath)
            throws IOException {
        Uri queryUri = pendingInclusiveQueryUri(collection);
        Cursor cursor;
        try {
            cursor = resolver.query(queryUri,
                    new String[]{
                            MediaStore.MediaColumns._ID,
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.RELATIVE_PATH
                    },
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                            + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    new String[]{fileName, relativePath}, null);
        } catch (RuntimeException e) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_QUERY_FAILED,
                    "同名记录查询失败，无法确认唯一性: " + e.getClass().getSimpleName(), e);
        }
        if (cursor == null) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "同名记录查询返回空游标，无法确认唯一性");
        }
        try {
            int idIndex = cursor.getColumnIndex(MediaStore.MediaColumns._ID);
            int nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int pathIndex = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
            if (idIndex < 0 || nameIndex < 0 || pathIndex < 0) {
                throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                        "查询结果缺少 _ID/DISPLAY_NAME/RELATIVE_PATH 列");
            }
            int count = 0;
            long id = -1L;
            String displayName = null;
            String actualPath = null;
            while (cursor.moveToNext()) {
                if (count == 0) {
                    id = cursor.getLong(idIndex);
                    displayName = cursor.getString(nameIndex);
                    actualPath = cursor.getString(pathIndex);
                }
                count++;
            }
            return new MediaStoreQueryResult(count, id, displayName, actualPath);
        } catch (DownloadFailureException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DownloadFailureException(DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    "读取同名记录查询结果失败: " + e.getClass().getSimpleName(), e);
        } finally {
            cursor.close();
        }
    }

    private static SavedFile saveToLegacyFile(Context context, InputStream in, String ext,
                                              String mime, boolean image, long contentLength,
                                              String folder, Progress progress) throws IOException {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                image ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES), folder);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建保存目录");
        }
        File temp = File.createTempFile(".dl_tmp_", ".tmp", dir);
        boolean tempPresent = true;
        try {
            long bytes = 0;
            try (OutputStream out = new FileOutputStream(temp)) {
                bytes = copy(in, out, contentLength, progress);
            }
            if (bytes <= 0) {
                throw new IOException("下载内容为空");
            }
            if (contentLength > 0 && bytes != contentLength) {
                throw new IOException("下载长度不一致");
            }
            requireFullyWritten(temp, bytes);

            SavedFile saved = publishLegacyTemp(dir, temp, ext, bytes);
            tempPresent = false;
            boolean tempCleanupFailed = false;
            if (temp.exists() && !temp.delete()) {
                tempCleanupFailed = true;
            }
            MediaScannerConnection.scanFile(context,
                    new String[]{new File(dir, saved.fileName).getAbsolutePath()},
                    new String[]{mime}, null);
            return new SavedFile(saved.fileName, saved.bytes, saved.atomicPublish,
                    saved.visibilityRisk,
                    tempCleanupFailed || saved.tempCleanupFailed,
                    tempCleanupFailed ? "TEMP_CLEANUP_FAILED" : saved.publishState,
                    tempCleanupFailed ? "临时文件删除失败，正式文件已保留" : saved.diagnostic,
                    false);
        } catch (IOException | RuntimeException e) {
            if (tempPresent && temp.exists() && !temp.delete()) {
                e.addSuppressed(new IOException(
                        "TEMP_CLEANUP_FAILED: 临时文件删除失败: " + temp.getName()));
            }
            tempPresent = false;
            throw e;
        } finally {
            if (tempPresent && temp.exists()) {
                // 只删除本次创建的精确临时文件。
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    private static SavedFile publishLegacyTemp(File dir, File temp, String ext, long bytes)
            throws IOException {
        for (int attempt = 0; attempt < MAX_NAME_ATTEMPTS; attempt++) {
            String fileName = DownloadNamingPolicy.reserveUniqueName(ext,
                    candidate -> new File(dir, candidate).exists());
            File finalFile = new File(dir, fileName);
            boolean reserved = false;
            try {
                if (tryHardLinkPublish(finalFile, temp, bytes)) {
                    return new SavedFile(fileName, bytes, true, false, false,
                            "PUBLISH_VERIFIED", "", false);
                }
                // 原子硬链接不可用：CREATE_NEW 原子预留文件名，再完整写入（非原子提交，可见性风险）。
                reserved = finalFile.createNewFile();
                if (!reserved) {
                    continue;
                }
                writeVerifiedCopy(temp, finalFile, bytes);
                return new SavedFile(fileName, bytes, false, true, false,
                        "NON_ATOMIC_FALLBACK", "文件系统不支持硬链接原子发布，已以 CREATE_NEW 回退",
                        false);
            } catch (FileAlreadyExistsException e) {
                continue;
            } catch (IOException e) {
                if (reserved) {
                    // 只清理本次 createNewFile 成功预留的精确文件。
                    //noinspection ResultOfMethodCallIgnored
                    finalFile.delete();
                }
                throw e;
            } finally {
                DownloadNamingPolicy.releaseReservedName(fileName);
            }
        }
        throw new IOException("无法生成不冲突的文件名");
    }

    /**
     * 返回 true 表示已硬链接发布且复核通过；返回 false 表示文件系统不支持硬链接，应走 CREATE_NEW 回退。
     */
    private static boolean tryHardLinkPublish(File finalFile, File temp, long expectedBytes)
            throws IOException {
        try {
            Files.createLink(finalFile.toPath(), temp.toPath());
        } catch (FileAlreadyExistsException e) {
            throw e;
        } catch (UnsupportedOperationException e) {
            return false;
        } catch (IOException e) {
            if (new File(finalFile.getParentFile(), finalFile.getName()).exists()) {
                throw new FileAlreadyExistsException(finalFile.getAbsolutePath());
            }
            return false;
        }
        boolean sameFile = false;
        try {
            sameFile = Files.isSameFile(finalFile.toPath(), temp.toPath());
            if (!sameFile) {
                throw new PublishVerifyException("正式路径与临时路径不指向同一文件", false);
            }
            boolean regular = Files.isRegularFile(finalFile.toPath(),
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            long actualLength = finalFile.length();
            if (!regular || actualLength != expectedBytes) {
                throw new PublishVerifyException("正式文件类型或长度复核失败 regular="
                        + regular + " length=" + actualLength + " expected=" + expectedBytes, true);
            }
            return true;
        } catch (PublishVerifyException e) {
            if (sameFile) {
                // 仅当确认正式路径仍指本次创建的文件时才清理该链接。
                //noinspection ResultOfMethodCallIgnored
                finalFile.delete();
            }
            throw e;
        } catch (IOException | RuntimeException e) {
            if (sameFile) {
                //noinspection ResultOfMethodCallIgnored
                finalFile.delete();
            }
            throw new PublishVerifyException("读取或核对正式文件身份异常: "
                    + e.getClass().getSimpleName(), sameFile);
        }
    }

    private static void writeVerifiedCopy(File temp, File finalFile, long expectedBytes)
            throws IOException {
        try (InputStream source = new FileInputStream(temp);
             FileOutputStream out = new FileOutputStream(finalFile, false)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = source.read(buffer)) != -1) {
                if (read > 0) {
                    out.write(buffer, 0, read);
                }
            }
            out.flush();
            out.getFD().sync();
        }
        requireFullyWritten(finalFile, expectedBytes);
    }

    private static void requireFullyWritten(File file, long expectedBytes) throws IOException {
        if (!file.exists() || file.length() != expectedBytes) {
            throw new IOException("文件长度校验失败");
        }
    }

    private static long copy(InputStream in, OutputStream out, long contentLength,
                             Progress progress) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        long lastNotify = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (read > 0) {
                out.write(buffer, 0, read);
                total += read;
            }
            long now = System.currentTimeMillis();
            if (progress != null && now - lastNotify > 200) {
                lastNotify = now;
                progress.onProgress(total, contentLength);
            }
        }
        out.flush();
        if (progress != null) {
            progress.onProgress(total, contentLength > 0 ? contentLength : total);
        }
        return total;
    }

    private static String sanitizeFolder(String folder) {
        String value = folder == null ? "" : folder.trim();
        if (value.isEmpty() || value.contains("/") || value.contains("\\") || value.contains("..")) {
            return "猫の梦";
        }
        return value;
    }
}
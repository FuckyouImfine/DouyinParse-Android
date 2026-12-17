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
 * - Android 10+：MediaStore IS_PENDING=1 写入，发布前检查同目录同名冲突；失败只删除当前任务自己的记录。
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

    /** 硬链接发布后的复核失败：禁止报告成功；归属不明时保留路径并携带诊断。 */
    public static final class PublishVerifyException extends IOException {
        public static final String STATE = "PUBLISH_VERIFY_FAILED";
        public final boolean ownershipConfirmed;

        PublishVerifyException(String diagnostic, boolean ownershipConfirmed) {
            super("PUBLISH_VERIFY_FAILED: " + diagnostic);
            this.ownershipConfirmed = ownershipConfirmed;
        }
    }

    /** Android 10+ MediaStore 插入后的名称校验；任何不一致或重复都失败关闭并附诊断。 */
    static void validateMediaStorePostInsert(String expectedName, String actualName,
                                              int sameNameCount) throws IOException {
        if (actualName == null || actualName.trim().isEmpty()) {
            throw new IOException("MEDIASTORE_VERIFY_FAILED: 无法读取 DISPLAY_NAME");
        }
        if (!expectedName.equals(actualName)) {
            throw new IOException("MEDIASTORE_NAME_CONFLICT: 返回名称与请求不一致: "
                    + expectedName + " -> " + actualName);
        }
        if (sameNameCount != 1) {
            throw new IOException("MEDIASTORE_NAME_CONFLICT: 同目录同名记录数=" + sameNameCount);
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
                uri = resolver.insert(collection, values);
                if (uri == null) {
                    throw new IOException("无法在相册中创建文件");
                }

                String actualName = queryDisplayNameOrThrow(resolver, uri);
                int sameNameCount = countSameNameOrThrow(resolver, collection, fileName, relativePath);
                try {
                    validateMediaStorePostInsert(fileName, actualName, sameNameCount);
                } catch (IOException conflict) {
                    // 当前任务刚插入的 pending 行归自己所有，冲突时只删除该行后重试。
                    resolver.delete(uri, null, null);
                    uri = null;
                    continue;
                }

                long bytes;
                OutputStream out = resolver.openOutputStream(uri);
                if (out == null) {
                    throw new IOException("无法写入相册");
                }
                try (OutputStream output = out) {
                    bytes = copy(in, output, contentLength, progress);
                }
                if (bytes <= 0) {
                    throw new IOException("下载内容为空");
                }
                if (contentLength > 0 && bytes != contentLength) {
                    throw new IOException("下载长度不一致");
                }

                // 发布前再次校验名称与唯一性：写入期间若出现同名记录，失败关闭并仅删除本次 pending 行。
                String publishName = queryDisplayNameOrThrow(resolver, uri);
                int publishCount = countSameNameOrThrow(resolver, collection, fileName, relativePath);
                validateMediaStorePostInsert(fileName, publishName, publishCount);

                ContentValues finish = new ContentValues();
                finish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                int updated = resolver.update(uri, finish, null, null);
                if (updated <= 0) {
                    throw new IOException("相册文件发布失败");
                }
                published = true;
                return new SavedFile(fileName, bytes, true, false, false,
                        "MEDIASTORE_VERIFIED", "", true);
            } catch (IOException e) {
                throw e;
            } finally {
                if (!published && uri != null) {
                    // 只删除本次 insert 返回的自己的 pending 记录，绝不按文件名批量删除。
                    resolver.delete(uri, null, null);
                }
                DownloadNamingPolicy.releaseReservedName(fileName);
            }
        }
        throw new IOException("无法生成不冲突的相册文件名");
    }

    private static boolean mediaStoreNameExists(ContentResolver resolver, Uri collection,
                                                String fileName, String relativePath)
            throws IOException {
        return countSameNameOrThrow(resolver, collection, fileName, relativePath) > 0;
    }

    private static String queryDisplayNameOrThrow(ContentResolver resolver, Uri uri)
            throws IOException {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
            return null;
        } catch (RuntimeException e) {
            throw new IOException("MEDIASTORE_VERIFY_FAILED: 查询 DISPLAY_NAME 失败: "
                    + e.getClass().getSimpleName(), e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private static int countSameNameOrThrow(ContentResolver resolver, Uri collection,
                                             String fileName, String relativePath)
            throws IOException {
        Cursor cursor = null;
        try {
            cursor = resolver.query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                            + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    new String[]{fileName, relativePath}, null);
            if (cursor == null) {
                throw new IOException("MEDIASTORE_VERIFY_FAILED: 同名记录查询返回空游标，无法确认唯一性");
            }
            return cursor.getCount();
        } catch (RuntimeException e) {
            // 查询失败必须失败关闭并保留诊断，不能推断为“不存在同名记录”。
            throw new IOException("MEDIASTORE_VERIFY_FAILED: 同名记录查询失败，无法确认唯一性: "
                    + e.getClass().getSimpleName(), e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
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
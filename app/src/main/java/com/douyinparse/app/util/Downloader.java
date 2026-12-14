package com.douyinparse.app.util;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 把下载流写入系统相册：Android 10+ 走 MediaStore（Movies/猫の梦、Pictures/猫の梦），
 * Android 8/9 写入公共目录后触发媒体扫描。
 */
public final class Downloader {

    public interface Progress {
        void onProgress(long done, long total);
    }

    private static final String FOLDER = "猫の梦";

    private Downloader() {
    }

    public static Uri save(Context context, InputStream input, String fileName, String mime,
                           boolean image, long contentLength, Progress progress) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        try (InputStream in = input) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        (image ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES)
                                + File.separator + FOLDER);
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri collection = image
                        ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                Uri uri = resolver.insert(collection, values);
                if (uri == null) {
                    throw new IOException("无法在相册中创建文件");
                }
                boolean success = false;
                try {
                    OutputStream out = resolver.openOutputStream(uri);
                    if (out == null) {
                        throw new IOException("无法写入相册");
                    }
                    try (OutputStream output = out) {
                        copy(in, output, contentLength, progress);
                    }
                    success = true;
                } finally {
                    if (!success) {
                        resolver.delete(uri, null, null);
                    }
                }
                ContentValues finish = new ContentValues();
                finish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, finish, null, null);
                return uri;
            }

            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    image ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES), FOLDER);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("无法创建保存目录");
            }
            File file = uniqueFile(dir, fileName);
            try (OutputStream out = new FileOutputStream(file)) {
                copy(in, out, contentLength, progress);
            }
            MediaScannerConnection.scanFile(context, new String[]{file.getAbsolutePath()},
                    new String[]{mime}, null);
            return Uri.fromFile(file);
        }
    }

    private static void copy(InputStream in, OutputStream out, long contentLength,
                             Progress progress) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        long lastNotify = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            total += read;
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
    }

    private static File uniqueFile(File dir, String fileName) {
        File file = new File(dir, fileName);
        if (!file.exists()) {
            return file;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 999; i++) {
            file = new File(dir, base + "(" + i + ")" + ext);
            if (!file.exists()) {
                return file;
            }
        }
        return new File(dir, base + "_" + System.currentTimeMillis() + ext);
    }
}
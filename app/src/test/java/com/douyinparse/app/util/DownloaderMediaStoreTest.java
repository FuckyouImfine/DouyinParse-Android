package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import com.douyinparse.app.download.DownloadNamingPolicy;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 覆盖真实 MediaStore 查询/插入/更新/删除行为（通过 Robolectric fake ContentProvider 模拟
 * Android 11+ 默认排除 IS_PENDING=1 的集合查询语义）。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloaderMediaStoreTest {

    private static final Pattern IMG_JPG = Pattern.compile("^IMG_\\d{5}\\.jpg$");
    private static final Pattern IMG_PNG = Pattern.compile("^IMG_\\d{5}\\.png$");
    private static final Pattern IMG_MP4 = Pattern.compile("^IMG_\\d{5}\\.mp4$");

    private Context context;

    @Before
    public void setUp() {
        FakeMediaProvider.reset();
        Robolectric.setupContentProvider(FakeMediaProvider.class, MediaStore.AUTHORITY);
        context = RuntimeEnvironment.getApplication();
    }

    private Downloader.SavedFile save(String extension, String mime, boolean image,
                                       String folder, byte[] payload) throws IOException {
        return Downloader.save(context, new ByteArrayInputStream(payload), extension, mime,
                image, payload.length, folder, null);
    }

    private static byte[] bytes(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ('a' + (i % 26));
        }
        return data;
    }

    private static void assertNoPendingRows() {
        for (FakeMediaProvider.Row row : FakeMediaProvider.rows.values()) {
            assertFalse("不得残留 IS_PENDING=1 记录: " + row.displayName, row.pending);
        }
    }

    private static void assertNoLeakedReservations() throws Exception {
        Field field = DownloadNamingPolicy.class.getDeclaredField("IN_FLIGHT");
        field.setAccessible(true);
        Set<?> inFlight = (Set<?>) field.get(null);
        assertTrue("文件名预留必须全部释放，残留: " + inFlight, inFlight.isEmpty());
    }

    private static boolean hasPendingQueryEvent(String fileName, int resultCount) {
        for (FakeMediaProvider.QueryEvent event : FakeMediaProvider.queries) {
            if (event.includePending && event.resultCount == resultCount
                    && event.selectionArgs != null && event.selectionArgs.length > 0
                    && fileName.equals(event.selectionArgs[0])) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void api30PlusQueryUriIncludesPendingSemantics() {
        assertEquals(34, Build.VERSION.SDK_INT);
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri queryUri = Downloader.pendingInclusiveQueryUri(collection);
        assertNotEquals(collection, queryUri);
        assertTrue(queryUri.getBooleanQueryParameter("includePending", false));
        assertEquals(MediaStore.setIncludePending(collection), queryUri);
    }

    @Test
    public void api30PlainCollectionQueryHidesPendingButIncludePendingReturnsExactlyOne() throws Exception {
        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String name = "IMG_48317.jpg";
        String path = "Pictures/猫の梦/";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, path);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri inserted = resolver.insert(collection, values);
        assertNotNull(inserted);

        String[] projection = new String[]{
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH
        };
        String selection = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                + MediaStore.MediaColumns.RELATIVE_PATH + "=?";
        try (Cursor plain = resolver.query(collection, projection, selection,
                new String[]{name, path}, null)) {
            assertNotNull(plain);
            assertEquals(0, plain.getCount());

            try (Cursor includePending = resolver.query(
                    Downloader.pendingInclusiveQueryUri(collection), projection, selection,
                    new String[]{name, path}, null)) {
                assertNotNull(includePending);
                assertEquals(1, includePending.getCount());
                assertTrue(includePending.moveToFirst());
                assertEquals(name, includePending.getString(
                        includePending.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)));
                assertEquals(path, includePending.getString(
                        includePending.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)));
            }
        } finally {
            resolver.delete(inserted, null, null);
        }
    }

    @Test
    public void allPlatformAndMediaCombinationsSaveAndPublishWithExpectedNamesAndDirectories() throws Exception {
        Downloader.SavedFile douyinImage = save(".jpg", "image/jpeg", true, "猫の梦", bytes(96));
        assertTrue(douyinImage.fileName, IMG_JPG.matcher(douyinImage.fileName).matches());
        assertEquals(96L, douyinImage.bytes);
        assertEquals("MEDIASTORE_VERIFIED", douyinImage.publishState);
        assertTrue(douyinImage.mediaLibraryVisibilityConfirmed);
        assertTrue(hasPendingQueryEvent(douyinImage.fileName, 1));

        Downloader.SavedFile douyinVideo = save(".mp4", "video/mp4", false, "猫の梦", bytes(128));
        assertTrue(douyinVideo.fileName, IMG_MP4.matcher(douyinVideo.fileName).matches());
        assertEquals(128L, douyinVideo.bytes);
        assertTrue(hasPendingQueryEvent(douyinVideo.fileName, 1));

        Downloader.SavedFile xhsImage = save(".png", "image/png", true, "红书解析", bytes(80));
        assertTrue(xhsImage.fileName, IMG_PNG.matcher(xhsImage.fileName).matches());
        assertEquals(80L, xhsImage.bytes);
        assertTrue(hasPendingQueryEvent(xhsImage.fileName, 1));

        Downloader.SavedFile xhsVideo = save(".mp4", "video/mp4", false, "红书解析", bytes(144));
        assertTrue(xhsVideo.fileName, IMG_MP4.matcher(xhsVideo.fileName).matches());
        assertEquals(144L, xhsVideo.bytes);
        assertTrue(hasPendingQueryEvent(xhsVideo.fileName, 1));

        assertNoPendingRows();
        assertNoLeakedReservations();

        FakeMediaProvider.Row imageRow = FakeMediaProvider.rowByName(douyinImage.fileName);
        assertNotNull(imageRow);
        assertEquals("Pictures/猫の梦/", imageRow.relativePath);
        assertEquals("image/jpeg", imageRow.mime);
        assertFalse(imageRow.pending);
        assertNotNull(imageRow.output);
        assertEquals(96, imageRow.output.size());

        FakeMediaProvider.Row videoRow = FakeMediaProvider.rowByName(xhsVideo.fileName);
        assertNotNull(videoRow);
        assertEquals("Movies/红书解析/", videoRow.relativePath);
        assertEquals("video/mp4", videoRow.mime);
        assertFalse(videoRow.pending);
        assertEquals(144, videoRow.output.size());
    }

    @Test
    public void postInsertQueryReturningZeroRowsFailsVerifyImmediatelyWithoutRetry() throws Exception {
        FakeMediaProvider.hidePendingEvenWithIncludePending = true;
        try {
            save(".jpg", "image/jpeg", true, "猫の梦", bytes(64));
            fail("查询不到刚插入的 pending 记录必须失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED,
                    expected.code);
            assertTrue(expected.getMessage(), expected.getMessage().contains("同目录同名记录数=0"));
        }
        assertEquals("不得把 0 条当作普通名称冲突进行 20 次重试", 1, FakeMediaProvider.insertCalls);
        assertEquals(1, FakeMediaProvider.deleteCalls);
        assertTrue("失败的 pending 记录必须清理", FakeMediaProvider.rows.isEmpty());
        boolean sawIncludePending = false;
        for (FakeMediaProvider.QueryEvent event : FakeMediaProvider.queries) {
            if (event.includePending) {
                sawIncludePending = true;
                break;
            }
        }
        assertTrue("post-insert 校验必须使用 includePending 查询 URI", sawIncludePending);
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void queryRuntimeExceptionBeforeInsertFailsAsQueryFailedImmediately() throws Exception {
        FakeMediaProvider.throwOnQuery = true;
        try {
            save(".jpg", "image/jpeg", true, "猫の梦", bytes(32));
            fail("查询异常必须立即失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_QUERY_FAILED,
                    expected.code);
        }
        assertEquals("查询异常不得重试", 1, FakeMediaProvider.queryCalls);
        assertEquals("查询失败前不得插入记录", 0, FakeMediaProvider.insertCalls);
        assertTrue(FakeMediaProvider.rows.isEmpty());
        assertNoLeakedReservations();
    }

    @Test
    public void queryRuntimeExceptionAfterInsertFailsAsQueryFailedAndCleansPendingRow() throws Exception {
        FakeMediaProvider.failQueryAfterInsert = true;
        try {
            save(".jpg", "image/jpeg", true, "猫の梦", bytes(32));
            fail("插入后查询异常必须立即失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_QUERY_FAILED,
                    expected.code);
        }
        assertEquals("只允许一次预检查查询和一次插入后查询", 2, FakeMediaProvider.queryCalls);
        assertEquals("插入后查询异常不得重试", 1, FakeMediaProvider.insertCalls);
        assertEquals("必须清理本次 pending 行", 1, FakeMediaProvider.deleteCalls);
        assertTrue(FakeMediaProvider.rows.isEmpty());
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void trueNameConflictRetriesWithNewNameAndThenSucceeds() throws Exception {
        FakeMediaProvider.duplicateOnInsertRemaining = 1;
        Downloader.SavedFile saved = save(".jpg", "image/jpeg", true, "猫の梦", bytes(48));
        assertTrue(saved.fileName, IMG_JPG.matcher(saved.fileName).matches());
        assertEquals(48L, saved.bytes);
        assertEquals("真实冲突一次后应换名成功", 2, FakeMediaProvider.insertCalls);
        assertEquals("首次冲突的 pending 行必须删除", 1, FakeMediaProvider.deleteCalls);
        assertFalse(FakeMediaProvider.rowByName(saved.fileName).pending);
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void consecutiveTrueConflictsExhaustLimitAndReportLastConflictReason() throws Exception {
        FakeMediaProvider.duplicateOnInsertRemaining = 100;
        try {
            save(".jpg", "image/jpeg", true, "猫の梦", bytes(24));
            fail("连续真实冲突达到上限必须失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT,
                    expected.code);
            assertTrue(expected.getMessage(), expected.getMessage().contains("连续 20 次"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("最后原因"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("同目录同名记录数=2"));
        }
        assertEquals(20, FakeMediaProvider.insertCalls);
        assertEquals(20, FakeMediaProvider.deleteCalls);
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void openOutputStreamFailureIsPublishFailureAndCleansPendingRow() throws Exception {
        FakeMediaProvider.failOpen = true;
        try {
            save(".jpg", "image/jpeg", true, "猫の梦", bytes(64));
            fail("打开输出流失败必须失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                    expected.code);
        }
        assertEquals(1, FakeMediaProvider.insertCalls);
        assertEquals(1, FakeMediaProvider.deleteCalls);
        assertTrue(FakeMediaProvider.rows.isEmpty());
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void publishUpdateFailureIsFilePublishFailureAndCleansPendingRow() throws Exception {
        FakeMediaProvider.failUpdate = true;
        try {
            save(".mp4", "video/mp4", false, "红书解析", bytes(64));
            fail("发布 update 失败必须失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                    expected.code);
            assertTrue(expected.getMessage(), expected.getMessage().contains("FILE_PUBLISH_FAILED"));
        }
        assertEquals(1, FakeMediaProvider.insertCalls);
        assertEquals(1, FakeMediaProvider.deleteCalls);
        assertTrue(FakeMediaProvider.rows.isEmpty());
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void writeFailureIsFilePublishFailureAndCleansPendingRow() throws Exception {
        byte[] partial = bytes(8);
        InputStream failing = new InputStream() {
            private int index;

            @Override
            public int read() throws IOException {
                if (index >= partial.length) {
                    throw new IOException("simulated stream reset");
                }
                return partial[index++] & 0xff;
            }
        };
        try {
            Downloader.save(context, failing, ".jpg", "image/jpeg", true, 32,
                    "猫の梦", null);
            fail("写入失败必须失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                    expected.code);
            assertTrue(expected.getCause() instanceof IOException);
        }
        assertEquals(1, FakeMediaProvider.insertCalls);
        assertEquals(1, FakeMediaProvider.deleteCalls);
        assertTrue(FakeMediaProvider.rows.isEmpty());
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    @Test
    public void insertFailureIsFilePublishFailureAndDoesNotRetry() throws Exception {
        FakeMediaProvider.throwOnInsert = true;
        try {
            save(".jpg", "image/jpeg", true, "猫の梦", bytes(16));
            fail("insert 异常必须失败");
        } catch (Downloader.DownloadFailureException expected) {
            assertEquals(Downloader.DownloadFailureException.Code.FILE_PUBLISH_FAILED,
                    expected.code);
        }
        assertEquals(1, FakeMediaProvider.insertCalls);
        assertTrue(FakeMediaProvider.rows.isEmpty());
        assertNoLeakedReservations();
    }

    @Test
    @Config(sdk = 29)
    public void api29CompatibilityUsesPlainCollectionUriAndPublishes() throws Exception {
        assertEquals(29, Build.VERSION.SDK_INT);
        Downloader.SavedFile saved = save(".jpg", "image/jpeg", true, "猫の梦", bytes(72));
        assertTrue(saved.fileName, IMG_JPG.matcher(saved.fileName).matches());
        assertEquals(72L, saved.bytes);
        assertFalse(FakeMediaProvider.queries.isEmpty());
        boolean sawVisiblePendingRow = false;
        for (FakeMediaProvider.QueryEvent event : FakeMediaProvider.queries) {
            assertFalse("API 29 不得构造 includePending 参数", event.api30Plus);
            assertFalse(event.includePending);
            assertFalse(event.uri.getBooleanQueryParameter("includePending", false));
            if (event.resultCount == 1 && event.selectionArgs != null
                    && event.selectionArgs.length > 0
                    && saved.fileName.equals(event.selectionArgs[0])) {
                sawVisiblePendingRow = true;
            }
        }
        assertTrue("API 29 上刚插入的 pending 记录应可被同包查询到", sawVisiblePendingRow);
        FakeMediaProvider.Row row = FakeMediaProvider.rowByName(saved.fileName);
        assertNotNull(row);
        assertEquals("Pictures/猫の梦/", row.relativePath);
        assertFalse(row.pending);
        assertNoPendingRows();
        assertNoLeakedReservations();
    }

    /** 模拟 Android MediaStore 的 pending 可见性与增删改查；输出流通过 ShadowContentResolver 注册。 */
    public static class FakeMediaProvider extends ContentProvider {
        static final Map<Long, Row> rows = new LinkedHashMap<>();
        static final List<QueryEvent> queries = new ArrayList<>();
        private static long nextId = 1;
        static int queryCalls;
        static int insertCalls;
        static int deleteCalls;
        static int updateCalls;
        static boolean throwOnQuery;
        static boolean throwOnInsert;
        static boolean failQueryAfterInsert;
        static boolean hidePendingEvenWithIncludePending;
        static boolean failOpen;
        static boolean failUpdate;
        static int duplicateOnInsertRemaining;

        static final class Row {
            long id;
            String collection;
            String displayName;
            String relativePath;
            String mime;
            boolean pending;
            ByteArrayOutputStream output;
        }

        static final class QueryEvent {
            final Uri uri;
            final String[] selectionArgs;
            final int resultCount;
            final boolean includePending;
            final boolean api30Plus;

            QueryEvent(Uri uri, String[] selectionArgs, int resultCount,
                       boolean includePending, boolean api30Plus) {
                this.uri = uri;
                this.selectionArgs = selectionArgs == null ? null : selectionArgs.clone();
                this.resultCount = resultCount;
                this.includePending = includePending;
                this.api30Plus = api30Plus;
            }
        }

        static void reset() {
            rows.clear();
            queries.clear();
            queryCalls = 0;
            insertCalls = 0;
            deleteCalls = 0;
            updateCalls = 0;
            throwOnQuery = false;
            throwOnInsert = false;
            failQueryAfterInsert = false;
            hidePendingEvenWithIncludePending = false;
            failOpen = false;
            failUpdate = false;
            duplicateOnInsertRemaining = 0;
        }

        static Row rowByName(String displayName) {
            for (Row row : rows.values()) {
                if (displayName.equals(row.displayName)) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection,
                            String[] selectionArgs, String sortOrder) {
            queryCalls++;
            boolean api30Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
            boolean includePending = api30Plus
                    && uri.getBooleanQueryParameter("includePending", false);
            if (throwOnQuery || (failQueryAfterInsert && insertCalls > 0)) {
                throw new IllegalStateException("simulated MediaStore query failure");
            }
            String[] columns = projection == null || projection.length == 0
                    ? new String[]{
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH
            }
                    : projection;
            MatrixCursor cursor = new MatrixCursor(columns);
            int resultCount = 0;
            String collection = collectionPath(uri);
            Long itemId = itemIdOrNull(uri);
            if (itemId == null) {
                String wantName = selectionArgs != null && selectionArgs.length > 0
                        ? selectionArgs[0] : null;
                String wantPath = selectionArgs != null && selectionArgs.length > 1
                        ? selectionArgs[1] : null;
                for (Row row : rows.values()) {
                    if (!collection.equals(row.collection)) {
                        continue;
                    }
                    if (wantName != null && !wantName.equals(row.displayName)) {
                        continue;
                    }
                    if (wantPath != null && !wantPath.equals(row.relativePath)) {
                        continue;
                    }
                    if (row.pending && api30Plus
                            && (!includePending || hidePendingEvenWithIncludePending)) {
                        continue;
                    }
                    addRow(cursor, columns, row);
                    resultCount++;
                }
            } else {
                Row row = rows.get(itemId);
                if (row != null && (!row.pending || !api30Plus || includePending)) {
                    addRow(cursor, columns, row);
                    resultCount++;
                }
            }
            queries.add(new QueryEvent(uri, selectionArgs, resultCount, includePending, api30Plus));
            return cursor;
        }

        @Override
        public String getType(Uri uri) {
            Row row = rows.get(itemIdOrNull(uri));
            return row == null ? null : row.mime;
        }

        @Override
        public Uri insert(Uri uri, ContentValues values) {
            insertCalls++;
            if (throwOnInsert) {
                throw new IllegalStateException("simulated MediaStore insert failure");
            }
            Row row = new Row();
            row.id = nextId++;
            row.collection = collectionPath(uri);
            row.displayName = values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME);
            row.relativePath = values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH);
            row.mime = values.getAsString(MediaStore.MediaColumns.MIME_TYPE);
            Integer pending = values.getAsInteger(MediaStore.MediaColumns.IS_PENDING);
            row.pending = pending != null && pending == 1;
            row.output = new ByteArrayOutputStream();
            rows.put(row.id, row);
            Uri itemUri = ContentUris.withAppendedId(uri, row.id);
            if (!failOpen) {
                ShadowContentResolver shadow = Shadows.shadowOf(
                        getContext().getContentResolver());
                shadow.registerOutputStream(itemUri, row.output);
            }
            if (duplicateOnInsertRemaining > 0) {
                duplicateOnInsertRemaining--;
                Row duplicate = new Row();
                duplicate.id = nextId++;
                duplicate.collection = row.collection;
                duplicate.displayName = row.displayName;
                duplicate.relativePath = row.relativePath;
                duplicate.mime = row.mime;
                duplicate.pending = false;
                duplicate.output = new ByteArrayOutputStream();
                rows.put(duplicate.id, duplicate);
            }
            return itemUri;
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs) {
            deleteCalls++;
            Long id = itemIdOrNull(uri);
            if (id == null) {
                return 0;
            }
            Row removed = rows.remove(id);
            if (removed != null) {
                removed.output = null;
                return 1;
            }
            return 0;
        }

        @Override
        public int update(Uri uri, ContentValues values, String selection,
                          String[] selectionArgs) {
            updateCalls++;
            if (failUpdate) {
                return 0;
            }
            Long id = itemIdOrNull(uri);
            if (id == null) {
                return 0;
            }
            Row row = rows.get(id);
            if (row == null) {
                return 0;
            }
            Integer pending = values.getAsInteger(MediaStore.MediaColumns.IS_PENDING);
            if (pending != null) {
                row.pending = pending != 0;
            }
            return 1;
        }

        private static void addRow(MatrixCursor cursor, String[] columns, Row row) {
            Object[] values = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                String column = columns[i];
                if (MediaStore.MediaColumns._ID.equals(column)) {
                    values[i] = row.id;
                } else if (MediaStore.MediaColumns.DISPLAY_NAME.equals(column)) {
                    values[i] = row.displayName;
                } else if (MediaStore.MediaColumns.RELATIVE_PATH.equals(column)) {
                    values[i] = row.relativePath;
                } else if (MediaStore.MediaColumns.MIME_TYPE.equals(column)) {
                    values[i] = row.mime;
                } else if (MediaStore.MediaColumns.IS_PENDING.equals(column)) {
                    values[i] = row.pending ? 1 : 0;
                } else {
                    values[i] = null;
                }
            }
            cursor.addRow(values);
        }

        private static Long itemIdOrNull(Uri uri) {
            List<String> segments = uri.getPathSegments();
            if (segments == null || segments.isEmpty()) {
                return null;
            }
            String last = segments.get(segments.size() - 1);
            if (!last.matches("\\d+")) {
                return null;
            }
            try {
                return Long.parseLong(last);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private static String collectionPath(Uri uri) {
            String path = uri.getPath();
            if (path == null) {
                return "";
            }
            Long itemId = itemIdOrNull(uri);
            if (itemId != null) {
                int slash = path.lastIndexOf('/');
                return slash > 0 ? path.substring(0, slash) : path;
            }
            return path;
        }
    }
}
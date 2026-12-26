package com.douyinparse.app.cache;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.platform.PlatformType;

import org.json.JSONArray;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

import okhttp3.HttpUrl;

/**
 * L2 SQLite 缓存存储：SQLiteOpenHelper + payload 分块，单事务原子替换；读时校验长度、
 * SHA-256、Codec 与业务完整性，发现损坏立即删除，不覆盖/污染历史摘要。
 */
public final class ParseCacheStore {

    private static final String TAG = "ParseCacheStore";
    public static final String DB_NAME = "parse_cache.db";
    public static final int DB_VERSION = 1;

    static final String TABLE_CACHE = "parse_cache";
    static final String TABLE_CHUNKS = "parse_cache_payload_chunks";
    static final String TABLE_ALIASES = "parse_cache_aliases";

    /**
     * put() 结果：明确区分事务是否已提交，以及提交成功后 afterCommitLocked 的异常。
     * afterCommitFailure 非 null 时 committed 仍为 true，绝不能按“事务写入失败”回滚或伪装成 false。
     */
    static final class PutResult {
        private final boolean committed;
        private final Throwable afterCommitFailure;

        private PutResult(boolean committed, Throwable afterCommitFailure) {
            this.committed = committed;
            this.afterCommitFailure = afterCommitFailure;
        }

        static PutResult notCommitted() {
            return new PutResult(false, null);
        }

        static PutResult committed(Throwable afterCommitFailure) {
            return new PutResult(true, afterCommitFailure);
        }

        boolean isCommitted() {
            return committed;
        }

        Throwable afterCommitFailure() {
            return afterCommitFailure;
        }
    }

    private final Helper helper;
    private final long maxEntries;
    private final long maxTotalBytes;
    private final long maxSingleBytes;
    private final long hardRetentionMs;
    private final Runnable beforeCommitHook;
    private final Runnable insideCommitHook;

    public ParseCacheStore(Context context) {
        this(context, ParseCachePolicy.L2_MAX_ENTRIES, ParseCachePolicy.L2_MAX_TOTAL_BYTES,
                ParseCachePolicy.L2_MAX_SINGLE_BYTES, ParseCachePolicy.HARD_RETENTION_MS,
                null, null);
    }

    ParseCacheStore(Context context, long maxEntries, long maxTotalBytes,
                    long maxSingleBytes, long hardRetentionMs) {
        this(context, maxEntries, maxTotalBytes, maxSingleBytes, hardRetentionMs,
                null, null);
    }

    ParseCacheStore(Context context, long maxEntries, long maxTotalBytes,
                    long maxSingleBytes, long hardRetentionMs, Runnable beforeCommitHook) {
        this(context, maxEntries, maxTotalBytes, maxSingleBytes, hardRetentionMs,
                beforeCommitHook, null);
    }

    /** 测试专用：insideCommitHook 在 commitLock 内、最终取消检查通过之后、真正提交之前执行。 */
    ParseCacheStore(Context context, long maxEntries, long maxTotalBytes,
                    long maxSingleBytes, long hardRetentionMs, Runnable beforeCommitHook,
                    Runnable insideCommitHook) {
        Context app = context.getApplicationContext();
        this.helper = new Helper(app == null ? context : app);
        this.maxEntries = Math.max(1L, maxEntries);
        this.maxTotalBytes = Math.max(1L, maxTotalBytes);
        this.maxSingleBytes = Math.max(1L, maxSingleBytes);
        this.hardRetentionMs = Math.max(1L, hardRetentionMs);
        this.beforeCommitHook = beforeCommitHook;
        this.insideCommitHook = insideCommitHook;
    }

    public boolean put(ParseCacheEntry entry, List<String> aliases, long now) {
        return putWithResult(entry, aliases, now, null, null, null).isCommitted();
    }

    /**
     * 可取消的事务写入：事务提交前在 commitLock 内再次检查取消状态；
     * 取消已生效时不调用 setTransactionSuccessful()，由 finally 回滚整笔事务。
     */
    boolean put(ParseCacheEntry entry, List<String> aliases, long now,
                BooleanSupplier cancelled, Object commitLock) {
        return putWithResult(entry, aliases, now, cancelled, commitLock, null).isCommitted();
    }

    /**
     * afterCommitLocked 仅在 SQLite 事务已成功提交、且仍持有 commitLock 时执行，
     * 用于让仓库在同一个临界区内完成 Flight/Control 完成状态迁移（不得执行监听者回调）。
     * 提交成功后即使 afterCommitLocked 抛出 RuntimeException/Error，本方法仍返回 committed=true。
     */
    boolean put(ParseCacheEntry entry, List<String> aliases, long now,
                BooleanSupplier cancelled, Object commitLock, Runnable afterCommitLocked) {
        return putWithResult(entry, aliases, now, cancelled, commitLock, afterCommitLocked)
                .isCommitted();
    }

    PutResult putWithResult(ParseCacheEntry entry, List<String> aliases, long now,
                            BooleanSupplier cancelled, Object commitLock,
                            Runnable afterCommitLocked) {
        if (!ParseCacheValidator.isValid(entry)) {
            return PutResult.notCommitted();
        }
        if (isCancelled(cancelled)) {
            return PutResult.notCommitted();
        }
        entry.status = ParseCachePolicy.STATUS_SUCCESS;
        entry.expiresAt = entry.fetchedAt + ParseCachePolicy.CACHE_TTL_MS;
        entry.mediaUrlExpiresAt = MediaUrlExpiry.earliestExpiry(entry.result);
        entry.lastAccessAt = now;
        if (entry.resolvedHost == null || entry.resolvedHost.trim().isEmpty()) {
            entry.resolvedHost = hostOf(entry.resolvedUrl);
        }
        String payload;
        try {
            payload = ParseCacheCodec.encode(entry);
        } catch (RuntimeException e) {
            Log.w(TAG, "encode failed", e);
            return PutResult.notCommitted();
        }
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        entry.payloadSize = bytes.length;
        if (bytes.length > maxSingleBytes) {
            return PutResult.notCommitted();
        }
        String checksum = sha256(payload);
        SQLiteDatabase db = helper.getWritableDatabase();
        synchronized (this) {
            if (isCancelled(cancelled)) {
                return PutResult.notCommitted();
            }
            db.beginTransaction();
            try {
                ContentValues values = cacheValues(entry, payload, bytes.length, checksum);
                long row = db.insertWithOnConflict(TABLE_CACHE, null, values,
                        SQLiteDatabase.CONFLICT_REPLACE);
                if (row == -1L) {
                    db.endTransaction();
                    return PutResult.notCommitted();
                }
                db.delete(TABLE_CHUNKS, "cache_key=?", new String[]{entry.cacheKey});
                int chunkCount = (payload.length() + ParseCachePolicy.PAYLOAD_CHUNK_CHARS - 1)
                        / ParseCachePolicy.PAYLOAD_CHUNK_CHARS;
                for (int i = 0; i < chunkCount; i++) {
                    int start = i * ParseCachePolicy.PAYLOAD_CHUNK_CHARS;
                    int end = Math.min(payload.length(), start + ParseCachePolicy.PAYLOAD_CHUNK_CHARS);
                    ContentValues chunk = new ContentValues();
                    chunk.put("cache_key", entry.cacheKey);
                    chunk.put("chunk_index", i);
                    chunk.put("chunk_text", payload.substring(start, end));
                    if (db.insert(TABLE_CHUNKS, null, chunk) == -1L) {
                        db.endTransaction();
                        return PutResult.notCommitted();
                    }
                }
                if (aliases != null) {
                    for (String raw : aliases) {
                        String alias = LinkIdentityResolver.normalizeAlias(raw);
                        if (alias.isEmpty()) {
                            continue;
                        }
                        ContentValues av = new ContentValues();
                        av.put("platform", entry.platform.id);
                        av.put("alias_url", alias);
                        av.put("cache_key", entry.cacheKey);
                        av.put("updated_at", now);
                        db.insertWithOnConflict(TABLE_ALIASES, null, av,
                                SQLiteDatabase.CONFLICT_REPLACE);
                    }
                }
                if (isCancelled(cancelled)) {
                    return PutResult.notCommitted();
                }
                trimLocked(db, entry.cacheKey);
                if (beforeCommitHook != null) {
                    beforeCommitHook.run();
                }
                PutResult result = commitTransaction(db, cancelled, commitLock, afterCommitLocked);
                if (result.afterCommitFailure() != null) {
                    Log.w(TAG, "post-commit completion callback failed after SQLite commit",
                            result.afterCommitFailure());
                }
                return result;
            } catch (RuntimeException e) {
                Log.w(TAG, "put failed", e);
                return PutResult.notCommitted();
            } finally {
                if (db.inTransaction()) {
                    db.endTransaction();
                }
            }
        }
    }

    /** 命中读取；硬保留期到期时直接清理并返回 null；其余过期/软过期仍返回旧结果。 */
    public ParseCacheEntry findByKey(String cacheKey, long now) {
        if (cacheKey == null || cacheKey.isEmpty()) {
            return null;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        synchronized (this) {
            Row row = queryRow(db, cacheKey);
            if (row == null) {
                return null;
            }
            if (now - row.fetchedAt >= hardRetentionMs) {
                deleteKeyLocked(db, cacheKey);
                return null;
            }
            String payload = readPayload(db, cacheKey, row.payloadSize);
            if (payload == null || !row.checksum.equals(sha256(payload))
                    || payload.getBytes(StandardCharsets.UTF_8).length != row.payloadSize) {
                deleteKeyLocked(db, cacheKey);
                return null;
            }
            ParseCacheEntry entry = ParseCacheCodec.decode(payload);
            if (entry == null || !ParseCacheValidator.isValid(entry)
                    || !cacheKey.equals(entry.cacheKey) || entry.platform != row.platform
                    || !entry.workId.equals(row.workId) || entry.fetchedAt != row.fetchedAt) {
                deleteKeyLocked(db, cacheKey);
                return null;
            }
            entry.lastAccessAt = now;
            entry.payloadSize = row.payloadSize;
            entry.expiresAt = row.expiresAt;
            entry.mediaUrlExpiresAt = row.mediaUrlExpiresAt;
            ContentValues touch = new ContentValues();
            touch.put("last_access_at", now);
            db.update(TABLE_CACHE, touch, "cache_key=?", new String[]{cacheKey});
            return entry;
        }
    }

    public ParseCacheEntry findByAlias(PlatformType platform, String aliasUrl, long now) {
        if (platform == null || platform == PlatformType.UNKNOWN) {
            return null;
        }
        String alias = LinkIdentityResolver.normalizeAlias(aliasUrl);
        if (alias.isEmpty()) {
            return null;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        synchronized (this) {
            String key = null;
            Cursor c = db.query(TABLE_ALIASES, new String[]{"cache_key"},
                    "platform=? AND alias_url=?", new String[]{platform.id, alias},
                    null, null, null);
            try {
                if (c.moveToFirst()) {
                    key = c.getString(0);
                }
            } finally {
                c.close();
            }
            if (key == null || key.isEmpty()) {
                return null;
            }
            ParseCacheEntry entry = findByKey(key, now);
            if (entry == null) {
                db.delete(TABLE_ALIASES, "platform=? AND alias_url=?",
                        new String[]{platform.id, alias});
            }
            return entry;
        }
    }

    /** 下载遇到 401/403/410 时标记对应媒体 URL 可能失效；只更新缓存，不触发解析。 */
    public boolean markMediaStale(String cacheKey, String sourceUrl, long now) {
        if (cacheKey == null || cacheKey.isEmpty()) {
            return false;
        }
        ParseCacheEntry entry = findByKey(cacheKey, now);
        if (entry == null) {
            return false;
        }
        entry.mediaUrlsStale = true;
        if (sourceUrl != null && !sourceUrl.trim().isEmpty()) {
            entry.staleMediaUrls.add(sourceUrl.trim());
        }
        return put(entry, Collections.<String>emptyList(), now);
    }

    public int clearHardExpired(long now) {
        SQLiteDatabase db = helper.getWritableDatabase();
        synchronized (this) {
            List<String> expired = new ArrayList<>();
            Cursor c = db.query(TABLE_CACHE, new String[]{"cache_key"},
                    "fetched_at<=?", new String[]{String.valueOf(now - hardRetentionMs)},
                    null, null, null);
            try {
                while (c.moveToNext()) {
                    expired.add(c.getString(0));
                }
            } finally {
                c.close();
            }
            if (expired.isEmpty()) {
                return 0;
            }
            db.beginTransaction();
            try {
                for (String key : expired) {
                    deleteKeyLocked(db, key);
                }
                db.setTransactionSuccessful();
            } finally {
                if (db.inTransaction()) {
                    db.endTransaction();
                }
            }
            return expired.size();
        }
    }

    public void clearAll() {
        SQLiteDatabase db = helper.getWritableDatabase();
        synchronized (this) {
            db.beginTransaction();
            try {
                db.delete(TABLE_CHUNKS, null, null);
                db.delete(TABLE_ALIASES, null, null);
                db.delete(TABLE_CACHE, null, null);
                db.setTransactionSuccessful();
            } finally {
                if (db.inTransaction()) {
                    db.endTransaction();
                }
            }
        }
    }

    public int countEntries() {
        SQLiteDatabase db = helper.getReadableDatabase();
        synchronized (this) {
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + TABLE_CACHE, null);
            try {
                return c.moveToFirst() ? c.getInt(0) : 0;
            } finally {
                c.close();
            }
        }
    }

    public long totalPayloadBytes() {
        SQLiteDatabase db = helper.getReadableDatabase();
        synchronized (this) {
            Cursor c = db.rawQuery("SELECT COALESCE(SUM(payload_size),0) FROM " + TABLE_CACHE, null);
            try {
                return c.moveToFirst() ? c.getLong(0) : 0L;
            } finally {
                c.close();
            }
        }
    }

    public void close() {
        helper.close();
    }

    private PutResult commitTransaction(SQLiteDatabase db, BooleanSupplier cancelled,
                                        Object commitLock, Runnable afterCommitLocked) {
        if (commitLock == null) {
            if (isCancelled(cancelled)) {
                return PutResult.notCommitted();
            }
            if (insideCommitHook != null) {
                insideCommitHook.run();
            }
            db.setTransactionSuccessful();
            db.endTransaction();
            return PutResult.committed(runAfterCommit(afterCommitLocked));
        }
        synchronized (commitLock) {
            if (isCancelled(cancelled)) {
                return PutResult.notCommitted();
            }
            if (insideCommitHook != null) {
                insideCommitHook.run();
            }
            db.setTransactionSuccessful();
            // 在 commitLock 内完成真正提交，确保取消与落盘的先后关系可线性化。
            db.endTransaction();
            // 从这一行起事务已经提交；回调异常只能作为“提交后恢复问题”返回，不得伪装成写入失败或回滚。
            Throwable afterCommitFailure = runAfterCommit(afterCommitLocked);
            return PutResult.committed(afterCommitFailure);
        }
    }

    /** 提交已完成后运行回调；分别捕获 RuntimeException 与 Error，交由仓库执行恢复，绝不向外伪装成事务失败。 */
    private static Throwable runAfterCommit(Runnable afterCommitLocked) {
        if (afterCommitLocked == null) {
            return null;
        }
        try {
            afterCommitLocked.run();
            return null;
        } catch (RuntimeException e) {
            return e;
        } catch (Error e) {
            return e;
        }
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }

    private void trimLocked(SQLiteDatabase db, String protectedKey) {
        long count = 0;
        long total = 0;
        Cursor c = db.rawQuery("SELECT COUNT(*), COALESCE(SUM(payload_size),0) FROM "
                + TABLE_CACHE, null);
        try {
            if (c.moveToFirst()) {
                count = c.getLong(0);
                total = c.getLong(1);
            }
        } finally {
            c.close();
        }
        while (count > maxEntries || total > maxTotalBytes) {
            Cursor oldest = db.query(TABLE_CACHE, new String[]{"cache_key", "payload_size"},
                    "cache_key!=?", new String[]{protectedKey == null ? "" : protectedKey},
                    null, null, "last_access_at ASC, rowid ASC", "1");
            String victim = null;
            long victimBytes = 0;
            try {
                if (oldest.moveToFirst()) {
                    victim = oldest.getString(0);
                    victimBytes = oldest.getLong(1);
                }
            } finally {
                oldest.close();
            }
            if (victim == null) {
                break;
            }
            deleteKeyLocked(db, victim);
            count--;
            total -= victimBytes;
        }
    }

    private Row queryRow(SQLiteDatabase db, String cacheKey) {
        Cursor c = db.query(TABLE_CACHE, null, "cache_key=?", new String[]{cacheKey},
                null, null, null);
        try {
            if (!c.moveToFirst()) {
                return null;
            }
            Row row = new Row();
            row.fetchedAt = c.getLong(c.getColumnIndexOrThrow("fetched_at"));
            row.expiresAt = c.getLong(c.getColumnIndexOrThrow("expires_at"));
            row.mediaUrlExpiresAt = c.getLong(c.getColumnIndexOrThrow("media_url_expires_at"));
            row.payloadSize = c.getLong(c.getColumnIndexOrThrow("payload_size"));
            row.checksum = c.getString(c.getColumnIndexOrThrow("payload_checksum"));
            row.platform = PlatformType.fromId(c.getString(c.getColumnIndexOrThrow("platform")));
            row.workId = c.getString(c.getColumnIndexOrThrow("work_id"));
            return row;
        } finally {
            c.close();
        }
    }

    private String readPayload(SQLiteDatabase db, String cacheKey, long expectedSize) {
        if (expectedSize <= 0 || expectedSize > maxSingleBytes) {
            return null;
        }
        Cursor c = db.query(TABLE_CHUNKS, new String[]{"chunk_text"}, "cache_key=?",
                new String[]{cacheKey}, null, null, "chunk_index ASC");
        try {
            StringBuilder sb = new StringBuilder((int) Math.min(Integer.MAX_VALUE, expectedSize));
            while (c.moveToNext()) {
                String chunk = c.getString(0);
                if (chunk == null) {
                    return null;
                }
                sb.append(chunk);
            }
            return sb.toString();
        } finally {
            c.close();
        }
    }

    private void deleteKeyLocked(SQLiteDatabase db, String cacheKey) {
        db.delete(TABLE_CHUNKS, "cache_key=?", new String[]{cacheKey});
        db.delete(TABLE_ALIASES, "cache_key=?", new String[]{cacheKey});
        db.delete(TABLE_CACHE, "cache_key=?", new String[]{cacheKey});
    }

    private ContentValues cacheValues(ParseCacheEntry entry, String payload, long payloadBytes,
                                      String checksum) {
        ContentValues v = new ContentValues();
        v.put("cache_key", entry.cacheKey);
        v.put("platform", entry.platform.id);
        v.put("work_id", entry.workId);
        v.put("original_url", entry.originalUrl == null ? "" : entry.originalUrl);
        v.put("normalized_url", entry.normalizedUrl == null ? "" : entry.normalizedUrl);
        v.put("resolved_url", entry.resolvedUrl == null ? "" : entry.resolvedUrl);
        v.put("resolved_host", entry.resolvedHost == null ? "" : entry.resolvedHost);
        v.put("redirect_count", entry.redirectCount);
        v.put("schema_version", entry.schemaVersion);
        v.put("data_version", entry.dataVersion);
        v.put("fetched_at", entry.fetchedAt);
        v.put("expires_at", entry.expiresAt);
        v.put("media_url_expires_at", entry.mediaUrlExpiresAt);
        v.put("status", entry.status);
        v.put("last_access_at", entry.lastAccessAt);
        v.put("last_error_code", entry.lastErrorCode == null ? "" : entry.lastErrorCode);
        v.put("last_error_message", entry.lastErrorMessage == null ? "" : entry.lastErrorMessage);
        v.put("media_urls_stale", entry.hasStaleMediaUrls() ? 1 : 0);
        JSONArray stale = new JSONArray();
        for (String url : entry.staleMediaUrls) {
            stale.put(url);
        }
        v.put("stale_media_urls", stale.toString());
        v.put("payload_size", payloadBytes);
        v.put("payload_checksum", checksum);
        return v;
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hostOf(String url) {
        HttpUrl parsed = url == null ? null : HttpUrl.parse(url);
        return parsed == null ? "" : parsed.host();
    }

    private static final class Row {
        PlatformType platform;
        String workId;
        long fetchedAt;
        long expiresAt;
        long mediaUrlExpiresAt;
        long payloadSize;
        String checksum;
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onConfigure(SQLiteDatabase db) {
            super.onConfigure(db);
            db.setForeignKeyConstraintsEnabled(true);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE " + TABLE_CACHE + " ("
                    + "cache_key TEXT PRIMARY KEY,"
                    + "platform TEXT NOT NULL,"
                    + "work_id TEXT NOT NULL,"
                    + "original_url TEXT NOT NULL,"
                    + "normalized_url TEXT NOT NULL,"
                    + "resolved_url TEXT NOT NULL,"
                    + "resolved_host TEXT NOT NULL DEFAULT '',"
                    + "redirect_count INTEGER NOT NULL DEFAULT 0,"
                    + "schema_version INTEGER NOT NULL,"
                    + "data_version INTEGER NOT NULL,"
                    + "fetched_at INTEGER NOT NULL,"
                    + "expires_at INTEGER NOT NULL,"
                    + "media_url_expires_at INTEGER NOT NULL DEFAULT 0,"
                    + "status TEXT NOT NULL,"
                    + "last_access_at INTEGER NOT NULL,"
                    + "last_error_code TEXT NOT NULL DEFAULT '',"
                    + "last_error_message TEXT NOT NULL DEFAULT '',"
                    + "media_urls_stale INTEGER NOT NULL DEFAULT 0,"
                    + "stale_media_urls TEXT NOT NULL DEFAULT '[]',"
                    + "payload_size INTEGER NOT NULL,"
                    + "payload_checksum TEXT NOT NULL"
                    + ")");
            db.execSQL("CREATE INDEX idx_parse_cache_last_access ON " + TABLE_CACHE
                    + "(last_access_at)");
            db.execSQL("CREATE INDEX idx_parse_cache_fetched ON " + TABLE_CACHE + "(fetched_at)");
            db.execSQL("CREATE TABLE " + TABLE_CHUNKS + " ("
                    + "cache_key TEXT NOT NULL,"
                    + "chunk_index INTEGER NOT NULL,"
                    + "chunk_text TEXT NOT NULL,"
                    + "PRIMARY KEY(cache_key, chunk_index)"
                    + ")");
            db.execSQL("CREATE TABLE " + TABLE_ALIASES + " ("
                    + "platform TEXT NOT NULL,"
                    + "alias_url TEXT NOT NULL,"
                    + "cache_key TEXT NOT NULL,"
                    + "updated_at INTEGER NOT NULL,"
                    + "PRIMARY KEY(platform, alias_url)"
                    + ")");
            db.execSQL("CREATE INDEX idx_parse_cache_alias_key ON " + TABLE_ALIASES
                    + "(cache_key)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            db.execSQL("DROP TABLE IF EXISTS " + TABLE_CHUNKS);
            db.execSQL("DROP TABLE IF EXISTS " + TABLE_ALIASES);
            db.execSQL("DROP TABLE IF EXISTS " + TABLE_CACHE);
            onCreate(db);
        }
    }
}
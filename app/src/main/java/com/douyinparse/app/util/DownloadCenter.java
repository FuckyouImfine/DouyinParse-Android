package com.douyinparse.app.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import android.util.Log;

import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.NetworkAddressPolicy;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.download.DownloadRedirectPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 全局下载中心：串行下载，逐任务维护状态，界面切换或重建时可通过 addListener 恢复。
 *
 * <p>State 里同时保留聚合字段（兼容旧调用）和逐任务列表（下载卡片使用）。
 */
public class DownloadCenter {

    public enum Kind {VIDEO, IMAGE}

    public enum ItemStatus {WAITING, DOWNLOADING, DONE, FAILED, PAUSED}

    public static class Task {
        public final String url;
        public final String name;
        public final String coverUrl;
        public final String title;
        public final Kind kind;
        /** 统一下载任务扩展字段：平台/媒体类型/来源/扩展名/目标目录/任务ID。 */
        public final PlatformType platformType;
        public final Kind mediaType;
        public final String sourceUrl;
        public final String fileExtension;
        public final String targetDirectory;
        public final String taskId;
        /** 可选：来源解析缓存键，仅用于下载失败时标记媒体 URL 可能失效。 */
        public final String cacheKey;

        public Task(String url, String name, Kind kind) {
            this(url, name, null, name, kind);
        }

        public Task(String url, String name, String coverUrl, Kind kind) {
            this(url, name, coverUrl, name, kind);
        }

        public Task(String url, String name, String coverUrl, String title, Kind kind) {
            this(url, name, coverUrl, title, kind, PlatformType.DOUYIN, null, null);
        }

        public Task(String url, String name, String coverUrl, String title, Kind kind,
                    PlatformType platformType, String fileExtension, String targetDirectory) {
            this(url, name, coverUrl, title, kind, platformType, fileExtension,
                    targetDirectory, "");
        }

        public Task(String url, String name, String coverUrl, String title, Kind kind,
                    PlatformType platformType, String fileExtension, String targetDirectory,
                    String cacheKey) {
            this.cacheKey = cacheKey == null ? "" : cacheKey.trim();
            this.url = url;
            this.coverUrl = coverUrl == null ? "" : coverUrl;
            String rawName = name == null ? "" : name.trim();
            this.title = title == null || title.trim().isEmpty() ? rawName : title.trim();
            this.kind = kind == null ? Kind.IMAGE : kind;
            this.mediaType = this.kind;
            this.platformType = platformType == null ? PlatformType.DOUYIN : platformType;
            String fallback = this.kind == Kind.IMAGE ? ".jpg" : ".mp4";
            this.fileExtension = fileExtension == null || fileExtension.trim().isEmpty()
                    ? DownloadNamingPolicy.resolveExtension(url, fallback)
                    : DownloadNamingPolicy.normalizeExtension(fileExtension);
            this.targetDirectory = targetDirectory == null || targetDirectory.trim().isEmpty()
                    ? DownloadNamingPolicy.folderFor(this.platformType) : targetDirectory.trim();
            // 所有下载入口统一强制命名策略：任何非 IMG_#####.<ext> 或无扩展名不符的名称
            // 都会被重新生成，禁止调用方绕过命名规则传入标题/作者/自定义文件名。
            boolean validName = DownloadNamingPolicy.isValidFileName(rawName)
                    && rawName.endsWith(this.fileExtension);
            this.name = validName ? rawName
                    : DownloadNamingPolicy.generateCandidate(this.fileExtension);
            this.sourceUrl = url == null ? "" : url;
            this.taskId = UUID.randomUUID().toString();
        }
    }

    public static class TaskState {
        public final String url;
        public String name;
        public final String coverUrl;
        public final String title;
        public final Kind kind;
        public final PlatformType platformType;
        public final Kind mediaType;
        public final String sourceUrl;
        public final String fileExtension;
        public final String targetDirectory;
        public final String taskId;
        public final String cacheKey;

        public ItemStatus status = ItemStatus.WAITING;
        public ItemStatus downloadStatus = ItemStatus.WAITING;
        public int percent;
        public int progress;
        public long bytes;
        public long totalBytes;
        public long speed;
        public String message = "";
        public boolean atomicPublish = true;
        public boolean visibilityRisk;
        public boolean tempCleanupFailed;
        public boolean mediaLibraryVisibilityConfirmed;
        public String publishState = "";
        public String diagnostic = "";
        /** 下载失败时的 HTTP 状态码（0 表示非 HTTP 失败）。 */
        public int httpStatus;
        /** 401/403/410 时标记媒体链接可能已失效，仅提示刷新，不自动解析或删除缓存。 */
        public boolean mediaUrlMaybeStale;

        // 仅后台线程用于计算速度，不参与界面拷贝。
        long lastTick;
        long lastBytes;

        public TaskState(Task task) {
            this.url = task.url;
            this.name = task.name;
            this.coverUrl = task.coverUrl;
            this.title = task.title;
            this.kind = task.kind;
            this.platformType = task.platformType;
            this.mediaType = task.mediaType;
            this.sourceUrl = task.sourceUrl;
            this.fileExtension = task.fileExtension;
            this.targetDirectory = task.targetDirectory;
            this.taskId = task.taskId;
            this.cacheKey = task.cacheKey;
        }

        /** 快照拷贝保留稳定 taskId，避免每次 UI 刷新变化。 */
        TaskState(TaskState source) {
            this.url = source.url;
            this.name = source.name;
            this.coverUrl = source.coverUrl;
            this.title = source.title;
            this.kind = source.kind;
            this.platformType = source.platformType;
            this.mediaType = source.mediaType;
            this.sourceUrl = source.sourceUrl;
            this.fileExtension = source.fileExtension;
            this.targetDirectory = source.targetDirectory;
            this.taskId = source.taskId;
            this.cacheKey = source.cacheKey;
        }

        public boolean isFinished() {
            return status == ItemStatus.DONE || status == ItemStatus.FAILED;
        }
    }

    public static class State {
        public boolean running;
        public String text = "";
        public int percent;
        public int finished;
        public int total;
        public String resultMessage;
        public boolean error;
        public List<TaskState> tasks = new ArrayList<>();

        public int doneCount() {
            int count = 0;
            for (TaskState item : tasks) {
                if (item.status == ItemStatus.DONE) {
                    count++;
                }
            }
            return count;
        }
    }

    public interface Listener {
        void onState(State state);
    }

    private static DownloadCenter instance;

    private final Context appContext;
    private final OkHttpClient http;
    private volatile HopExecutor hopExecutor;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile State state = new State();
    private final Object startLock = new Object();

    private DownloadCenter(Context context) {
        this.appContext = context;
        this.http = new OkHttpClient.Builder()
                .dns(new NetworkAddressPolicy.SafeDns())
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
        this.hopExecutor = request -> this.http.newCall(request).execute();
    }

    /** 仅测试使用：注入单跳执行器，避免真实网络；传 null 恢复默认 OkHttp。 */
    void setHopExecutorForTest(HopExecutor executor) {
        this.hopExecutor = executor == null
                ? request -> this.http.newCall(request).execute() : executor;
    }

    public static synchronized DownloadCenter get(Context context) {
        if (instance == null) {
            instance = new DownloadCenter(context.getApplicationContext());
        }
        return instance;
    }

    public State snapshot() {
        return copy(state);
    }

    public void addListener(Listener listener) {
        if (listener == null || listeners.contains(listener)) {
            return;
        }
        listeners.add(listener);
        State current = copy(state);
        main.post(() -> listener.onState(current));
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public boolean isRunning() {
        return state.running;
    }

    /** 清除已经结束的任务卡片；下载中调用不会生效。 */
    public void clearFinished() {
        synchronized (startLock) {
            if (state.running) {
                return;
            }
            publish(new State());
        }
    }

    public void start(List<Task> tasks) {
        synchronized (startLock) {
            startLocked(tasks);
        }
    }

    private void startLocked(List<Task> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            State done = new State();
            done.resultMessage = "没有可下载的内容";
            done.error = true;
            publish(done);
            return;
        }
        if (state.running) {
            State busy = copy(state);
            busy.resultMessage = "已有下载任务进行中，请稍候";
            busy.error = false;
            publish(busy);
            return;
        }

        List<TaskState> items = new ArrayList<>();
        for (Task task : tasks) {
            items.add(new TaskState(task));
        }

        State started = new State();
        started.running = true;
        started.total = items.size();
        started.text = "准备下载…";
        started.tasks = copyItems(items);
        publish(started);

        executor.execute(() -> {
            int success = 0;
            String lastError = null;
            for (int i = 0; i < items.size(); i++) {
                TaskState item = items.get(i);
                item.status = ItemStatus.DOWNLOADING;
                item.downloadStatus = item.status;
                item.percent = 0;
                item.progress = 0;
                item.speed = 0;
                item.message = "";
                item.atomicPublish = true;
                item.visibilityRisk = false;
                item.tempCleanupFailed = false;
                item.mediaLibraryVisibilityConfirmed = false;
                item.publishState = "";
                item.diagnostic = "";
                item.httpStatus = 0;
                item.mediaUrlMaybeStale = false;
                publishProgress(items, "正在下载 " + (i + 1) + "/" + items.size());

                try {
                    String ext = DownloadNamingPolicy.normalizeExtension(item.fileExtension);
                    String mime = DownloadNamingPolicy.mimeForExtension(ext);
                    long savedBytes;
                    Downloader.SavedFile saved;
                    try (Stream stream = openStream(item)) {
                        item.totalBytes = stream.length;
                        saved = Downloader.save(appContext, stream.input, ext,
                                mime, item.kind == Kind.IMAGE, stream.length,
                                item.targetDirectory,
                                (done, total) -> onFileProgress(item, items, done, total));
                    }
                    savedBytes = saved.bytes;
                    item.name = saved.fileName;
                    item.atomicPublish = saved.atomicPublish;
                    item.visibilityRisk = saved.visibilityRisk;
                    item.tempCleanupFailed = saved.tempCleanupFailed;
                    item.mediaLibraryVisibilityConfirmed = saved.mediaLibraryVisibilityConfirmed;
                    item.publishState = saved.publishState;
                    item.diagnostic = saved.diagnostic;
                    if (savedBytes <= 0) {
                        throw new IOException("下载内容为空");
                    }
                    item.status = ItemStatus.DONE;
                    item.downloadStatus = item.status;
                    item.percent = 100;
                    item.progress = 100;
                    item.speed = 0;
                    item.bytes = savedBytes;
                    item.totalBytes = savedBytes;
                    item.message = saved.visibilityRisk
                            ? "已保存（非原子提交，存在可见性风险）"
                            : saved.tempCleanupFailed ? "已保存（临时文件清理失败）"
                            : !saved.mediaLibraryVisibilityConfirmed
                            ? "已保存（媒体库索引待系统扫描确认）" : "";
                    success++;
                } catch (Exception e) {
                    Log.w("DownloadCenter", "download failed: " + e.getClass().getSimpleName(), e);
                    item.status = ItemStatus.FAILED;
                    item.downloadStatus = item.status;
                    item.speed = 0;
                    item.publishState = "FAILED";
                    item.diagnostic = e.getMessage() == null
                            ? e.getClass().getSimpleName() : e.getMessage();
                    if (e instanceof Downloader.PublishVerifyException) {
                        item.publishState = Downloader.PublishVerifyException.STATE;
                        item.atomicPublish = false;
                        item.diagnostic = e.getMessage() == null ? "" : e.getMessage();
                    }
                    if (e instanceof HttpStatusException) {
                        int status = ((HttpStatusException) e).status;
                        item.httpStatus = status;
                        if (status == 401 || status == 403 || status == 410) {
                            item.mediaUrlMaybeStale = true;
                        }
                    }
                    item.message = item.mediaUrlMaybeStale
                            ? "媒体链接可能已失效，请刷新解析后重试（HTTP " + item.httpStatus + "）"
                            : friendlyError(e);
                    lastError = item.message;
                }
                publishProgress(items, item.status == ItemStatus.DONE
                        ? "已完成 " + (i + 1) + "/" + items.size()
                        : "下载遇到问题 " + (i + 1) + "/" + items.size());
            }

            State finished = snapshotState(items, false);
            finished.total = items.size();
            finished.finished = success;
            finished.percent = items.isEmpty() ? 0
                    : Math.round(success * 100f / items.size());
            if (success == 0) {
                finished.error = true;
                finished.resultMessage = "下载失败：" + (lastError == null ? "未知错误" : lastError);
            } else if (success < items.size()) {
                finished.resultMessage = "已保存 " + success + " 个文件（" + (items.size() - success) + " 个失败）";
            } else {
                int riskCount = 0;
                int cleanupFailedCount = 0;
                int scanPendingCount = 0;
                for (TaskState item : items) {
                    if (item.status != ItemStatus.DONE) {
                        continue;
                    }
                    if (item.visibilityRisk) {
                        riskCount++;
                    } else if (item.tempCleanupFailed) {
                        cleanupFailedCount++;
                    } else if (!item.mediaLibraryVisibilityConfirmed) {
                        scanPendingCount++;
                    }
                }
                if (riskCount > 0) {
                    finished.resultMessage = "已保存 " + success + " 个文件（含 " + riskCount
                            + " 个非原子提交，存在可见性风险）";
                } else if (cleanupFailedCount > 0) {
                    finished.resultMessage = "已保存 " + success + " 个文件（"
                            + cleanupFailedCount + " 个临时文件清理失败）";
                } else if (scanPendingCount > 0) {
                    finished.resultMessage = "已保存 " + success + " 个文件（媒体库索引待系统扫描确认）";
                } else {
                    finished.resultMessage = items.size() == 1
                            ? "已保存到相册" : "已保存 " + success + " 个文件到相册";
                }
            }
            publish(finished);
        });
    }

    static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }

    static final class Stream implements Closeable {
        final Response response;
        final InputStream input;
        final long length;

        Stream(Response response, InputStream input, long length) {
            this.response = response;
            this.input = input;
            this.length = length;
        }

        @Override
        public void close() {
            try {
                input.close();
            } catch (IOException ignored) {
            }
            if (response != null) {
                response.close();
            }
        }
    }

    /** 单跳执行器：生产为 OkHttp Call，测试可注入假响应验证逐跳校验/请求头/循环检测。 */
    interface HopExecutor {
        Response execute(Request request) throws IOException;
    }

    private Stream openStream(TaskState item) throws IOException {
        return openStream(item, hopExecutor);
    }

    static Stream openStream(TaskState item, HopExecutor executor) throws IOException {
        MediaPurpose purpose = item.kind == Kind.VIDEO ? MediaPurpose.VIDEO : MediaPurpose.IMAGE;
        HttpUrl url = DownloadRedirectPolicy.validateInitial(
                item.sourceUrl, item.platformType, purpose);
        Set<String> visited = new HashSet<>();
        visited.add(url.toString());
        int redirects = 0;
        while (true) {
            Request request = buildDownloadRequest(url, item.platformType);
            Response response = executor.execute(request);
            int code = response.code();
            if (code >= 300 && code < 400) {
                String location = response.header("Location");
                response.close();
                if (redirects >= DownloadRedirectPolicy.MAX_REDIRECTS) {
                    throw new IOException("REDIRECT_TOO_MANY: 重定向次数超过上限");
                }
                url = DownloadRedirectPolicy.resolveRedirect(url, location, item.platformType,
                        visited, purpose);
                redirects++;
                continue;
            }
            if (code < 200 || code >= 300) {
                response.close();
                throw new HttpStatusException(code);
            }
            ResponseBody body = response.body();
            if (body == null) {
                response.close();
                throw new IOException("空响应");
            }
            return new Stream(response, body.byteStream(), body.contentLength());
        }
    }

    /**
     * 每一跳重新构造请求头：绝不携带 Cookie/Authorization；仅平台自有域名附带平台 Referer，
     * CDN 域名不发送 Referer，避免平台 Referer 泄漏给不受信任目标。
     */
    static Request buildDownloadRequest(HttpUrl url, PlatformType platform) {
        Request.Builder builder = new Request.Builder().url(url).get()
                .header("User-Agent", DownloadRedirectPolicy.userAgent(platform));
        if (DownloadRedirectPolicy.isPlatformOwnedHost(platform, url.host())) {
            builder.header("Referer", DownloadRedirectPolicy.referer(platform));
        }
        return builder.build();
    }

    private void onFileProgress(TaskState item, List<TaskState> items, long done, long totalBytes) {
        long now = System.currentTimeMillis();
        if (item.lastTick > 0 && now > item.lastTick) {
            long delta = done - item.lastBytes;
            item.speed = Math.max(0, delta * 1000L / (now - item.lastTick));
        }
        item.lastTick = now;
        item.lastBytes = done;
        item.bytes = Math.max(0, done);
        if (totalBytes > 0) {
            item.totalBytes = totalBytes;
        }
        if (item.totalBytes > 0) {
            item.percent = (int) Math.min(99, done * 100L / item.totalBytes);
        } else {
            item.percent = 0;
        }
        item.progress = item.percent;
        publishProgress(items, "正在下载");
    }

    private void publishProgress(List<TaskState> items, String text) {
        State progress = snapshotState(items, true);
        progress.text = text;
        publish(progress);
    }

    private State snapshotState(List<TaskState> items, boolean running) {
        State snapshot = new State();
        snapshot.running = running;
        snapshot.total = items.size();
        snapshot.tasks = copyItems(items);
        snapshot.finished = 0;
        int sum = 0;
        for (TaskState item : snapshot.tasks) {
            if (item.status == ItemStatus.DONE) {
                snapshot.finished++;
                sum += 100;
            } else if (item.status == ItemStatus.DOWNLOADING) {
                sum += Math.max(0, Math.min(99, item.percent));
            }
        }
        snapshot.percent = items.isEmpty() ? 0 : Math.min(99, sum / items.size());
        return snapshot;
    }

    private void publish(State next) {
        final State snapshot = copy(next);
        state = next;
        main.post(() -> {
            for (Listener listener : listeners) {
                listener.onState(copy(snapshot));
            }
        });
    }

    private static List<TaskState> copyItems(List<TaskState> source) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>();
        }
        List<TaskState> target = new ArrayList<>(source.size());
        for (TaskState item : source) {
            target.add(copyItem(item));
        }
        return target;
    }

    private static TaskState copyItem(TaskState source) {
        TaskState target = new TaskState(source);
        target.status = source.status;
        target.downloadStatus = source.downloadStatus;
        target.percent = source.percent;
        target.progress = source.progress;
        target.bytes = source.bytes;
        target.totalBytes = source.totalBytes;
        target.speed = source.speed;
        target.message = source.message;
        target.atomicPublish = source.atomicPublish;
        target.visibilityRisk = source.visibilityRisk;
        target.tempCleanupFailed = source.tempCleanupFailed;
        target.mediaLibraryVisibilityConfirmed = source.mediaLibraryVisibilityConfirmed;
        target.publishState = source.publishState;
        target.diagnostic = source.diagnostic;
        target.httpStatus = source.httpStatus;
        target.mediaUrlMaybeStale = source.mediaUrlMaybeStale;
        return target;
    }

    private static State copy(State source) {
        State target = new State();
        target.running = source.running;
        target.text = source.text;
        target.percent = source.percent;
        target.finished = source.finished;
        target.total = source.total;
        target.resultMessage = source.resultMessage;
        target.error = source.error;
        target.tasks = source.tasks == null
                ? new ArrayList<>() : copyItems(source.tasks);
        return target;
    }

    private static String friendlyError(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        if (message.startsWith("HTTP ")) {
            return "服务器返回 " + message.substring(5);
        }
        return message;
    }
}
package com.douyinparse.app.core.cookie;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WebView Cookie 清理状态机（纯 Java，可单测）：
 * - setCookie 是异步 API，必须等待全部 ValueCallback 完成后才能 flush；
 * - 超时时跳过 flush，明确标记 flushSkipped，绝不报告完全成功；
 * - 超时后的迟到回调不得改变最终结果，只记录 lateCallbacks；
 * - 重复回调只计数，不重复扣减 pending；返回 false 或抛异常计入 failures/exceptions；
 * - 一旦进入 flush 阶段即先占位 finished，避免超时与 flush 并发时交付矛盾结果。
 */
public final class WebViewCookieCleanupSession {

    public enum Status {
        COMPLETED,
        PARTIAL_FAILURE,
        TIMEOUT,
        FLUSH_FAILED,
        UNAVAILABLE
    }

    public interface Sink {
        void setCookie(String url, String value, Callback callback);

        void flush();
    }

    public interface Callback {
        void onResult(boolean success);
    }

    public interface Listener {
        void onFinished(Result result);
    }

    public static final class Entry {
        public final String url;
        public final String value;

        public Entry(String url, String value) {
            this.url = url;
            this.value = value;
        }
    }

    public static final class Result {
        public final Status status;
        public final int attempted;
        public final int completed;
        public final int failures;
        public final int exceptions;
        public final int lateCallbacks;
        public final boolean timedOut;
        public final boolean flushPerformed;
        public final boolean flushSkipped;
        public final boolean flushFailed;
        public final String diagnostic;

        Result(Status status, int attempted, int completed, int failures, int exceptions,
               int lateCallbacks, boolean timedOut, boolean flushPerformed, boolean flushSkipped,
               boolean flushFailed, String diagnostic) {
            this.status = status == null ? Status.PARTIAL_FAILURE : status;
            this.attempted = attempted;
            this.completed = completed;
            this.failures = failures;
            this.exceptions = exceptions;
            this.lateCallbacks = lateCallbacks;
            this.timedOut = timedOut;
            this.flushPerformed = flushPerformed;
            this.flushSkipped = flushSkipped;
            this.flushFailed = flushFailed;
            this.diagnostic = diagnostic == null ? "" : diagnostic;
        }

        public boolean isCompleteSuccess() {
            return status == Status.COMPLETED
                    && !timedOut && flushPerformed && !flushSkipped && !flushFailed
                    && failures == 0 && exceptions == 0;
        }
    }

    private final Sink sink;
    private final Listener listener;
    private final Object lock = new Object();
    private final List<AtomicBoolean> callbackOnce = new ArrayList<>();

    private int attempted;
    private int completed;
    private int failures;
    private int exceptions;
    private int pending;
    private int lateCallbacks;
    private boolean issuing;
    private boolean started;
    private boolean finished;

    public WebViewCookieCleanupSession(Sink sink, Listener listener) {
        this.sink = sink;
        this.listener = listener;
    }

    public void start(List<Entry> entries) {
        synchronized (lock) {
            if (started) {
                return;
            }
            started = true;
            issuing = true;
        }
        List<Entry> safe = entries == null ? new ArrayList<>() : entries;
        for (Entry entry : safe) {
            synchronized (lock) {
                attempted++;
                pending++;
            }
            AtomicBoolean once = new AtomicBoolean(false);
            synchronized (lock) {
                callbackOnce.add(once);
            }
            try {
                sink.setCookie(entry.url, entry.value, success -> onCallback(once, success));
            } catch (RuntimeException e) {
                synchronized (lock) {
                    exceptions++;
                    pending--;
                    completed++;
                }
            }
        }
        boolean shouldFinish;
        synchronized (lock) {
            issuing = false;
            shouldFinish = pending == 0 && !finished;
        }
        if (shouldFinish) {
            finishComplete();
        }
    }

    private void onCallback(AtomicBoolean once, boolean success) {
        boolean duplicate = !once.compareAndSet(false, true);
        boolean shouldFinish = false;
        synchronized (lock) {
            if (finished || duplicate) {
                lateCallbacks++;
                return;
            }
            completed++;
            if (!success) {
                failures++;
            }
            pending--;
            if (pending == 0 && !issuing && !finished) {
                shouldFinish = true;
            }
        }
        if (shouldFinish) {
            finishComplete();
        }
    }

    /** 当前已记录的迟到回调数（只读诊断，不改变已交付 Result 快照）。 */
    public int getLateCallbackCount() {
        synchronized (lock) {
            return lateCallbacks;
        }
    }

    /** 超时策略：跳过 flush，记录原因并结束；迟到回调只增加 lateCallbacks。 */
    public void onTimeout() {
        Result result;
        synchronized (lock) {
            if (finished || !started) {
                return;
            }
            finished = true;
            result = snapshot(Status.TIMEOUT, true, false, true, false,
                    "COOKIE_CLEANUP_TIMEOUT: pendingCallbacks=" + Math.max(0, pending)
                            + " flushSkipped=true");
        }
        notifyListener(result);
    }

    private void finishComplete() {
        // 先占位 finished：flush 一旦开始，超时回调不得再交付“已跳过 flush”的矛盾结果。
        synchronized (lock) {
            if (finished) {
                return;
            }
            finished = true;
        }
        boolean flushFailed = false;
        try {
            sink.flush();
        } catch (RuntimeException e) {
            flushFailed = true;
        }
        Result result;
        synchronized (lock) {
            Status status;
            String diagnostic;
            if (flushFailed) {
                status = Status.FLUSH_FAILED;
                diagnostic = "COOKIE_FLUSH_EXCEPTION";
            } else if (failures > 0 || exceptions > 0) {
                status = Status.PARTIAL_FAILURE;
                diagnostic = "COOKIE_CLEANUP_PARTIAL_FAILURE";
            } else {
                status = Status.COMPLETED;
                diagnostic = "COOKIE_CLEANUP_COMPLETED";
            }
            result = snapshot(status, false, true, false, flushFailed, diagnostic);
        }
        notifyListener(result);
    }

    private Result snapshot(Status status, boolean timedOut, boolean flushPerformed,
                            boolean flushSkipped, boolean flushFailed, String diagnostic) {
        return new Result(status, attempted, completed, failures, exceptions, lateCallbacks,
                timedOut, flushPerformed, flushSkipped, flushFailed, diagnostic);
    }

    private void notifyListener(Result result) {
        if (listener != null) {
            try {
                listener.onFinished(result);
            } catch (RuntimeException ignored) {
                // 监听器异常不得破坏状态机或调用方线程。
            }
        }
    }
}

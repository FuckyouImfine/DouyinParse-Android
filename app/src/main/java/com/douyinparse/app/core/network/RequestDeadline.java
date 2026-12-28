package com.douyinparse.app.core.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import okhttp3.Call;

/**
 * 快手请求共享的单次 15 秒单调时钟 Deadline 与请求级活动 Call 注册表。
 *
 * - 一个 Deadline 覆盖短链重定向、DNS 有界等待、页面请求、页面内重定向、重试、回退与流式读取；
 * - 任何组件只能读取剩余预算，不能延长或重置；
 * - 请求级注册表不是静态全局表，每个 Call 用唯一 token 注册，旧跳迟到注销不会误取消新 Call；
 * - {@link #cancelActiveCalls()} 只取消当前已注册的活动 Call，Deadline 仍可继续使用；
 * - {@link #terminate()} / {@link #cancel()} / {@link #close()} 终止整个 Deadline：
 *   原子设置终止状态、取消全部活动 Call、拒绝之后的注册与网络请求，重复调用幂等；
 * - 到期（含 watchdog）采用与终止相同的原子状态迁移，但保留 timedOut 原因供上层区分超时与用户取消。
 */
public final class RequestDeadline {

    public static final long DEFAULT_TIMEOUT_MS = 15_000L;

    private static final class SchedulerHolder {
        private static final ScheduledThreadPoolExecutor SCHEDULER = createScheduler();
    }

    private final long timeoutNanos;
    private final long startNanos;
    private final LongSupplier nanoClock;
    private final Object lock = new Object();
    private final Map<Long, Call> activeCalls = new LinkedHashMap<>();
    private long nextToken;
    private boolean terminated;
    private boolean cancelled;
    private boolean timedOut;
    private ScheduledFuture<?> watchdog;

    public RequestDeadline() {
        this(DEFAULT_TIMEOUT_MS, System::nanoTime);
    }

    public RequestDeadline(long timeoutMs) {
        this(timeoutMs, System::nanoTime);
    }

    RequestDeadline(long timeoutMs, LongSupplier nanoClock) {
        long safeTimeoutMs = Math.max(1L, timeoutMs);
        this.timeoutNanos = TimeUnit.MILLISECONDS.toNanos(safeTimeoutMs);
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        this.startNanos = this.nanoClock.getAsLong();
    }

    public long timeoutMillis() {
        return TimeUnit.NANOSECONDS.toMillis(timeoutNanos);
    }

    /**
     * 剩余毫秒；到期时原子迁移为超时终止状态、取消活动 Call 并返回 0。
     */
    public long remainingMillis() {
        long remainingNanos;
        List<Call> expiredCalls = null;
        synchronized (lock) {
            if (terminated) {
                return 0L;
            }
            remainingNanos = remainingNanosLocked();
            if (remainingNanos <= 0L) {
                expiredCalls = terminateLocked(false);
                remainingNanos = 0L;
            }
        }
        cancelCalls(expiredCalls);
        return remainingNanos <= 0L ? 0L : (remainingNanos + 999_999L) / 1_000_000L;
    }

    public boolean isExpired() {
        List<Call> expiredCalls = null;
        boolean expired;
        synchronized (lock) {
            if (cancelled || timedOut || terminated) {
                expired = true;
            } else if (remainingNanosLocked() <= 0L) {
                expiredCalls = terminateLocked(false);
                expired = true;
            } else {
                expired = false;
            }
        }
        cancelCalls(expiredCalls);
        return expired;
    }

    /** 是否由显式取消/整体终止进入终止状态（超时到期不置位，便于上层区分超时与取消）。 */
    public boolean isCancelled() {
        synchronized (lock) {
            return cancelled;
        }
    }

    /** 整个 Deadline 是否已终止；超时到期与显式取消均置位，终止后拒绝新的 Call 注册。 */
    public boolean isTerminated() {
        synchronized (lock) {
            return terminated;
        }
    }

    /**
     * 检查是否仍有预算；如已到期或已终止，则进入原子终止状态并返回 false。
     */
    public boolean ensureActive() {
        List<Call> expiredCalls = null;
        boolean active;
        synchronized (lock) {
            active = !terminated && remainingNanosLocked() > 0L;
            if (!active && !terminated) {
                expiredCalls = terminateLocked(false);
            }
        }
        cancelCalls(expiredCalls);
        return active;
    }

    /**
     * 终止整个 Deadline：原子设置终止状态、取消全部活动 Call、拒绝后续注册。
     * 重复调用幂等；一旦终止，即使剩余时间未用完也不可再次使用。
     */
    public void terminate() {
        List<Call> snapshot;
        synchronized (lock) {
            snapshot = terminateLocked(true);
        }
        cancelCalls(snapshot);
    }

    /** 兼容旧调用语义：等同于终止整个 Deadline。 */
    public void cancel() {
        terminate();
    }

    /**
     * 为单次 Call 注册活动句柄。注册与终止使用同一把锁：
     * 终止前已注册的 Call 会被终止快照取消，终止后到达的注册立即被拒绝并取消该 Call。
     */
    public CallRegistration registerActiveCall(Call call) {
        if (call == null) {
            throw new IllegalArgumentException("call == null");
        }
        long token = 0L;
        boolean rejected;
        List<Call> expiredCalls = null;
        synchronized (lock) {
            if (terminated || remainingNanosLocked() <= 0L) {
                rejected = true;
                if (!terminated) {
                    expiredCalls = terminateLocked(false);
                }
            } else {
                token = ++nextToken;
                activeCalls.put(token, call);
                rejected = false;
            }
        }
        if (rejected) {
            cancelQuietly(call);
            cancelCalls(expiredCalls);
            return CallRegistration.rejected(call);
        }
        return CallRegistration.registered(token, call);
    }

    /**
     * 幂等注销指定 token 的 Call；只移除仍由该 token 持有的同一 Call。
     */
    public void unregisterActiveCall(CallRegistration registration) {
        if (registration == null || !registration.registered) {
            return;
        }
        synchronized (lock) {
            if (activeCalls.get(registration.token) == registration.call) {
                activeCalls.remove(registration.token);
            }
        }
    }

    /**
     * 仅取消当前已注册的活动 Call 并清空注册表；不改变 Deadline 状态，Deadline 仍可继续使用。
     * 只应终止整个请求时须使用 {@link #terminate()}。
     */
    public void cancelActiveCalls() {
        List<Call> snapshot;
        synchronized (lock) {
            if (activeCalls.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(activeCalls.values());
            activeCalls.clear();
        }
        cancelCalls(snapshot);
    }

    /**
     * 在剩余预算到期时自动触发一次原子超时终止（共享单线程 daemon 调度器，按需创建）。
     */
    public void armExpiryWatchdog() {
        List<Call> expiredCalls = null;
        synchronized (lock) {
            if (terminated || watchdog != null) {
                return;
            }
            long remaining = remainingNanosLocked();
            if (remaining <= 0L) {
                expiredCalls = terminateLocked(false);
            } else {
                try {
                    watchdog = SchedulerHolder.SCHEDULER.schedule(this::timeout,
                            remaining, TimeUnit.NANOSECONDS);
                } catch (RuntimeException e) {
                    return;
                }
            }
        }
        cancelCalls(expiredCalls);
    }

    /** 关闭 Deadline：按整体终止语义取消活动 Call 与已安排的超时任务。 */
    public void close() {
        terminate();
    }

    private void timeout() {
        List<Call> snapshot;
        synchronized (lock) {
            snapshot = terminateLocked(false);
        }
        cancelCalls(snapshot);
    }

    /**
     * 调用方必须持有 lock。返回需要取消的活动 Call 列表；无活动 Call 时返回 null。
     */
    private List<Call> terminateLocked(boolean explicitCancel) {
        if (explicitCancel) {
            cancelled = true;
        } else if (!cancelled) {
            timedOut = true;
        }
        terminated = true;
        ScheduledFuture<?> pending = watchdog;
        watchdog = null;
        if (pending != null) {
            pending.cancel(false);
        }
        if (activeCalls.isEmpty()) {
            return null;
        }
        List<Call> snapshot = new ArrayList<>(activeCalls.values());
        activeCalls.clear();
        return snapshot;
    }

    private long remainingNanosLocked() {
        if (terminated) {
            return 0L;
        }
        return timeoutNanos - (nanoClock.getAsLong() - startNanos);
    }

    private static void cancelCalls(List<Call> calls) {
        if (calls == null || calls.isEmpty()) {
            return;
        }
        for (Call call : calls) {
            cancelQuietly(call);
        }
    }

    private static void cancelQuietly(Call call) {
        try {
            call.cancel();
        } catch (RuntimeException ignored) {
            // 单个 Call 取消失败不能阻断其他 Call 的取消或调用方线程。
        }
    }

    private static ScheduledThreadPoolExecutor createScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
                new ThreadFactory() {
                    private final AtomicInteger seq = new AtomicInteger(1);

                    @Override
                    public Thread newThread(Runnable runnable) {
                        Thread thread = new Thread(runnable,
                                "kuaishou-deadline-" + seq.getAndIncrement());
                        thread.setDaemon(true);
                        return thread;
                    }
                });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    public static final class CallRegistration {
        private final long token;
        private final Call call;
        private final boolean registered;

        private CallRegistration(long token, Call call, boolean registered) {
            this.token = token;
            this.call = call;
            this.registered = registered;
        }

        static CallRegistration registered(long token, Call call) {
            return new CallRegistration(token, call, true);
        }

        static CallRegistration rejected(Call call) {
            return new CallRegistration(0L, call, false);
        }

        public boolean isRegistered() {
            return registered;
        }
    }
}
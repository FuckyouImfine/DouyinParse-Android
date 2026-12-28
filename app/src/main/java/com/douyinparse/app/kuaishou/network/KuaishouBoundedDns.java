package com.douyinparse.app.kuaishou.network;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.security.NetworkAddressPolicy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.Dns;

/**
 * 快手有界异步 DNS（P0-2）。
 *
 * - 固定 1 个守护 DNS worker 与容量 1 的串行队列；
 * - 每个 lookup 的调用线程最多等待 min(本次请求剩余 deadline, 3000ms)；
 * - 入队前及等待期间复查共享 Deadline，取消/到期后尽快唤醒等待线程并丢弃过期结果；
 * - 单次 DNS 超时只取消当前活动 Call（A 语义），不终止整个 15 秒 Deadline；
 * - 同步 InetAddress.getAllByName 无法保证被 Call.cancel() 硬中断，本类不宣称能够硬中断，
 *   在底层查询卡住时通过“单 worker + fail-fast 后续查询”隔离，不创建新线程；
 * - close() 拒绝新查询、唤醒全部等待者并终止 worker；
 * - 结果仍经过 NetworkAddressPolicy.requirePublic 公网地址校验。
 */
public final class KuaishouBoundedDns implements Dns, AutoCloseable {

    /** 单次 DNS 查询的固定超时值；不重置、不延长请求总 15 秒 Deadline。 */
    public static final long KUAISHOU_DNS_LOOKUP_TIMEOUT_MS = 3_000L;
    private static final long WAIT_POLL_MS = 20L;

    private final NetworkAddressPolicy.Resolver resolver;
    private final long lookupTimeoutMs;
    private final BlockingQueue<LookupTask> queue = new ArrayBlockingQueue<>(1);
    private final Object stateLock = new Object();
    private LookupTask inFlight;
    private Thread worker;
    private boolean closed;

    public KuaishouBoundedDns() {
        this(InetAddress::getAllByName, KUAISHOU_DNS_LOOKUP_TIMEOUT_MS);
    }

    public KuaishouBoundedDns(NetworkAddressPolicy.Resolver resolver) {
        this(resolver, KUAISHOU_DNS_LOOKUP_TIMEOUT_MS);
    }

    public KuaishouBoundedDns(NetworkAddressPolicy.Resolver resolver, long lookupTimeoutMs) {
        this.resolver = resolver == null ? InetAddress::getAllByName : resolver;
        this.lookupTimeoutMs = Math.max(1L, lookupTimeoutMs);
    }

    /** 绑定到某个请求共享 Deadline 的 OkHttp Dns 视图；共享同一个 worker/队列。 */
    public Dns boundTo(RequestDeadline deadline) {
        return hostname -> lookup(hostname, deadline);
    }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        return lookup(hostname, null);
    }

    public List<InetAddress> lookup(String hostname, RequestDeadline deadline)
            throws UnknownHostException {
        if (hostname == null || hostname.trim().isEmpty()) {
            throw new UnknownHostException("DNS 域名无效");
        }
        long waitMs = lookupTimeoutMs;
        if (deadline != null) {
            if (deadline.isCancelled()) {
                throw new UnknownHostException("DNS_CANCELLED");
            }
            if (!deadline.ensureActive()) {
                throw new UnknownHostException("DNS_DEADLINE_EXPIRED");
            }
            long remaining = deadline.remainingMillis();
            if (remaining <= 0L) {
                throw new UnknownHostException("DNS_DEADLINE_EXPIRED");
            }
            waitMs = Math.min(waitMs, remaining);
        }
        final LookupTask task = new LookupTask(hostname.trim());
        synchronized (stateLock) {
            if (closed) {
                throw new UnknownHostException("DNS_CLOSED");
            }
            if (inFlight != null) {
                // 已有查询在途（包括底层 resolver 卡住）：立即失败关闭，不排队堆积。
                throw new UnknownHostException("DNS_BUSY");
            }
            // 入队前再次检查 Deadline，避免到期后仍提交新查询或创建 worker。
            if (deadline != null) {
                if (deadline.isCancelled()) {
                    throw new UnknownHostException("DNS_CANCELLED");
                }
                if (!deadline.ensureActive()) {
                    throw new UnknownHostException("DNS_DEADLINE_EXPIRED");
                }
                long remaining = deadline.remainingMillis();
                if (remaining <= 0L) {
                    throw new UnknownHostException("DNS_DEADLINE_EXPIRED");
                }
                waitMs = Math.min(waitMs, remaining);
            }
            if (worker == null || !worker.isAlive()) {
                worker = new Thread(this::workerLoop, "kuaishou-dns-worker");
                worker.setDaemon(true);
                worker.start();
            }
            inFlight = task;
            if (!queue.offer(task)) {
                inFlight = null;
                throw new UnknownHostException("DNS_BUSY");
            }
        }
        long waitNanos = TimeUnit.MILLISECONDS.toNanos(waitMs);
        long waitStartNanos = System.nanoTime();
        try {
            while (true) {
                if (isClosed()) {
                    throw new UnknownHostException("DNS_CLOSED");
                }
                if (task.abandoned) {
                    throw taskErrorOr(task, "DNS_CLOSED");
                }
                if (deadline != null) {
                    if (deadline.isCancelled()) {
                        throw new UnknownHostException("DNS_CANCELLED");
                    }
                    if (!deadline.ensureActive()) {
                        throw new UnknownHostException("DNS_TIMEOUT");
                    }
                }
                long remainingWaitNanos = waitNanos - (System.nanoTime() - waitStartNanos);
                if (remainingWaitNanos <= 0L) {
                    if (deadline != null) {
                        // 单次 DNS 查询超时属于当前 Call 失败，仅取消活动 Call，不终止共享总预算。
                        deadline.cancelActiveCalls();
                    }
                    // 不提前清空 inFlight：worker 仍持有该任务，后续 lookup 必须 fail-fast。
                    throw new UnknownHostException("DNS_TIMEOUT");
                }
                long sliceMs = Math.min(WAIT_POLL_MS,
                        Math.max(1L, (remainingWaitNanos + 999_999L) / 1_000_000L));
                if (task.done.await(sliceMs, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (deadline != null) {
                deadline.cancelActiveCalls();
            }
            throw new UnknownHostException("DNS_INTERRUPTED");
        }
        if (isClosed()) {
            throw new UnknownHostException("DNS_CLOSED");
        }
        // 即使 worker 恰好在 Deadline 终止边界完成，也丢弃过期结果。
        if (deadline != null) {
            if (deadline.isCancelled()) {
                throw new UnknownHostException("DNS_CANCELLED");
            }
            if (!deadline.ensureActive()) {
                throw new UnknownHostException("DNS_TIMEOUT");
            }
        }
        if (task.error != null) {
            throw task.error;
        }
        if (task.addresses == null) {
            throw new UnknownHostException("DNS_ERROR");
        }
        NetworkAddressPolicy.requirePublic(hostname, task.addresses);
        return Arrays.asList(task.addresses);
    }

    @Override
    public void close() {
        LookupTask toWake;
        Thread toInterrupt;
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            closed = true;
            toWake = inFlight;
            inFlight = null;
            queue.clear();
            toInterrupt = worker;
            worker = null;
        }
        if (toWake != null) {
            toWake.abandon("DNS_CLOSED");
        }
        if (toInterrupt != null) {
            toInterrupt.interrupt();
        }
    }

    private boolean isClosed() {
        synchronized (stateLock) {
            return closed;
        }
    }

    private static UnknownHostException taskErrorOr(LookupTask task, String fallback) {
        UnknownHostException error = task.error;
        if (error != null) {
            return error;
        }
        return new UnknownHostException(fallback);
    }

    private void workerLoop() {
        while (true) {
            if (isClosed()) {
                return;
            }
            LookupTask task;
            try {
                task = queue.take();
            } catch (InterruptedException e) {
                return;
            }
            task.run();
        }
    }

    private void clearInFlight(LookupTask task) {
        synchronized (stateLock) {
            if (inFlight == task) {
                inFlight = null;
            }
        }
    }

    private final class LookupTask implements Runnable {
        private final String hostname;
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile InetAddress[] addresses;
        private volatile UnknownHostException error;
        private volatile boolean abandoned;

        private LookupTask(String hostname) {
            this.hostname = hostname;
        }

        void abandon(String reason) {
            if (abandoned) {
                return;
            }
            abandoned = true;
            if (error == null) {
                error = new UnknownHostException(reason);
            }
            done.countDown();
        }

        @Override
        public void run() {
            try {
                if (abandoned) {
                    return;
                }
                InetAddress[] resolved = resolver.resolve(hostname);
                if (!abandoned) {
                    addresses = resolved;
                }
            } catch (UnknownHostException e) {
                if (!abandoned) {
                    error = e;
                }
            } catch (RuntimeException | Error e) {
                if (!abandoned) {
                    error = new UnknownHostException("DNS_ERROR");
                }
            } finally {
                clearInFlight(this);
                done.countDown();
            }
        }
    }
}
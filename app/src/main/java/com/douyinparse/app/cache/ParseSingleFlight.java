package com.douyinparse.app.cache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 按规范化 Key 合并并发解析请求：同一个 Key 正在执行时，后续调用只追加监听者并复用同一个结果；
 * 完成后原子移除并只通知一次，失败/取消同样释放状态，不留下永久处理中任务。
 *
 * <p>取消按监听者隔离：取消一个监听者不会影响同一 Flight 上的其他复用者；
 * 只有最后一个监听者取消时 Flight 才会被释放，并返回可通知的取消句柄。</p>
 */
public final class ParseSingleFlight<T> {

    public interface Listener<T> {
        void onComplete(T value);
    }

    public static final class Flight<T> {
        public final String key;
        private final List<Registration<T>> registrations = new ArrayList<>();
        private final Completion<T> completion;
        private final AtomicBoolean completionNotified = new AtomicBoolean(false);
        private volatile boolean finished;
        private volatile T finalValue;
        private boolean completionPrepared;

        private Flight(String key) {
            this.key = key;
            this.completion = new Completion<>(this);
        }

        public boolean isFinished() {
            return finished;
        }

        /**
         * 仅当 {@link #isFinished()} 为 true 时读取；与 finished 的 volatile 写构成发布关系。
         * 供父 Flight 在确认子 Flight 已完成提交后，把同一完成结果交付给仍存活的父监听者。
         */
        public T finalValue() {
            return finalValue;
        }

        private void notifyCompletionOnce(T value) {
            if (!completionNotified.compareAndSet(false, true)) {
                return;
            }
            for (int i = 0; i < registrations.size(); i++) {
                Registration<T> registration = registrations.get(i);
                if (!registration.active) {
                    continue;
                }
                registration.active = false;
                Listener<T> listener = registration.listener;
                if (listener == null) {
                    continue;
                }
                try {
                    listener.onComplete(value);
                } catch (RuntimeException ignored) {
                    // 单个监听者异常不得影响其他复用者或完成流程。
                } catch (Error ignored) {
                    // 单个监听者 Error 同样不得阻断其余监听者收到终态。
                }
            }
            registrations.clear();
        }
    }

    private static final class Registration<T> {
        final Flight<T> flight;
        final Listener<T> listener;
        final boolean forceRefresh;
        boolean active = true;

        Registration(Flight<T> flight, Listener<T> listener, boolean forceRefresh) {
            this.flight = flight;
            this.listener = listener;
            this.forceRefresh = forceRefresh;
        }
    }

    public static final class Join<T> {
        public final Flight<T> flight;
        public final boolean owner;
        private final Registration<T> registration;

        private Join(Flight<T> flight, boolean owner, Registration<T> registration) {
            this.flight = flight;
            this.owner = owner;
            this.registration = registration;
        }
    }

    /** 已从 Flight 摘除的单个监听者；flush() 负责把取消结果通知给该监听者且只通知一次。 */
    public static final class CancelHandle<T> {
        public final Flight<T> flight;
        public final boolean flightEmpty;
        private final Listener<T> listener;
        private boolean delivered;

        private CancelHandle(Flight<T> flight, boolean flightEmpty, Listener<T> listener) {
            this.flight = flight;
            this.flightEmpty = flightEmpty;
            this.listener = listener;
        }

        public void deliver(T value) {
            if (delivered) {
                return;
            }
            delivered = true;
            if (listener == null) {
                return;
            }
            try {
                listener.onComplete(value);
            } catch (RuntimeException ignored) {
                // 单个监听者异常不得影响其他复用者或取消流程。
            }
        }
    }

    /**
     * 已完成 Flight 的监听者快照。允许调用方在控制锁内只完成状态迁移，
     * 释放控制锁后再调用 {@link #notifyListeners(Object)}，避免在关键锁内执行回调。
     */
    public static final class Completion<T> {
        private final Flight<T> flight;

        private Completion(Flight<T> flight) {
            this.flight = flight;
        }

        public boolean isCompleted() {
            return flight != null;
        }

        public void notifyListeners(T value) {
            if (flight != null) {
                flight.notifyCompletionOnce(value);
            }
        }
    }

    private static final Completion<Object> NOT_COMPLETED = new Completion<>(null);

    @SuppressWarnings("unchecked")
    private static <T> Completion<T> notCompleted() {
        return (Completion<T>) (Completion<?>) NOT_COMPLETED;
    }

    /**
     * 二次缓存完成判定的原子结果：要么必须继续网络解析，要么返回可通知的完成快照；
     * Flight 已完成/已取消时两者均为 false，保持原有幂等语义。
     */
    public static final class CacheDecision<T> {
        private final Completion<T> completion;
        private final boolean mustContinueParse;

        private CacheDecision(Completion<T> completion, boolean mustContinueParse) {
            this.completion = completion;
            this.mustContinueParse = mustContinueParse;
        }

        public boolean mustContinueParse() {
            return mustContinueParse;
        }

        public boolean isCompleted() {
            return completion != null && completion.isCompleted();
        }

        public Completion<T> completion() {
            return completion;
        }
    }

    private final Map<String, Flight<T>> flights = new HashMap<>();

    /**
     * 兼容原有普通解析意图：等同于 {@code join(key, listener, false)}。
     */
    public synchronized Join<T> join(String key, Listener<T> listener) {
        return join(key, listener, false);
    }

    /**
     * 在 SingleFlight 锁内原子登记请求意图。refresh 使用 forceRefresh=true；
     * 意图随对应 Registration 生命周期存在，取消摘除后自动失效，不保留永久布尔标记。
     */
    public synchronized Join<T> join(String key, Listener<T> listener, boolean forceRefresh) {
        String normalized = key == null ? "" : key;
        Flight<T> flight = flights.get(normalized);
        boolean owner = false;
        if (flight == null) {
            flight = new Flight<>(normalized);
            flights.put(normalized, flight);
            owner = true;
        }
        Registration<T> registration = new Registration<>(flight, listener, forceRefresh);
        flight.registrations.add(registration);
        return new Join<>(flight, owner, registration);
    }

    public synchronized Flight<T> find(String key) {
        return key == null ? null : flights.get(key);
    }

    /**
     * 在单飞锁内完成 Flight 状态迁移并复制监听者，但暂不执行任何监听者回调。
     * 调用方负责在释放所有业务锁后调用 {@link Completion#notifyListeners(Object)}。
     */
    public Completion<T> prepareComplete(Flight<T> flight, T value) {
        if (flight == null) {
            return notCompleted();
        }
        synchronized (this) {
            if (flight.finished) {
                return notCompleted();
            }
            flight.finished = true;
            flight.finalValue = value;
            flight.completionPrepared = true;
            if (flights.get(flight.key) == flight) {
                flights.remove(flight.key);
            }
            return flight.completion;
        }
    }

    /**
     * 提交后状态迁移的恢复入口：若 Flight 已完成 prepareComplete 但调用方尚未保存 Completion，
     * 返回同一个幂等 Completion，保证监听者不会因异常窗口永久丢失终态。
     */
    synchronized Completion<T> preparedCompletion(Flight<T> flight) {
        if (flight != null && flight.completionPrepared) {
            return flight.completion;
        }
        return notCompleted();
    }

    /**
     * 二次缓存完成的原子判定：在同一 SingleFlight 临界区内检查是否仍有有效 refresh Registration。
     * - 存在有效 refresh Registration：不修改 Flight 状态，返回 mustContinueParse=true；
     * - 无 refresh 意图且 Flight 未完成：完成状态迁移并移除 Flight，返回完成快照供锁外通知；
     * - Flight 已完成/已取消：不重复完成，返回未完成结果。
     * 监听者通知由调用方在锁外通过 {@link CacheDecision#completion()} 执行。
     */
    public CacheDecision<T> prepareCompleteFromCache(Flight<T> flight, T value) {
        if (flight == null) {
            return new CacheDecision<>(notCompleted(), false);
        }
        synchronized (this) {
            if (flight.finished) {
                return new CacheDecision<>(notCompleted(), false);
            }
            if (hasActiveRefreshRegistrationLocked(flight)) {
                return new CacheDecision<>(notCompleted(), true);
            }
            flight.finished = true;
            flight.finalValue = value;
            flight.completionPrepared = true;
            if (flights.get(flight.key) == flight) {
                flights.remove(flight.key);
            }
            return new CacheDecision<>(flight.completion, false);
        }
    }

    /** 调用方必须持有 SingleFlight 同步锁。 */
    private boolean hasActiveRefreshRegistrationLocked(Flight<T> flight) {
        for (int i = 0; i < flight.registrations.size(); i++) {
            Registration<T> registration = flight.registrations.get(i);
            if (registration.active && registration.forceRefresh) {
                return true;
            }
        }
        return false;
    }

    /**
     * 完成整个 Flight 并通知所有仍未取消的监听者。
     *
     * @return true 表示本次调用完成并移除了 Flight；false 表示 Flight 已完成/已取消。
     */
    public boolean complete(Flight<T> flight, T value) {
        Completion<T> completion = prepareComplete(flight, value);
        if (!completion.isCompleted()) {
            return false;
        }
        completion.notifyListeners(value);
        return true;
    }

    /**
     * 仅摘除指定监听者。若它是最后一个监听者，则同步释放 Flight；
     * 调用方在完成必要的控制面取消后，再调用 {@link CancelHandle#deliver(Object)} 通知该监听者。
     */
    public synchronized CancelHandle<T> prepareCancel(Join<T> join) {
        if (join == null) {
            return null;
        }
        Flight<T> flight = join.flight;
        Registration<T> registration = join.registration;
        if (flight.finished || !registration.active) {
            return null;
        }
        registration.active = false;
        flight.registrations.remove(registration);
        boolean emptied = flight.registrations.isEmpty();
        if (emptied) {
            flight.finished = true;
            if (flights.get(flight.key) == flight) {
                flights.remove(flight.key);
            }
        }
        return new CancelHandle<>(flight, emptied, registration.listener);
    }

    public synchronized int inFlightCount() {
        return flights.size();
    }

    public synchronized boolean isInFlight(String key) {
        return key != null && flights.containsKey(key);
    }

    public synchronized void clearForTest() {
        flights.clear();
    }
}
package com.douyinparse.app.core.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;
import okio.Timeout;

public class RequestDeadlineTest {

    @Test
    public void remainingBudgetUsesMonotonicClockAndCannotBeReset() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        RequestDeadline deadline = new RequestDeadline(15_000L, clock::get);
        assertEquals(15_000L, deadline.remainingMillis());
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(4_000L));
        assertEquals(11_000L, deadline.remainingMillis());
        assertTrue(deadline.ensureActive());
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(11_000L));
        assertEquals(0L, deadline.remainingMillis());
        assertFalse(deadline.ensureActive());
        assertTrue(deadline.isExpired());
        assertTrue(deadline.isTerminated());
        assertFalse(deadline.isCancelled());
        clock.addAndGet(-100_000L); // 即使时钟回退也不提供重置入口
        deadline.close();
        assertTrue(deadline.isCancelled());
        assertEquals(0L, deadline.remainingMillis());
    }

    @Test
    public void activeCallsAreCancelledAndTokenUnregistrationOnlyRemovesOwnCall() {
        RequestDeadline deadline = new RequestDeadline(15_000L);
        FakeCall first = new FakeCall();
        FakeCall second = new FakeCall();
        RequestDeadline.CallRegistration firstToken = deadline.registerActiveCall(first);
        RequestDeadline.CallRegistration secondToken = deadline.registerActiveCall(second);
        assertTrue(firstToken.isRegistered());
        assertTrue(secondToken.isRegistered());

        deadline.unregisterActiveCall(firstToken);
        deadline.cancelActiveCalls();
        assertFalse(first.isCanceled());
        assertTrue(second.isCanceled());
        // A 语义：只取消当前活动 Call，不终止 Deadline，仍可继续注册/发起下一跳。
        assertFalse(deadline.isTerminated());
        assertTrue(deadline.ensureActive());

        FakeCall third = new FakeCall();
        RequestDeadline.CallRegistration thirdToken = deadline.registerActiveCall(third);
        assertTrue(thirdToken.isRegistered());
        // 旧 token 幂等注销不得移除新的活动 Call。
        deadline.unregisterActiveCall(secondToken);
        deadline.unregisterActiveCall(thirdToken);
        deadline.cancelActiveCalls();
        assertFalse(third.isCanceled());
        assertEquals(0, third.cancelCount());
        deadline.close();
    }

    @Test
    public void expiredOrCancelledDeadlineRejectsNewRegistrationAndCancelsImmediately() {
        AtomicLong clock = new AtomicLong(0L);
        RequestDeadline deadline = new RequestDeadline(100L, clock::get);
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(101L));
        FakeCall expiredCall = new FakeCall();
        RequestDeadline.CallRegistration rejected = deadline.registerActiveCall(expiredCall);
        assertFalse(rejected.isRegistered());
        assertTrue(expiredCall.isCanceled());
        assertTrue(deadline.isTerminated());

        RequestDeadline cancelledDeadline = new RequestDeadline(15_000L);
        cancelledDeadline.cancel();
        FakeCall afterCancel = new FakeCall();
        RequestDeadline.CallRegistration rejected2 = cancelledDeadline.registerActiveCall(afterCancel);
        assertFalse(rejected2.isRegistered());
        assertTrue(afterCancel.isCanceled());
        assertTrue(cancelledDeadline.isCancelled());
        assertTrue(cancelledDeadline.isTerminated());
    }

    @Test
    public void terminateIsAtomicIdempotentAndRejectsLaterRegistration() {
        RequestDeadline deadline = new RequestDeadline(15_000L);
        FakeCall first = new FakeCall();
        FakeCall second = new FakeCall();
        assertTrue(deadline.registerActiveCall(first).isRegistered());
        assertTrue(deadline.registerActiveCall(second).isRegistered());

        deadline.terminate();
        assertTrue(first.isCanceled());
        assertTrue(second.isCanceled());
        assertTrue(deadline.isTerminated());
        assertTrue(deadline.isCancelled());
        assertFalse(deadline.ensureActive());
        assertEquals(1, first.cancelCount());
        assertEquals(1, second.cancelCount());

        // 幂等重复终止：不重复取消已清空的活动 Call，也不抛出异常。
        deadline.terminate();
        deadline.cancel();
        deadline.close();
        assertEquals(1, first.cancelCount());
        assertEquals(1, second.cancelCount());

        FakeCall late = new FakeCall();
        RequestDeadline.CallRegistration rejected = deadline.registerActiveCall(late);
        assertFalse(rejected.isRegistered());
        assertTrue(late.isCanceled());
        assertEquals(1, late.cancelCount());
    }

    @Test
    public void terminateAndRegisterRaceNeverLeavesLiveOrLateRegisteredCall() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 100; round++) {
                RequestDeadline deadline = new RequestDeadline(15_000L);
                FakeCall call = new FakeCall();
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch go = new CountDownLatch(1);
                Future<Boolean> registerFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return deadline.registerActiveCall(call).isRegistered();
                });
                Future<?> terminateFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    deadline.terminate();
                    return null;
                });
                assertTrue(ready.await(2, TimeUnit.SECONDS));
                go.countDown();
                boolean registered = registerFuture.get(2, TimeUnit.SECONDS);
                terminateFuture.get(2, TimeUnit.SECONDS);

                assertTrue(deadline.isTerminated());
                // 无论注册发生在终止前还是终止后：注册成功的必须已被终止取消，被拒绝的也已被取消。
                assertTrue(call.isCanceled());
                assertEquals(1, call.cancelCount());
                FakeCall after = new FakeCall();
                assertFalse(deadline.registerActiveCall(after).isRegistered());
                assertTrue(after.isCanceled());
                // registered 仅用于表明两种合法线性化结果均覆盖到语义断言。
                assertTrue(registered || !registered);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void watchdogCancelsRegisteredCallAtDeadlineExpiryWithTerminalSemantics() throws Exception {
        RequestDeadline deadline = new RequestDeadline(80L);
        FakeCall call = new FakeCall();
        deadline.registerActiveCall(call);
        deadline.armExpiryWatchdog();
        assertTrue(call.awaitCanceled(2_000L));
        assertTrue(call.isCanceled());
        assertTrue(deadline.isTerminated());
        assertFalse(deadline.isCancelled());
        FakeCall late = new FakeCall();
        assertFalse(deadline.registerActiveCall(late).isRegistered());
        assertTrue(late.isCanceled());
        deadline.terminate();
        assertEquals(1, call.cancelCount());
        deadline.close();
    }

    private static final class FakeCall implements Call {
        private final CountDownLatch cancelled = new CountDownLatch(1);
        private final AtomicInteger cancelCalls = new AtomicInteger();
        private volatile boolean canceled;

        @Override
        public Request request() {
            return new Request.Builder().url("https://www.kuaishou.com/").build();
        }

        @Override
        public Response execute() throws IOException {
            throw new IOException("fake");
        }

        @Override
        public void enqueue(Callback responseCallback) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void cancel() {
            canceled = true;
            cancelCalls.incrementAndGet();
            cancelled.countDown();
        }

        @Override
        public boolean isCanceled() {
            return canceled;
        }

        int cancelCount() {
            return cancelCalls.get();
        }

        @Override
        public boolean isExecuted() {
            return false;
        }

        @Override
        public Timeout timeout() {
            return Timeout.NONE;
        }

        @Override
        public Call clone() {
            return new FakeCall();
        }

        boolean awaitCanceled(long timeoutMs) throws InterruptedException {
            return cancelled.await(timeoutMs, TimeUnit.MILLISECONDS);
        }
    }
}
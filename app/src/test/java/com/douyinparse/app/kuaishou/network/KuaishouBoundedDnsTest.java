package com.douyinparse.app.kuaishou.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.network.RequestDeadline;

import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class KuaishouBoundedDnsTest {

    private static final InetAddress PUBLIC_IP;
    private static final InetAddress PRIVATE_IP;

    static {
        try {
            PUBLIC_IP = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
            PRIVATE_IP = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        } catch (UnknownHostException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void singleLookupTimeoutIsFixedAtThreeSeconds() {
        assertEquals(3_000L, KuaishouBoundedDns.KUAISHOU_DNS_LOOKUP_TIMEOUT_MS);
    }

    @Test
    public void blockedResolverTimesOutAtDeadlineAndSubsequentLookupFailsFast() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        KuaishouBoundedDns dns = new KuaishouBoundedDns(host -> {
            if (calls.incrementAndGet() == 1) {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new InetAddress[]{PUBLIC_IP};
        });
        RequestDeadline deadline = new RequestDeadline(120L);
        try {
            long start = System.nanoTime();
            try {
                dns.lookup("first.kwimgs.com", deadline);
                fail("expected DNS_TIMEOUT");
            } catch (UnknownHostException e) {
                assertEquals("DNS_TIMEOUT", e.getMessage());
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue("elapsed=" + elapsedMs, elapsedMs < 2_000L);
            assertTrue(started.await(1, TimeUnit.SECONDS));
        } finally {
            deadline.close();
        }

        RequestDeadline secondDeadline = new RequestDeadline(5_000L);
        try {
            long start = System.nanoTime();
            try {
                dns.lookup("second.kwimgs.com", secondDeadline);
                fail("expected DNS_BUSY");
            } catch (UnknownHostException e) {
                assertEquals("DNS_BUSY", e.getMessage());
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue("elapsed=" + elapsedMs, elapsedMs < 500L);
        } finally {
            secondDeadline.close();
        }

        release.countDown();
        Thread.sleep(80L);
        RequestDeadline thirdDeadline = new RequestDeadline(2_000L);
        try {
            List<InetAddress> addresses = dns.lookup("third.kwimgs.com", thirdDeadline);
            assertEquals(1, addresses.size());
            assertEquals(PUBLIC_IP, addresses.get(0));
        } finally {
            thirdDeadline.close();
            dns.close();
        }
    }

    @Test
    public void expiredDeadlineRejectsBeforeResolverInvocation() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        KuaishouBoundedDns dns = new KuaishouBoundedDns(host -> {
            calls.incrementAndGet();
            return new InetAddress[]{PUBLIC_IP};
        });
        RequestDeadline deadline = new RequestDeadline(1L);
        try {
            Thread.sleep(5L);
            try {
                dns.lookup("www.kuaishou.com", deadline);
                fail("expected DNS_DEADLINE_EXPIRED");
            } catch (UnknownHostException e) {
                assertEquals("DNS_DEADLINE_EXPIRED", e.getMessage());
            }
            assertEquals(0, calls.get());
        } finally {
            deadline.close();
            dns.close();
        }
    }

    @Test
    public void deadlineCancellationWakesWaitingLookupQuickly() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        KuaishouBoundedDns dns = new KuaishouBoundedDns(host -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new InetAddress[]{PUBLIC_IP};
        });
        RequestDeadline deadline = new RequestDeadline(5_000L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<UnknownHostException> future = pool.submit(() -> {
                try {
                    dns.lookup("cancel.kwimgs.com", deadline);
                    return null;
                } catch (UnknownHostException e) {
                    return e;
                }
            });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            long start = System.nanoTime();
            deadline.cancel();
            UnknownHostException error = future.get(1, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertNotNull(error);
            assertEquals("DNS_CANCELLED", error.getMessage());
            assertTrue("elapsed=" + elapsedMs, elapsedMs < 500L);
            assertTrue(deadline.isTerminated());

            RequestDeadline secondDeadline = new RequestDeadline(2_000L);
            try {
                dns.lookup("busy.kwimgs.com", secondDeadline);
                fail("expected DNS_BUSY while old worker is still blocked");
            } catch (UnknownHostException e) {
                assertEquals("DNS_BUSY", e.getMessage());
            } finally {
                secondDeadline.close();
            }
        } finally {
            release.countDown();
            dns.close();
            pool.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void closeWakesWaitingLookupAndRejectsLaterLookups() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        KuaishouBoundedDns dns = new KuaishouBoundedDns(host -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new InetAddress[]{PUBLIC_IP};
        });
        RequestDeadline deadline = new RequestDeadline(5_000L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<UnknownHostException> future = pool.submit(() -> {
                try {
                    dns.lookup("close.kwimgs.com", deadline);
                    return null;
                } catch (UnknownHostException e) {
                    return e;
                }
            });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            long start = System.nanoTime();
            dns.close();
            UnknownHostException error = future.get(1, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertNotNull(error);
            assertEquals("DNS_CLOSED", error.getMessage());
            assertTrue("elapsed=" + elapsedMs, elapsedMs < 500L);

            try {
                dns.lookup("after-close.kwimgs.com", new RequestDeadline(2_000L));
                fail("expected DNS_CLOSED");
            } catch (UnknownHostException e) {
                assertEquals("DNS_CLOSED", e.getMessage());
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
            deadline.close();
        }
    }

    @Test
    public void expiredLateResolverResultIsNeverReturnedEvenAfterWorkerFinishes() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        KuaishouBoundedDns dns = new KuaishouBoundedDns(host -> {
            if (calls.incrementAndGet() == 1) {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                // 即使迟到结果返回私网地址，过期等待线程也不得接受该结果。
                return new InetAddress[]{PRIVATE_IP};
            }
            return new InetAddress[]{PUBLIC_IP};
        });
        RequestDeadline deadline = new RequestDeadline(80L);
        try {
            try {
                dns.lookup("late.kwimgs.com", deadline);
                fail("expected timeout");
            } catch (UnknownHostException e) {
                assertEquals("DNS_TIMEOUT", e.getMessage());
            }
            assertTrue(started.await(1, TimeUnit.SECONDS));
            assertTrue(deadline.isTerminated());
            release.countDown();
        } finally {
            dns.close();
            deadline.close();
        }
    }

    @Test
    public void publicAddressPolicyStillAppliesToBoundedLookup() throws Exception {
        KuaishouBoundedDns dns = new KuaishouBoundedDns(
                host -> new InetAddress[]{PRIVATE_IP});
        RequestDeadline deadline = new RequestDeadline(2_000L);
        try {
            dns.lookup("evil.kwimgs.com", deadline);
            fail("expected non-public rejection");
        } catch (UnknownHostException e) {
            assertNotNull(e.getMessage());
            assertTrue(e.getMessage().contains("非公网") || e.getMessage().contains("127.0.0.1"));
        } finally {
            deadline.close();
            dns.close();
        }
    }
}
package com.douyinparse.app.account;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Looper;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.App;
import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.Prefs;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * CONC-01 / CONC-02 并发与一致性回归：
 * 旧任务不得覆盖新 Cookie、不得清理新任务 running 状态、元数据与资料必须原子写回。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CookieValidationConcurrencyTest {
    private Context context;
    private PlatformCookieRepository repository;

    @Before
    public void setUp() {
        AccountServices.resetForTest();
        context = ApplicationProvider.getApplicationContext();
        repository = new PlatformCookieRepository(context);
        repository.clearCookie(PlatformType.DOUYIN);
        repository.clearCookie(PlatformType.XHS);
    }

    private static void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue("等待并发闸门超时", latch.await(3, TimeUnit.SECONDS));
    }

    private static void awaitNotRunning(CookieValidationService service, PlatformType type)
            throws InterruptedException {
        for (int i = 0; i < 200 && service.isRunning(type); i++) {
            idleMain();
            Thread.sleep(20);
        }
        assertFalse("校验任务应在超时前结束并释放 running", service.isRunning(type));
    }

    @Test
    public void oldProbeCannotWriteBackOrClearRunningTokenOfNewValidation() throws Exception {
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=old-cookie-111111").success);
        CookieValidationService service = new CookieValidationService(repository);

        final CountDownLatch oldStarted = new CountDownLatch(1);
        final CountDownLatch oldRelease = new CountDownLatch(1);
        final CountDownLatch newStarted = new CountDownLatch(1);
        final CountDownLatch newRelease = new CountDownLatch(1);
        final AtomicReference<CookieValidationService.CallbackResult> oldResult =
                new AtomicReference<>();
        final AtomicReference<CookieValidationService.CallbackResult> newResult =
                new AtomicReference<>();
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            if (cookie.contains("old-cookie")) {
                oldStarted.countDown();
                await(oldRelease);
                return CookieValidationService.ProbeResult.valid("旧账号", "https://old/avatar");
            }
            newStarted.countDown();
            await(newRelease);
            return CookieValidationService.ProbeResult.valid("新账号", "https://new/avatar");
        });

        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, oldResult::set));
        await(oldStarted);

        // 旧探测阻塞期间保存新 Cookie：generation 失效，旧任务不得继续写回/回调。
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=new-cookie-222222").success);
        assertFalse("保存新 Cookie 后旧任务不再占用 running",
                service.isRunning(PlatformType.DOUYIN));

        // 新 Cookie 立即发起新校验；即使旧任务仍在 worker 上阻塞，新任务也应被接受。
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, newResult::set));
        assertTrue("新任务应占用运行令牌", service.isRunning(PlatformType.DOUYIN));

        // 释放旧任务：旧任务收尾绝不能清掉新任务的 running 令牌。
        oldRelease.countDown();
        await(newStarted);
        assertTrue("旧任务结束不得清除新任务 running 状态",
                service.isRunning(PlatformType.DOUYIN));
        assertEquals("新任务运行中必须拒绝并发请求",
                CookieValidationService.StartResult.BUSY,
                service.validate(PlatformType.DOUYIN, r -> { }));

        newRelease.countDown();
        awaitNotRunning(service, PlatformType.DOUYIN);
        assertEquals(1, newResult.get() == null ? 0 : 1);
        assertTrue(newResult.get().applied);
        assertEquals(CookieStatus.VALID, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("新账号", Prefs.getNickname(context));
        assertNull("新 Cookie 发起校验后，旧任务不得回调", oldResult.get());
    }

    @Test
    public void clearCookieDuringProbeSuppressesWritebackAndCallback() throws Exception {
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=clear-race-333333").success);
        CookieValidationService service = new CookieValidationService(repository);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicReference<CookieValidationService.CallbackResult> callback =
                new AtomicReference<>();
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            started.countDown();
            await(release);
            return CookieValidationService.ProbeResult.valid("不应写回", "https://old/avatar");
        });
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, callback::set));
        await(started);

        repository.clearCookie(PlatformType.DOUYIN);
        assertFalse(service.isRunning(PlatformType.DOUYIN));
        release.countDown();
        awaitNotRunning(service, PlatformType.DOUYIN);
        idleMain();
        Thread.sleep(100);
        idleMain();

        assertNull("Cookie 已清除，旧任务不得回调", callback.get());
        assertEquals(CookieStatus.NOT_CONFIGURED,
                repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("", Prefs.getNickname(context));
        assertEquals(CookieValidationService.StartResult.NOT_CONFIGURED,
                service.validate(PlatformType.DOUYIN, r -> { }));
    }

    @Test
    public void invalidateBeforeWorkerRunsPreventsProbeNetworkCall() throws Exception {
        // 先让 worker 被占用，再排队一个校验任务并立即 invalidate：工作线程真正执行前应短路不探测。
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=worker-block-444444").success);
        final CookieValidationService service = new CookieValidationService(repository);
        final CountDownLatch blockerStarted = new CountDownLatch(1);
        final CountDownLatch blockerRelease = new CountDownLatch(1);
        final CountDownLatch targetProbeCalled = new CountDownLatch(1);
        final AtomicReference<CookieValidationService.CallbackResult> callback =
                new AtomicReference<>();
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            if (cookie.contains("worker-block")) {
                blockerStarted.countDown();
                await(blockerRelease);
                return CookieValidationService.ProbeResult.valid("占位", "");
            }
            targetProbeCalled.countDown();
            return CookieValidationService.ProbeResult.valid("不应调用", "");
        });
        service.validate(PlatformType.DOUYIN, r -> { });
        await(blockerStarted);

        // 保存新 Cookie 使占位任务失效并释放 running；再启动目标任务（排队中），随后立刻 invalidate。
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=target-queued-555555").success);
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, callback::set));
        service.invalidate(PlatformType.DOUYIN);
        assertFalse(service.isRunning(PlatformType.DOUYIN));

        blockerRelease.countDown();
        // 等排队的旧任务在工作线程结束；若 pre-probe 校验生效，探针绝不应被调用。
        Thread.sleep(250);
        idleMain();
        assertFalse("被 invalidate 的旧任务不应进入探针",
                targetProbeCalled.await(200, TimeUnit.MILLISECONDS));
        assertNull(callback.get());
        assertFalse(service.isRunning(PlatformType.DOUYIN));
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.DOUYIN).status);
    }

    @Test
    public void validationCommitAndConcurrentSaveAreAtomicForMetadataAndProfile() throws Exception {
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=commit-old-666666").success);
        CookieValidationService service = new CookieValidationService(repository);
        final CountDownLatch probeStarted = new CountDownLatch(1);
        final CountDownLatch probeRelease = new CountDownLatch(1);
        final CountDownLatch inCommit = new CountDownLatch(1);
        final CountDownLatch releaseCommit = new CountDownLatch(1);
        final AtomicReference<CookieValidationService.CallbackResult> callback =
                new AtomicReference<>();
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            probeStarted.countDown();
            await(probeRelease);
            return CookieValidationService.ProbeResult.valid("旧账号", "https://old/avatar");
        });
        // 在 recordValidationResult 通过指纹校验后、写元数据前暂停，验证并发 save 不能插入中间态。
        repository.setValidationCommitInterlock(() -> {
            inCommit.countDown();
            try {
                assertTrue(releaseCommit.await(3, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, callback::set));
        await(probeStarted);
        probeRelease.countDown();
        await(inCommit);

        final CountDownLatch saveStarted = new CountDownLatch(1);
        final AtomicReference<PlatformCookieRepository.SaveResult> saveResult =
                new AtomicReference<>();
        Thread saver = new Thread(() -> {
            saveStarted.countDown();
            saveResult.set(repository.saveCookie(PlatformType.DOUYIN,
                    "sessionid=commit-new-777777"));
        });
        saver.start();
        await(saveStarted);
        Thread.sleep(120);
        assertTrue("保存新 Cookie 必须等待元数据原子提交释放锁", saver.isAlive());

        releaseCommit.countDown();
        saver.join(3000);
        assertFalse(saver.isAlive());
        assertTrue(saveResult.get().success);
        assertEquals("新 Cookie 必须处于未验证状态", CookieStatus.UNVERIFIED,
                repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("旧账号资料不得残留", "", Prefs.getNickname(context));
        assertEquals("", Prefs.getAvatar(context));
        CookieMetadataStore.Metadata meta = new CookieMetadataStore(context).load(PlatformType.DOUYIN);
        assertEquals(repository.fingerprint(PlatformType.DOUYIN,
                "sessionid=commit-new-777777"), meta.cookieHash);
        assertNotEquals(repository.fingerprint(PlatformType.DOUYIN,
                "sessionid=commit-old-666666"), meta.cookieHash);
        idleMain();
        assertNull("提交完成后新 Cookie 已保存，旧任务不得再回调", callback.get());
        repository.setValidationCommitInterlock(null);
    }

    @Test
    public void douyinProbeUsesIsolatedApiAndNeverMutatesProductionCookie() throws Exception {
        App.api().setCookie("sessionid=production-current-888888");
        final AtomicReference<String> receivedSnapshot = new AtomicReference<>();
        DouyinApi fake = new DouyinApi() {
            @Override
            public SelfProfile getSelfProfile(String cookieSnapshot) {
                receivedSnapshot.set(cookieSnapshot);
                SelfProfile p = new SelfProfile();
                p.nickname = "隔离校验";
                p.avatarUrl = "https://example/avatar.png";
                return p;
            }
        };
        CookieValidationService.DouyinProbe probe = new CookieValidationService.DouyinProbe();
        CookieValidationService.ProbeResult result = probe.probe(fake,
                "sessionid=stale-probe-999999");
        assertTrue(result.status == CookieStatus.VALID);
        assertEquals("sessionid=stale-probe-999999", receivedSnapshot.get());
        assertEquals("探测不得覆盖生产全局 Cookie",
                "sessionid=production-current-888888", App.api().getCookie());
    }
}
package com.douyinparse.app.account;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.R;
import com.douyinparse.app.core.cookie.WebViewCookieCleanupSession;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.Prefs;
import com.douyinparse.app.xhs.network.XhsPage;
import com.douyinparse.app.xhs.network.XhsPageFetcher;
import com.douyinparse.app.xhs.parser.XhsException;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Phase 2 UI 业务层测试：Cookie 状态语义、格式校验、平台隔离、元数据指纹、
 * 检测服务防重与网络失败不误判、WebView 清理条目与小red书探针边界。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase2AccountTest {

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

    // ---------- 状态语义 ----------

    @Test
    public void cookieStatusSemanticsNeverTreatConfiguredAsValid() {
        CookieSnapshot empty = repository.snapshot(PlatformType.DOUYIN);
        assertFalse(empty.configured);
        assertEquals(CookieStatus.NOT_CONFIGURED, empty.status);
        assertEquals("", empty.maskedPreview);

        String raw = "sessionid=douyin-session-1234567890; ttwid=ttwid-1234567890";
        PlatformCookieRepository.SaveResult saved = repository.saveCookie(PlatformType.DOUYIN, raw);
        assertTrue(saved.success);
        assertEquals("保存后只能显示未验证", CookieStatus.UNVERIFIED, saved.snapshot.status);
        assertTrue(saved.snapshot.configured);
        assertTrue(saved.snapshot.updatedAt > 0L);
        assertEquals(0L, saved.snapshot.lastValidatedAt);
        assertTrue(saved.snapshot.maskedPreview.contains("sessionid="));
        assertTrue(saved.snapshot.maskedPreview.contains("****"));
        assertFalse("摘要不能包含完整值",
                saved.snapshot.maskedPreview.contains("douyin-session-1234567890"));

        // 指纹不匹配（例如外部替换 Cookie）时旧检测结果不能写回。
        assertFalse(repository.recordValidationResult(PlatformType.DOUYIN, "stale-hash",
                CookieStatus.VALID, System.currentTimeMillis(), "旧结果", "旧昵称", ""));
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("", Prefs.getNickname(context));

        String hash = repository.fingerprint(PlatformType.DOUYIN, raw);

        // 网络失败：明确记录网络不可用，不判定为失效。
        assertTrue(repository.recordValidationResult(PlatformType.DOUYIN, hash,
                CookieStatus.NETWORK_UNAVAILABLE, 111L, "网络异常，未判定失效", "", ""));
        CookieSnapshot net = repository.snapshot(PlatformType.DOUYIN);
        assertEquals(CookieStatus.NETWORK_UNAVAILABLE, net.status);
        assertEquals(111L, net.lastValidatedAt);
        assertEquals("网络异常，未判定失效", net.reason);
        assertTrue(net.configured);
        AccountSnapshot netAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("网络不可用", netAccount.statusTitle);
        assertTrue(netAccount.statusDetail.contains("未判定为失效"));
        assertNotEquals("登录已失效", netAccount.accountName);

        // 验证失败原因未知：同样不能伪装为失效。
        assertTrue(repository.recordValidationResult(PlatformType.DOUYIN, hash,
                CookieStatus.FAILED_UNKNOWN, 112L, "响应异常", "", ""));
        AccountSnapshot unknownAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("验证失败", unknownAccount.statusTitle);
        assertTrue(unknownAccount.statusDetail.contains("原因未知"));
        assertNotEquals("登录已失效", unknownAccount.accountName);

        // 验证有效：展示昵称并记录头像，账号状态变为已登录。
        assertTrue(repository.recordValidationResult(PlatformType.DOUYIN, hash,
                CookieStatus.VALID, 113L, "验证有效", "测试昵称", "https://avatar.example/a.png"));
        CookieSnapshot valid = repository.snapshot(PlatformType.DOUYIN);
        assertEquals(CookieStatus.VALID, valid.status);
        assertEquals(113L, valid.lastValidatedAt);
        assertEquals("测试昵称", Prefs.getNickname(context));
        AccountSnapshot validAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("测试昵称", validAccount.accountName);
        assertEquals("已登录", validAccount.statusTitle);
        assertEquals("Cookie 验证有效，可正常解析", validAccount.statusDetail);

        // 验证失效：清空资料，文案明确。
        assertTrue(repository.recordValidationResult(PlatformType.DOUYIN, hash,
                CookieStatus.INVALID, 114L, "服务端返回未登录", "", ""));
        AccountSnapshot invalidAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("登录已失效", invalidAccount.accountName);
        assertEquals("登录失效", invalidAccount.statusTitle);
        assertEquals("", Prefs.getNickname(context));

        // 更新 Cookie 必须回到未验证，并清除旧账号资料。
        repository.recordValidationResult(PlatformType.DOUYIN, hash,
                CookieStatus.VALID, 115L, "验证有效", "旧昵称", "");
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=new-session-1234567890").success);
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("", Prefs.getNickname(context));
        assertEquals("更新 Cookie 后旧检测时间应清空", 0L,
                repository.snapshot(PlatformType.DOUYIN).lastValidatedAt);

        // 元数据文件只保存指纹/状态，不出现完整 Cookie 或字段值。
        String meta = context.getSharedPreferences("douyin_cookie_meta", Context.MODE_PRIVATE)
                .getAll().toString();
        assertFalse(meta.contains("new-session-1234567890"));
        assertFalse(meta.contains(raw));
    }

    // ---------- 输入校验与平台隔离 ----------

    @Test
    public void cookieInputValidationRejectsMalformedAndRequiresPlatformSession() {
        assertFalse(repository.validateInput(PlatformType.DOUYIN, "   ").valid);
        assertTrue(repository.validateInput(PlatformType.DOUYIN, "   ").errorMessage
                .contains("请粘贴"));
        assertFalse(repository.validateInput(PlatformType.DOUYIN, "not-a-cookie").valid);
        assertTrue(repository.validateInput(PlatformType.DOUYIN, "not-a-cookie").errorMessage
                .contains("name=value"));
        assertFalse(repository.validateInput(PlatformType.DOUYIN,
                "bad name=value; sessionid=1234567890").valid);
        assertTrue(repository.validateInput(PlatformType.DOUYIN,
                "bad name=value; sessionid=1234567890").errorMessage.contains("字段名"));
        assertFalse(repository.validateInput(PlatformType.DOUYIN,
                "sessionid=1234567890\nsecond=1").valid);
        assertTrue(repository.validateInput(PlatformType.DOUYIN,
                "sessionid=1234567890\nsecond=1").errorMessage.contains("控制字符"));
        StringBuilder longCookie = new StringBuilder("sessionid=");
        for (int i = 0; i < 16400; i++) {
            longCookie.append('a');
        }
        assertFalse(repository.validateInput(PlatformType.DOUYIN, longCookie.toString()).valid);
        assertTrue(repository.validateInput(PlatformType.DOUYIN, longCookie.toString())
                .errorMessage.contains("过长"));

        // 平台字段要求不同。
        CookieInputValidation douyinMissing = repository.validateInput(PlatformType.DOUYIN,
                "ttwid=ttwid1234567890");
        assertFalse(douyinMissing.valid);
        assertTrue(douyinMissing.errorMessage.contains("sessionid"));
        CookieInputValidation xhsMissing = repository.validateInput(PlatformType.XHS,
                "sessionid=douyin-session-123456");
        assertFalse(xhsMissing.valid);
        assertTrue(xhsMissing.errorMessage.contains("web_session"));

        // 支持 Cookie: 前缀，返回脱敏摘要与字段数。
        CookieInputValidation douyin = repository.validateInput(PlatformType.DOUYIN,
                "Cookie: sessionid=douyin-value-1234567890; ttwid=ttwid-1234567890");
        assertTrue(douyin.valid);
        assertEquals(2, douyin.pairCount);
        assertTrue(douyin.maskedPreview.contains("sessionid="));
        assertFalse(douyin.maskedPreview.contains("douyin-value-1234567890"));
        CookieInputValidation xhs = repository.validateInput(PlatformType.XHS,
                "web_session=xhs-value-1234567890; a1=xhs-a1-1234567890");
        assertTrue(xhs.valid);
        assertEquals(2, xhs.pairCount);
        assertFalse(xhs.maskedPreview.contains("xhs-value-1234567890"));

        // 保存失败不会写入任何 Cookie。
        PlatformCookieRepository.SaveResult failed = repository.saveCookie(PlatformType.XHS,
                "a1=not-a-session-123456");
        assertFalse(failed.success);
        assertTrue(failed.errorMessage.contains("web_session"));
        assertEquals(CookieStatus.NOT_CONFIGURED, repository.snapshot(PlatformType.XHS).status);
    }

    @Test
    public void cookieInputAcceptsBarePrimaryValueAndSetCookieAttributes() {
        // 真机问题：用户只复制了 sessionid 值（缺少 sessionid= 字段名），后面跟着 bdtg_rcpt。
        // 使用明确合成的测试值，禁止在测试源码中保留真实 Cookie/凭证。
        String bare = "test-session-fixture-00000000000000000001%3D; "
                + "bdtg_rcpt=test-receipt-fixture-000000000000000001";
        CookieInputValidation bareValidation = repository.validateInput(PlatformType.DOUYIN, bare);
        assertTrue("裸 sessionid 值应自动补全字段名: " + bareValidation.errorMessage,
                bareValidation.valid);
        assertEquals(2, bareValidation.pairCount);
        assertTrue(bareValidation.maskedPreview.startsWith("sessionid="));
        assertFalse(bareValidation.maskedPreview.contains("test-session-fixture-00000000000000000001"));

        assertTrue(repository.saveCookie(PlatformType.DOUYIN, bare).success);
        String saved = repository.getCookieForValidation(PlatformType.DOUYIN);
        assertTrue(saved.startsWith("sessionid=test-session-fixture-00000000000000000001%3D"));
        assertTrue(saved.endsWith("; bdtg_rcpt=test-receipt-fixture-000000000000000001"));
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.DOUYIN).status);

        // Set-Cookie 属性（Path/Domain/Expires/Max-Age/HttpOnly/Secure/SameSite）不应被当成 Cookie 保存。
        String withAttributes = "sessionid=douyin-session-1234567890; Path=/; "
                + "Domain=.douyin.com; Expires=Wed, 21 Oct 2026 07:28:00 GMT; "
                + "Max-Age=3600; HttpOnly; Secure; SameSite=None; ttwid=ttwid-1234567890";
        CookieInputValidation attrs = repository.validateInput(PlatformType.DOUYIN, withAttributes);
        assertTrue("Set-Cookie 属性应被忽略: " + attrs.errorMessage, attrs.valid);
        assertEquals(2, attrs.pairCount);
        assertFalse(attrs.maskedPreview.contains("Path="));
        assertFalse(attrs.maskedPreview.contains("Domain="));
        assertFalse(attrs.maskedPreview.contains("HttpOnly"));

        // 平台对应的裸凭据值：小红书首段裸值补全为 web_session。
        CookieInputValidation xhsBare = repository.validateInput(PlatformType.XHS,
                "abcdefghijklmnopqrstuvwxyz0123456789; a1=xhs-a1");
        assertTrue(xhsBare.valid);
        assertTrue(xhsBare.maskedPreview.startsWith("web_session="));

        // 已有合法字段时，未知的裸片段仍然必须报格式错误，不能静默吞掉。
        CookieInputValidation garbage = repository.validateInput(PlatformType.DOUYIN,
                "sessionid=1234567890; garbage-token");
        assertFalse(garbage.valid);
        assertTrue(garbage.errorMessage.contains("name=value"));
    }

    @Test
    public void cookieInputIgnoresStrayPlatformDomainToken() {
        CookieInputValidation douyin = repository.validateInput(PlatformType.DOUYIN,
                "sessionid=douyin-session-1234567890; douyin.com; ttwid=ttwid-1234567890");
        assertTrue("混入的本平台域名片段应被忽略: " + douyin.errorMessage, douyin.valid);
        assertEquals(2, douyin.pairCount);
        assertFalse(douyin.maskedPreview.contains("douyin.com"));

        CookieInputValidation xhs = repository.validateInput(PlatformType.XHS,
                "web_session=xhs-session-1234567890; .xiaohongshu.com; a1=xhs-a1");
        assertTrue("混入的小红书域名片段应被忽略: " + xhs.errorMessage, xhs.valid);
        assertEquals(2, xhs.pairCount);
        assertFalse(xhs.maskedPreview.contains("xiaohongshu.com"));

        CookieInputValidation crossPlatform = repository.validateInput(PlatformType.DOUYIN,
                "sessionid=douyin-session-1234567890; xiaohongshu.com");
        assertFalse("其他平台域名仍应判为非法裸片段", crossPlatform.valid);
        assertTrue(crossPlatform.errorMessage.contains("name=value"));
    }

    @Test
    public void platformCookiesAreStoredValidatedAndClearedIndependently() {
        String douyinRaw = "sessionid=douyin-session-1234567890; ttwid=ttwid-1234567890";
        String xhsRaw = "web_session=xhs-session-1234567890; a1=xhs-a1-1234567890";
        assertTrue(repository.saveCookie(PlatformType.DOUYIN, douyinRaw).success);
        assertTrue(repository.saveCookie(PlatformType.XHS, xhsRaw).success);

        assertEquals("抖音 Cookie 只能存抖音存储",
                "sessionid=douyin-session-1234567890; ttwid=ttwid-1234567890",
                Prefs.getCookie(context));
        String xhsStored = context.getSharedPreferences("xhs_platform_cookie",
                Context.MODE_PRIVATE).getString("xhs_cookie", "");
        assertTrue(xhsStored.contains("web_session=xhs-session-1234567890"));
        assertFalse(xhsStored.contains("douyin-session-1234567890"));
        assertFalse(Prefs.getCookie(context).contains("xhs-session-1234567890"));

        // 检测结果也按平台隔离：抖音有效不影响小红书状态。
        assertTrue(repository.recordValidationResult(PlatformType.DOUYIN,
                repository.fingerprint(PlatformType.DOUYIN, douyinRaw),
                CookieStatus.VALID, 1000L, "验证有效", "抖音昵称", ""));
        assertEquals(CookieStatus.VALID, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.XHS).status);

        // 清除小红书只清小红书。
        repository.clearCookie(PlatformType.XHS);
        assertEquals(CookieStatus.NOT_CONFIGURED, repository.snapshot(PlatformType.XHS).status);
        assertEquals(CookieStatus.VALID, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("抖音昵称", Prefs.getNickname(context));

        // 反向：清除抖音不影响小红书。
        assertTrue(repository.saveCookie(PlatformType.XHS, xhsRaw).success);
        repository.clearCookie(PlatformType.DOUYIN);
        assertEquals(CookieStatus.NOT_CONFIGURED, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.XHS).status);
        assertTrue(context.getSharedPreferences("xhs_platform_cookie", Context.MODE_PRIVATE)
                .getString("xhs_cookie", "").contains("web_session"));

        // 元数据文件不得包含 Cookie 值。
        String xhsMeta = context.getSharedPreferences("xhs_cookie_meta", Context.MODE_PRIVATE)
                .getAll().toString();
        assertFalse(xhsMeta.contains("xhs-session-1234567890"));
    }

    // ---------- CookieValidationService ----------

    @Test
    public void validationServiceRejectsConcurrentRequestsAndStaleResults() throws Exception {
        String first = "sessionid=first-cookie-1234567890";
        assertTrue(repository.saveCookie(PlatformType.DOUYIN, first).success);
        CookieValidationService service = new CookieValidationService(repository);

        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<CookieValidationService.CallbackResult> result = new AtomicReference<>();
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            calls.incrementAndGet();
            started.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            return CookieValidationService.ProbeResult.valid("测试用户", "");
        });

        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, result::set));
        assertTrue("探针应在工作线程启动", started.await(2, TimeUnit.SECONDS));
        assertTrue(service.isRunning(PlatformType.DOUYIN));
        assertEquals("进行中必须拒绝重复请求", CookieValidationService.StartResult.BUSY,
                service.validate(PlatformType.DOUYIN, r -> { }));
        assertEquals("重复点击不得启动第二个探针", 1, calls.get());

        release.countDown();
        awaitResult(result);
        assertNotNull(result.get());
        assertEquals(1, calls.get());
        assertTrue(result.get().applied);
        assertEquals(CookieStatus.VALID, result.get().status);
        assertEquals(CookieStatus.VALID, repository.snapshot(PlatformType.DOUYIN).status);
        assertFalse(service.isRunning(PlatformType.DOUYIN));

        // 检测进行中 Cookie 被替换：旧检测结果不得写回新 Cookie。
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=second-cookie-1234567890").success);
        final CountDownLatch started2 = new CountDownLatch(1);
        final CountDownLatch release2 = new CountDownLatch(1);
        final AtomicReference<CookieValidationService.CallbackResult> stale = new AtomicReference<>();
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            started2.countDown();
            assertTrue(release2.await(3, TimeUnit.SECONDS));
            return CookieValidationService.ProbeResult.valid("旧结果", "");
        });
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, stale::set));
        assertTrue(started2.await(2, TimeUnit.SECONDS));
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=third-cookie-1234567890").success);
        release2.countDown();
        // 新语义：旧任务因 generation 已失效，既不写回也不再回调。
        for (int i = 0; i < 100 && service.isRunning(PlatformType.DOUYIN); i++) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Thread.sleep(20);
        }
        for (int i = 0; i < 5; i++) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Thread.sleep(20);
        }
        assertNull("Cookie 被替换后旧任务不得再回调", stale.get());
        assertFalse("旧任务结束后 running 应释放", service.isRunning(PlatformType.DOUYIN));
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("", Prefs.getNickname(context));
    }

    @Test
    public void validationFailuresAreDistinguishedAndNeverMaskedAsInvalid() throws Exception {
        CookieValidationService service = new CookieValidationService(repository);
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=cookie-1234567890").success);

        // 探针抛 IOException：网络不可用，不是失效。
        service.setProbeForTest(PlatformType.DOUYIN, (platform, cookie) -> {
            throw new IOException("offline");
        });
        AtomicReference<CookieValidationService.CallbackResult> net = new AtomicReference<>();
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, net::set));
        awaitResult(net);
        assertEquals(CookieStatus.NETWORK_UNAVAILABLE, net.get().status);
        assertEquals(CookieStatus.NETWORK_UNAVAILABLE,
                repository.snapshot(PlatformType.DOUYIN).status);
        AccountSnapshot netAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("网络不可用", netAccount.statusTitle);
        assertNotEquals("登录失效", netAccount.accountName);

        // 探针返回原因未知。
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=cookie2-1234567890").success);
        service.setProbeForTest(PlatformType.DOUYIN,
                (platform, cookie) -> CookieValidationService.ProbeResult.unknownFailure("响应格式异常"));
        AtomicReference<CookieValidationService.CallbackResult> unknown = new AtomicReference<>();
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, unknown::set));
        awaitResult(unknown);
        assertEquals(CookieStatus.FAILED_UNKNOWN, unknown.get().status);
        AccountSnapshot unknownAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("验证失败", unknownAccount.statusTitle);
        assertNotEquals("登录失效", unknownAccount.accountName);

        // 探针明确返回失效。
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=cookie3-1234567890").success);
        service.setProbeForTest(PlatformType.DOUYIN,
                (platform, cookie) -> CookieValidationService.ProbeResult.invalid("服务端未返回登录态"));
        AtomicReference<CookieValidationService.CallbackResult> invalid = new AtomicReference<>();
        assertEquals(CookieValidationService.StartResult.STARTED,
                service.validate(PlatformType.DOUYIN, invalid::set));
        awaitResult(invalid);
        assertEquals(CookieStatus.INVALID, invalid.get().status);
        AccountSnapshot invalidAccount = new AccountStatusRepository(context, repository)
                .snapshot(PlatformType.DOUYIN);
        assertEquals("登录已失效", invalidAccount.accountName);

        // 未配置时不发请求。
        repository.clearCookie(PlatformType.DOUYIN);
        assertEquals(CookieValidationService.StartResult.NOT_CONFIGURED,
                service.validate(PlatformType.DOUYIN, r -> { }));
    }

    // ---------- XhsProbe 边界（不访问真实网络） ----------

    @Test
    public void xhsProbeRequiresExplicitLoginStateAndNeverTreatsScriptCopyAsInvalid() throws Exception {
        // 页面脚本文案包含“请先登录”但没有任何登录态字段：只能判为原因未知。
        CookieValidationService.XhsProbe scriptOnly = probeWithPage((url, cookie) -> new XhsPage(
                "<html><script>var tpl='请先登录';</script><body>首页</body></html>",
                "https://www.xiaohongshu.com/", 200));
        assertEquals(CookieStatus.FAILED_UNKNOWN,
                scriptOnly.probe(PlatformType.XHS, "web_session=test").status);

        // 明确未登录字段 -> 失效。
        CookieValidationService.XhsProbe loggedOut = probeWithPage((url, cookie) -> new XhsPage(
                "<script>window.__INITIAL_STATE__={\"user\":{\"loggedIn\":false}}</script>",
                "https://www.xiaohongshu.com/", 200));
        assertEquals(CookieStatus.INVALID,
                loggedOut.probe(PlatformType.XHS, "web_session=test").status);

        // 明确已登录字段 -> 有效。
        CookieValidationService.XhsProbe loggedIn = probeWithPage((url, cookie) -> new XhsPage(
                "<script>window.__INITIAL_STATE__={\"user\": {\"loggedIn\": true}}</script>",
                "https://www.xiaohongshu.com/", 200));
        assertEquals(CookieStatus.VALID,
                loggedIn.probe(PlatformType.XHS, "web_session=test").status);

        // 跳转登录页 / 空页面 -> 失效 / 原因未知。
        CookieValidationService.XhsProbe redirected = probeWithPage((url, cookie) -> new XhsPage(
                "<html></html>", "https://www.xiaohongshu.com/login?redirect=1", 200));
        assertEquals(CookieStatus.INVALID,
                redirected.probe(PlatformType.XHS, "web_session=test").status);
        CookieValidationService.XhsProbe empty = probeWithPage((url, cookie) -> new XhsPage(
                "   ", "https://www.xiaohongshu.com/", 200));
        assertEquals(CookieStatus.FAILED_UNKNOWN,
                empty.probe(PlatformType.XHS, "web_session=test").status);

        // 网络错误/HTTP 5xx -> 网络不可用；明确过期 -> 失效。
        CookieValidationService.XhsProbe network = probeWithPage((url, cookie) -> {
            throw new XhsException("XHS_NETWORK_ERROR", "连接超时");
        });
        assertEquals(CookieStatus.NETWORK_UNAVAILABLE,
                network.probe(PlatformType.XHS, "web_session=test").status);
        CookieValidationService.XhsProbe http502 = probeWithPage((url, cookie) -> {
            throw new XhsException("XHS_HTTP_ERROR", "小红书页面返回 HTTP 502");
        });
        assertEquals(CookieStatus.NETWORK_UNAVAILABLE,
                http502.probe(PlatformType.XHS, "web_session=test").status);
        CookieValidationService.XhsProbe expired = probeWithPage((url, cookie) -> {
            throw new XhsException("XHS_COOKIE_EXPIRED", "登录状态已失效");
        });
        assertEquals(CookieStatus.INVALID,
                expired.probe(PlatformType.XHS, "web_session=test").status);
    }

    private static CookieValidationService.XhsProbe probeWithPage(XhsPageFetcher fetcher) {
        return new CookieValidationService.XhsProbe(fetcher);
    }

    // ---------- WebView 清理条目 ----------

    @Test
    public void xhsCleanupEntriesOnlyTargetXiaohongshuDomainsAndWaitForFlush() throws Exception {
        List<WebViewCookieCleanupSession.Entry> entries = XhsCookieProvider.buildEntries(url -> {
            if (url.equals("https://xiaohongshu.com/")) {
                return "web_session=secret; custom_root=value";
            }
            if (url.equals("https://www.xiaohongshu.com/explore/")) {
                return "web_session=secret; explore_only=value";
            }
            return null;
        });
        assertFalse(entries.isEmpty());
        boolean sawRoot = false;
        boolean sawNested = false;
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            String url = entry.url;
            assertTrue("清理范围只能是小红书域名: " + url,
                    url.startsWith("https://xiaohongshu.com/")
                            || url.startsWith("https://www.xiaohongshu.com/"));
            assertFalse("不能出现抖音域名", url.contains("douyin"));
            assertTrue("必须使用 Max-Age=0 删除", entry.value.contains("Max-Age=0"));
            assertTrue(entry.value.contains("Secure"));
            if (url.equals("https://xiaohongshu.com/") && entry.value.startsWith("web_session=")) {
                sawRoot = true;
                assertTrue("主域同时清理 host-only 与 Domain 形式",
                        entries.stream().anyMatch(e -> e.value.contains("Domain=.xiaohongshu.com")
                                && e.value.startsWith("web_session=")));
            }
            if (url.contains("/explore/") && entry.value.startsWith("explore_only=")) {
                sawNested = true;
                assertTrue(entry.value.contains("Path=/explore"));
            }
        }
        assertTrue("应包含 web_session 根清理", sawRoot);
        assertTrue("应包含嵌套路径发现的自定义字段清理", sawNested);

        // 真实执行清理：小红书 Cookie 被删除，抖音 Cookie 保留。
        android.webkit.CookieManager manager = android.webkit.CookieManager.getInstance();
        manager.setCookie("https://www.xiaohongshu.com/", "web_session=xhs-old-session");
        manager.setCookie("https://www.xiaohongshu.com/", "a1=xhs-old-a1");
        manager.setCookie("https://www.douyin.com/", "sessionid=douyin-keep-session");
        manager.flush();
        android.webkit.CookieManager.getInstance();
        // 通过主线程收集异步回调。
        AtomicReference<WebViewCookieCleanupSession.Result> result = new AtomicReference<>();
        AtomicInteger completed = new AtomicInteger();
        new XhsCookieProvider().clearWebViewSession(r -> {
            result.set(r);
            completed.incrementAndGet();
        });
        for (int i = 0; i < 120 && result.get() == null; i++) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Thread.sleep(25);
        }
        assertNotNull("清理必须在回调中交付结果", result.get());
        assertEquals(1, completed.get());
        String xhsAfter = manager.getCookie("https://www.xiaohongshu.com/");
        assertTrue("小红书 web_session 应被清理，实际: " + xhsAfter,
                xhsAfter == null || !xhsAfter.contains("web_session=xhs-old-session"));
        String douyinAfter = manager.getCookie("https://www.douyin.com/");
        assertNotNull("抖音 Cookie 不得被误删", douyinAfter);
        assertTrue(douyinAfter.contains("sessionid=douyin-keep-session"));
        // 兼容性：清理结果必须带诊断，即使 Robolectric 影子实现行为不同。
        assertNotNull(result.get().status);
        assertNotNull(result.get().diagnostic);
        assertEquals(0, result.get().lateCallbacks);
    }

    // ---------- 退出登录仅清理当前平台 ----------

    @Test
    public void logoutClearsOnlySelectedPlatformAfterCleanupCallback() throws Exception {
        assertTrue(repository.saveCookie(PlatformType.DOUYIN,
                "sessionid=douyin-logout-keep").success);
        assertTrue(repository.saveCookie(PlatformType.XHS,
                "web_session=xhs-logout-clear").success);
        AccountStatusRepository accounts = new AccountStatusRepository(context, repository);

        AtomicReference<AccountStatusRepository.LogoutResult> result = new AtomicReference<>();
        accounts.logout(PlatformType.XHS, result::set);
        for (int i = 0; i < 120 && result.get() == null; i++) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Thread.sleep(25);
        }
        assertNotNull("退出登录必须等待清理回调后通知结果", result.get());
        assertEquals(PlatformType.XHS, result.get().platform);
        assertNotNull(result.get().cleanupStatus);
        assertNotNull(result.get().diagnostic);
        assertEquals(CookieStatus.NOT_CONFIGURED, repository.snapshot(PlatformType.XHS).status);
        assertEquals("退出小红书不得清除抖音 Cookie",
                "sessionid=douyin-logout-keep", Prefs.getCookie(context));
        assertEquals(CookieStatus.UNVERIFIED, repository.snapshot(PlatformType.DOUYIN).status);
        assertEquals("未登录", accounts.snapshot(PlatformType.XHS).accountName);
    }

    private static void awaitResult(AtomicReference<CookieValidationService.CallbackResult> ref)
            throws InterruptedException {
        for (int i = 0; i < 200 && ref.get() == null; i++) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Thread.sleep(20);
        }
        assertNotNull("验证服务应在主线程回调结果", ref.get());
    }
}
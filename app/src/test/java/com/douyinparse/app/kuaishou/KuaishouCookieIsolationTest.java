package com.douyinparse.app.kuaishou;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.account.CookieInputValidation;
import com.douyinparse.app.account.PlatformCookieRepository;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.cookie.KuaishouCookieProvider;
import com.douyinparse.app.core.cookie.WebViewCookieCleanupSession;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.security.KuaishouCookieInspector;
import com.douyinparse.app.kuaishou.security.KuaishouCookiePolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.net.URL;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouCookieIsolationTest {

    private Context context;
    private PlatformCookieRepository repository;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        repository = new PlatformCookieRepository(context);
        repository.clearCookie(PlatformType.DOUYIN);
        repository.clearCookie(PlatformType.XHS);
        repository.clearCookie(PlatformType.KUAISHOU);
    }

    @After
    public void tearDown() {
        repository.clearCookie(PlatformType.DOUYIN);
        repository.clearCookie(PlatformType.XHS);
        repository.clearCookie(PlatformType.KUAISHOU);
    }

    @Test
    public void kuaishouCookieStoredIndependentlyAndClearIsolation() {
        PlatformCookieRepository.SaveResult douyin = repository.saveCookie(
                PlatformType.DOUYIN, "sessionid=douyin-secret");
        PlatformCookieRepository.SaveResult xhs = repository.saveCookie(
                PlatformType.XHS, "web_session=xhs-secret");
        PlatformCookieRepository.SaveResult kuaishou = repository.saveCookie(
                PlatformType.KUAISHOU,
                "did=web_123; kuaishou.server.web_st=ks-secret; kuaishou.web.cp.api=api-secret");
        assertTrue(douyin.success);
        assertTrue(xhs.success);
        assertTrue(kuaishou.success);
        assertTrue(kuaishou.snapshot.configured);
        assertFalse(kuaishou.snapshot.maskedPreview.isEmpty());

        DouyinCookieProvider douyinProvider = new DouyinCookieProvider();
        XhsCookieProvider xhsProvider = new XhsCookieProvider();
        KuaishouCookieProvider kuaishouProvider = new KuaishouCookieProvider();
        assertEquals("sessionid=douyin-secret", douyinProvider.getCookie(context));
        assertEquals("web_session=xhs-secret", xhsProvider.getCookie(context));
        assertEquals("did=web_123; kuaishou.server.web_st=ks-secret; kuaishou.web.cp.api=api-secret",
                kuaishouProvider.getCookie(context));

        repository.clearCookie(PlatformType.KUAISHOU);
        assertEquals("", kuaishouProvider.getCookie(context));
        assertEquals("抖音登录态不得被快手清理", "sessionid=douyin-secret",
                douyinProvider.getCookie(context));
        assertEquals("小红书登录态不得被快手清理", "web_session=xhs-secret",
                xhsProvider.getCookie(context));

        assertTrue(repository.saveCookie(PlatformType.KUAISHOU, "did=web_456").success);
        repository.clearCookie(PlatformType.DOUYIN);
        assertEquals("", douyinProvider.getCookie(context));
        assertEquals("小红书登录态不得被抖音清理", "web_session=xhs-secret",
                xhsProvider.getCookie(context));
        assertEquals("快手登录态不得被抖音清理", "did=web_456",
                kuaishouProvider.getCookie(context));
    }

    @Test
    public void kuaishouValidationStripsSetCookieAttributesAndDomainToken() {
        CookieInputValidation withAttrs = repository.validateInput(PlatformType.KUAISHOU,
                "did=web_123; kuaishou.web.cp.api=abc; Path=/; Domain=.kuaishou.com; Secure; HttpOnly");
        assertTrue(withAttrs.errorMessage, withAttrs.valid);

        assertTrue(repository.saveCookie(PlatformType.KUAISHOU,
                "kuaishou.com; did=web_123; v.kuaishou.com").success);
        assertEquals("did=web_123", new KuaishouCookieProvider().getCookie(context));

        String bare = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz012345";
        assertTrue(repository.validateInput(PlatformType.KUAISHOU, bare).valid);
        assertTrue(repository.saveCookie(PlatformType.KUAISHOU, bare).success);
        assertEquals("kuaishou_cookie=" + bare, new KuaishouCookieProvider().getCookie(context));

        assertFalse(repository.validateInput(PlatformType.KUAISHOU, "").valid);
        assertFalse(repository.validateInput(PlatformType.KUAISHOU, "did=abc; broken").valid);
        assertFalse(repository.validateInput(PlatformType.KUAISHOU,
                "kuaishou.com.evil.com; did=abc").valid);
    }

    @Test
    public void cookieAcceptDomainsAreStrictlySeparatedFromSendHosts() {
        assertTrue(KuaishouCookiePolicy.isCookieAcceptDomainToken("kuaishou.com"));
        assertTrue(KuaishouCookiePolicy.isCookieAcceptDomainToken(".kuaishou.com"));
        assertTrue(KuaishouCookiePolicy.isCookieAcceptDomainToken("v.kuaishou.com"));
        assertTrue(KuaishouCookiePolicy.isCookieAcceptDomainToken("v.m.chenzhongtech.com"));
        assertTrue(KuaishouCookiePolicy.isCookieAcceptDomainToken("www.kuaishou.cn"));
        assertFalse(KuaishouCookiePolicy.isCookieAcceptDomainToken("kuaishou.com.evil.com"));
        assertFalse(KuaishouCookiePolicy.isCookieAcceptDomainToken("evil-kuaishou.com"));
        assertFalse(KuaishouCookiePolicy.isCookieAcceptDomainToken("evilkwimgs.com"));
        assertFalse(KuaishouCookiePolicy.isCookieAcceptDomainToken("kwimgs.com"));

        assertTrue(KuaishouCookiePolicy.isCookieSendHost("www.kuaishou.com"));
        assertTrue(KuaishouCookiePolicy.isCookieSendHost("kuaishou.com"));
        assertTrue(KuaishouCookiePolicy.isCookieSendHost("WWW.KUAISHOU.COM"));
        assertFalse("子域不得仅因属于平台根域就自动发送 Cookie",
                KuaishouCookiePolicy.isCookieSendHost("v.kuaishou.com"));
        assertFalse(KuaishouCookiePolicy.isCookieSendHost("evil.kuaishou.com"));
        assertFalse(KuaishouCookiePolicy.isCookieSendHost("v.m.chenzhongtech.com"));
        assertFalse(KuaishouCookiePolicy.isCookieSendHost("www.kuaishou.com.evil.com"));
        assertEquals(2, KuaishouCookiePolicy.COOKIE_SEND_HOSTS.size());
    }

    @Test
    public void localInspectorValidatesCredentialStructure() {
        String token = "A".repeat(120);
        KuaishouCookieInspector.Result real = KuaishouCookieInspector.inspect(
                "kpf=PC_WEB; did=web_69abcdef0123456789; kuaishou.server.webday7_st=" + token
                        + "; kuaishou.server.webday7_ph=0123456789abcdef0123456789abcdef0123"
                        + "; kuaishou.web.cp.api_st=" + "C".repeat(80) + "; userId=199920825");
        assertTrue(real.reason, real.valid);
        assertEquals("kuaishou.server.webday7_st", real.tokenField);
        assertTrue(real.reason.contains("未联网核验"));

        KuaishouCookieInspector.Result oldName = KuaishouCookieInspector.inspect(
                "kuaishou.server.web_st=" + "B".repeat(64));
        assertTrue(oldName.reason, oldName.valid);
        assertEquals("kuaishou.server.web_st", oldName.tokenField);

        KuaishouCookieInspector.Result missing = KuaishouCookieInspector.inspect(
                "did=web_abc; kpf=PC_WEB");
        assertFalse(missing.valid);
        assertTrue(missing.reason.contains("缺少快手登录凭据"));

        KuaishouCookieInspector.Result creatorOnly = KuaishouCookieInspector.inspect(
                "kuaishou.web.cp.api_st=" + "C".repeat(64) + "; kuaishou.web.cp.api_ph=abc");
        assertFalse(creatorOnly.valid);
        assertTrue(creatorOnly.reason.contains("创作者平台"));

        KuaishouCookieInspector.Result shortToken = KuaishouCookieInspector.inspect(
                "kuaishou.server.webday7_st=short-token");
        assertFalse(shortToken.valid);
        assertTrue(shortToken.reason.contains("长度不足"));

        KuaishouCookieInspector.Result badChars = KuaishouCookieInspector.inspect(
                "kuaishou.server.webday7_st=" + "A".repeat(31) + " bad");
        assertFalse(badChars.valid);
        assertTrue(badChars.reason.contains("格式异常"));

        KuaishouCookieInspector.Result badUserId = KuaishouCookieInspector.inspect(
                "kuaishou.server.webday7_st=" + token + "; userId=abc");
        assertFalse(badUserId.valid);
        assertTrue(badUserId.reason.contains("userId"));

        assertFalse(KuaishouCookieInspector.inspect("").valid);
        assertFalse(KuaishouCookieInspector.inspect(null).valid);
    }

    @Test
    public void webViewCleanupEntriesOnlyTargetExactKuaishouHosts() throws Exception {
        List<WebViewCookieCleanupSession.Entry> entries =
                KuaishouCookieProvider.buildEntries(url -> null);
        assertFalse(entries.isEmpty());
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            String host = new URL(entry.url).getHost();
            assertTrue("unexpected cleanup host: " + host,
                    "www.kuaishou.com".equals(host) || "kuaishou.com".equals(host)
                            || "v.kuaishou.com".equals(host)
                            || "www.kuaishou.cn".equals(host) || "kuaishou.cn".equals(host)
                            || "v.kuaishou.cn".equals(host)
                            || "v.m.chenzhongtech.com".equals(host)
                            || "v.m.chenzhongtech.cn".equals(host));
            assertFalse(host.endsWith("douyin.com"));
            assertFalse(host.endsWith("xiaohongshu.com"));
        }
    }
}
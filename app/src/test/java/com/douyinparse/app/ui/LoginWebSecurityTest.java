package com.douyinparse.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.douyinparse.app.R;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.LoginWebSecurityPolicy;
import com.douyinparse.app.util.Prefs;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLog;
import org.robolectric.shadows.ShadowToast;

import java.util.List;

/**
 * SEC-03 回归：登录 WebView 主框架域名、弹窗、任意 Scheme/Intent、混合内容与敏感日志。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LoginWebSecurityTest {

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void policyAllowsOnlyExactOfficialHttpsMainFrameHosts() {
        String[] allowedDouyin = {
                "https://www.douyin.com/login_page",
                "https://sso.douyin.com/get_qrcode/",
                "https://passport.douyin.com/",
                "https://m.douyin.com/",
                "https://douyin.com/",
                "https://www.iesdouyin.com/share/video/1"
        };
        for (String url : allowedDouyin) {
            assertEquals(url, LoginWebSecurityPolicy.Action.ALLOW_IN_WEBVIEW,
                    LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, Uri.parse(url), true));
            assertEquals(url, LoginWebSecurityPolicy.Action.ALLOW_IN_WEBVIEW,
                    LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, Uri.parse(url), false));
        }
        String[] malicious = {
                "https://evildouyin.com/",
                "https://douyin.com.evil.com/",
                "https://www.douyin.com.evil.com/",
                "https://www.douyin.com@evil.com/",
                "https://user:pass@www.douyin.com/",
                "https://www.douyin.com:8443/login",
                "https://evil-douyin.com/",
                "https://sub.unknown-douyin.com/"
        };
        for (String url : malicious) {
            assertEquals(url, LoginWebSecurityPolicy.Action.BLOCK,
                    LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, Uri.parse(url), true));
            if (url.contains("@")) {
                assertEquals(url, LoginWebSecurityPolicy.Action.BLOCK,
                        LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, Uri.parse(url), false));
            } else {
                assertEquals(url, LoginWebSecurityPolicy.Action.OPEN_EXTERNAL,
                        LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, Uri.parse(url), false));
            }
            assertFalse(url, LoginWebSecurityPolicy.isAllowedMainFrameUrl(PlatformType.DOUYIN, url));
        }
        String[] allowedXhs = {
                "https://www.xiaohongshu.com/login",
                "https://www.xiaohongshu.com/explore",
                "https://xiaohongshu.com/",
                "https://login.xiaohongshu.com/"
        };
        for (String url : allowedXhs) {
            assertEquals(url, LoginWebSecurityPolicy.Action.ALLOW_IN_WEBVIEW,
                    LoginWebSecurityPolicy.decide(PlatformType.XHS, Uri.parse(url), false));
        }
        String[] maliciousXhs = {
                "https://xiaohongshu.com.evil.com/",
                "https://www.xiaohongshu.com.evil.com/login",
                "https://evilxiaohongshu.com/",
                "https://www.xiaohongshu.com@evil.com/",
                "https://www.xiaohongshu.com:8443/login",
                "http://www.xiaohongshu.com/login"
        };
        for (String url : maliciousXhs) {
            assertEquals(url, LoginWebSecurityPolicy.Action.BLOCK,
                    LoginWebSecurityPolicy.decide(PlatformType.XHS, Uri.parse(url), false));
            assertFalse(url, LoginWebSecurityPolicy.isAllowedMainFrameUrl(PlatformType.XHS, url));
        }
    }

    @Test
    public void nonHttpSchemesIntentAndCredentialsAreAlwaysBlocked() {
        String[] blocked = {
                "intent://www.douyin.com/#Intent;scheme=https;package=com.ss.android.ugc.aweme;end",
                "snssdk1128://aweme/detail/123?token=secret",
                "javascript:alert(document.cookie)",
                "file:///data/data/com.douyinparse.app/shared_prefs/douyin_prefs.xml",
                "content://com.douyinparse.app.provider/secret",
                "data:text/html,<script>alert(1)</script>",
                "about:blank",
                "ftp://www.douyin.com/file"
        };
        for (String url : blocked) {
            Uri uri = Uri.parse(url);
            assertEquals(url, LoginWebSecurityPolicy.Action.BLOCK,
                    LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, uri, false));
            assertEquals(url, LoginWebSecurityPolicy.Action.BLOCK,
                    LoginWebSecurityPolicy.decide(PlatformType.DOUYIN, uri, true));
            assertEquals(url, LoginWebSecurityPolicy.Action.BLOCK,
                    LoginWebSecurityPolicy.decide(PlatformType.XHS, uri, false));
            assertFalse(url, LoginWebSecurityPolicy.isSafeExternalHttpUri(uri));
            assertFalse(url, LoginWebSecurityPolicy.isAllowedMainFrameUrl(PlatformType.DOUYIN, url));
        }
    }

    @Test
    public void activitySendsExternalHttpToBrowserButNeverHandlesIntentOrArbitraryScheme() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();
        Prefs.setDesktopUa(activity, false);

        // intent:// 与任意 scheme 不得解析 Intent，也不得启动任何 Activity。
        assertTrue(activity.handleNavigationForTest(Uri.parse(
                "intent://www.douyin.com/#Intent;scheme=https;package=com.ss.android.ugc.aweme;end")));
        assertNull("不得把 intent:// 解析并启动 Activity",
                Shadows.shadowOf(activity).getNextStartedActivity());
        assertTrue(activity.handleNavigationForTest(Uri.parse("snssdk1128://detail/123")));
        assertNull("不得把任意 scheme 直接交给 ACTION_VIEW",
                Shadows.shadowOf(activity).getNextStartedActivity());
        assertTrue(activity.handleNavigationForTest(Uri.parse("javascript:alert(1)")));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());

        // 允许的官方主框架链接留在 WebView（返回 false，不启动外部 Activity）。
        assertFalse(activity.handleNavigationForTest(
                Uri.parse("https://sso.douyin.com/get_qrcode/?next=https%3A%2F%2Fwww.douyin.com%2F")));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());

        // 外部 HTTPS 不加载进带登录态的 WebView，只交给系统浏览器。
        Uri external = Uri.parse("https://evil.example/path?token=TOPSECRET#frag");
        assertTrue(activity.handleNavigationForTest(external));
        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull("外部 HTTPS 应交给系统浏览器", started);
        assertEquals(Intent.ACTION_VIEW, started.getAction());
        assertEquals(external, started.getData());
        assertTrue(started.hasCategory(Intent.CATEGORY_BROWSABLE));
        assertNull("外部 URI 不得附带 Intent extras", started.getExtras());
        assertNull(started.getComponent());
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());

        // 扫码模式不离开登录页，外部链接直接阻止。
        Prefs.setDesktopUa(activity, true);
        assertTrue(activity.handleNavigationForTest(Uri.parse("https://evil.example/popup")));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test
    public void popupNavigationUsesSameAllowlistAndNeverOpensMaliciousPage() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();
        Prefs.setDesktopUa(activity, false);
        assertEquals(LoginWebSecurityPolicy.Action.ALLOW_IN_WEBVIEW,
                activity.decidePopupAction(Uri.parse("https://sso.douyin.com/auth")));
        assertEquals(LoginWebSecurityPolicy.Action.OPEN_EXTERNAL,
                activity.decidePopupAction(Uri.parse("https://evil.example/popup?token=secret")));
        assertEquals(LoginWebSecurityPolicy.Action.OPEN_EXTERNAL,
                activity.decidePopupAction(Uri.parse("https://douyin.com.evil.com/popup")));
        assertEquals(LoginWebSecurityPolicy.Action.BLOCK,
                activity.decidePopupAction(Uri.parse("intent://www.douyin.com/#Intent;end")));
        assertEquals(LoginWebSecurityPolicy.Action.BLOCK,
                activity.decidePopupAction(Uri.parse("snssdk1128://popup")));

        Prefs.setDesktopUa(activity, true);
        assertEquals("扫码模式弹窗外部域名必须阻止",
                LoginWebSecurityPolicy.Action.BLOCK,
                activity.decidePopupAction(Uri.parse("https://evil.example/popup")));
    }

    @Test
    public void loginWebViewsDisableMixedContentFileAccessAndAutoPopups() {
        ActivityController<LoginWebActivity> douyinController =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity douyin = douyinController.get();
        idle();
        WebView douyinWeb = douyin.findViewById(R.id.login_web);
        WebSettings ds = douyinWeb.getSettings();
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, ds.getMixedContentMode());
        assertFalse("不得允许 file:// 访问", ds.getAllowFileAccess());
        assertFalse("不得允许 content:// 访问", ds.getAllowContentAccess());
        assertFalse("不得允许脚本自动开窗", ds.getJavaScriptCanOpenWindowsAutomatically());
        assertTrue(ds.getJavaScriptEnabled());

        ActivityController<XhsLoginWebActivity> xhsController =
                Robolectric.buildActivity(XhsLoginWebActivity.class).setup();
        XhsLoginWebActivity xhs = xhsController.get();
        idle();
        WebView xhsWeb = xhs.findViewById(R.id.web_view);
        WebSettings xs = xhsWeb.getSettings();
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, xs.getMixedContentMode());
        assertFalse(xs.getAllowFileAccess());
        assertFalse(xs.getAllowContentAccess());
        assertFalse(xs.getJavaScriptCanOpenWindowsAutomatically());
        assertTrue(xs.getJavaScriptEnabled());

        // 小红书恶意域名/任意 scheme 均留在站内策略之外。
        assertFalse(xhs.handleNavigationForTest(Uri.parse("https://www.xiaohongshu.com/login")));
        assertTrue(xhs.handleNavigationForTest(Uri.parse("https://www.xiaohongshu.com.evil.com/login")));
        assertTrue(xhs.handleNavigationForTest(Uri.parse("https://evilxiaohongshu.com/")));
        assertTrue(xhs.handleNavigationForTest(Uri.parse("intent://www.xiaohongshu.com/#Intent;end")));
        assertTrue(xhs.handleNavigationForTest(Uri.parse("snssdk1128://xhs")));
        assertTrue(xhs.handleNavigationForTest(Uri.parse("https://www.xiaohongshu.com:8443/login")));
        assertFalse(LoginWebSecurityPolicy.isXhsLoginPageUrl("https://www.xiaohongshu.com.evil.com/explore"));
    }

    @Test
    public void logsAndDiagnosticsNeverContainCompleteSensitiveUri() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();
        Prefs.setDesktopUa(activity, false);
        ShadowLog.clear();

        Uri secretUri = Uri.parse("https://evil.example/private/path?token=TOPSECRET#frag");
        activity.handleNavigationForTest(secretUri);
        ShadowLog.LogItem last = ShadowLog.getLogsForTag("LoginWeb").get(
                ShadowLog.getLogsForTag("LoginWeb").size() - 1);
        assertTrue("日志只允许 scheme://host，实际：" + last.msg,
                last.msg.contains("https://evil.example"));
        assertFalse("日志不得包含完整 URI/查询串/路径", last.msg.contains("TOPSECRET"));
        assertFalse(last.msg.contains("/private/path"));
        assertFalse(last.msg.contains("frag"));

        activity.handleNavigationForTest(Uri.parse(
                "intent://www.douyin.com/secret?token=TOPSECRET#Intent;end"));
        List<ShadowLog.LogItem> logs = ShadowLog.getLogsForTag("LoginWeb");
        for (ShadowLog.LogItem item : logs) {
            assertFalse("任何日志都不得输出完整敏感 URI: " + item.msg,
                    item.msg.contains("TOPSECRET"));
        }
        assertEquals("https://evil.example",
                LoginWebSecurityPolicy.sanitizeUrlForLog("https://user:pass@evil.example:8443/path?q=1#x")
                        .replace(":8443", ""));
        assertEquals("https://evil.example",
                LoginWebSecurityPolicy.sanitizeUrlForLog("https://evil.example/secret?token=abc"));
        assertEquals("intent://www.douyin.com",
                LoginWebSecurityPolicy.sanitizeUrlForLog(
                        "intent://www.douyin.com/x?token=abc#Intent;end"));
        assertEquals("(invalid)",
                LoginWebSecurityPolicy.sanitizeUrlForLog("https://[bad"));
    }

    @Test
    public void manualCookieDialogDoesNotPrefillSavedOrClipboardCookie() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                Context.CLIPBOARD_SERVICE);
        assertNotNull(clipboard);
        clipboard.setPrimaryClip(ClipData.newPlainText("cookie",
                "sessionid=SECRET-FROM-CLIPBOARD; ttwid=1"));
        Prefs.setCookie(activity, "sessionid=SECRET-SAVED; ttwid=2");

        activity.showManualDialog();
        idle();
        AlertDialog dialog = activity.getManualDialog();
        assertNotNull(dialog);
        EditText input = dialog.findViewById(R.id.manual_cookie_input);
        assertNotNull(input);
        assertEquals("手动输入对话框不得明文回填已保存/剪贴板 Cookie",
                "", input.getText().toString());
        assertFalse(String.valueOf(input.getHint()).contains("SECRET"));
    }
}
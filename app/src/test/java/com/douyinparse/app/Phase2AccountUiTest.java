package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.account.CookieSnapshot;
import com.douyinparse.app.account.CookieStatus;
import com.douyinparse.app.account.CookieValidationService;
import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.ui.CookieCenterActivity;
import com.douyinparse.app.ui.LoginCenterActivity;
import com.douyinparse.app.ui.LoginWebActivity;
import com.douyinparse.app.ui.PlatformAccountCardView;
import com.douyinparse.app.ui.SettingsFragment;
import com.douyinparse.app.ui.XhsLoginWebActivity;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.button.MaterialButtonToggleGroup;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Phase 2 UI 重构测试：登录页面、Cookie 管理页面、设置页状态/入口、登录状态组件、
 * 脱敏确认、二次确认、防重复点击、网络失败不误判、平台隔离与 WebView 清理时序。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase2AccountUiTest {

    private Context context;

    @Before
    public void setUp() {
        AccountServices.resetForTest();
        context = ApplicationProvider.getApplicationContext();
        AccountServices.get(context).cookieRepository().clearCookie(PlatformType.DOUYIN);
        AccountServices.get(context).cookieRepository().clearCookie(PlatformType.XHS);
        CookieManager manager = CookieManager.getInstance();
        manager.removeAllCookies(null);
        manager.flush();
    }

    // ---------- 登录页面 ----------

    @Test
    public void loginCenterShowsIndependentStatusesAndOpensPlatformSpecificLogin() {
        LoginCenterActivity activity = Robolectric.buildActivity(LoginCenterActivity.class)
                .setup().get();
        idle();

        PlatformAccountCardView douyinCard = activity.findViewById(R.id.login_center_card_douyin);
        PlatformAccountCardView xhsCard = activity.findViewById(R.id.login_center_card_xhs);
        assertNotNull(douyinCard);
        assertNotNull(xhsCard);
        assertEquals("未登录", text(douyinCard, R.id.account_card_name));
        assertEquals("未登录", text(douyinCard, R.id.account_card_status));
        assertEquals("登录抖音", text(douyinCard, R.id.account_card_login));
        assertEquals(View.INVISIBLE, douyinCard.findViewById(R.id.account_card_logout).getVisibility());
        assertEquals("未登录", text(xhsCard, R.id.account_card_name));
        assertEquals("登录小红书", text(xhsCard, R.id.account_card_login));
        assertEquals(View.INVISIBLE, xhsCard.findViewById(R.id.account_card_logout).getVisibility());

        // 配置两个平台不同状态：抖音有效、小红书未验证，互不串台。
        AccountServices services = AccountServices.get(activity);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.DOUYIN,
                "sessionid=douyin-session-1234567890").success);
        assertTrue(services.cookieRepository().recordValidationResult(PlatformType.DOUYIN,
                services.cookieRepository().fingerprint(PlatformType.DOUYIN,
                        "sessionid=douyin-session-1234567890"),
                CookieStatus.VALID, 10L, "验证有效", "抖音昵称", ""));
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=xhs-session-1234567890").success);
        activity.refreshStateForTest();
        idle();

        assertEquals("抖音昵称", text(douyinCard, R.id.account_card_name));
        assertEquals("已登录", text(douyinCard, R.id.account_card_status));
        assertEquals("重新登录", text(douyinCard, R.id.account_card_login));
        assertEquals(View.VISIBLE, douyinCard.findViewById(R.id.account_card_logout).getVisibility());
        assertEquals("小红书账号", text(xhsCard, R.id.account_card_name));
        assertEquals("已配置，未验证", text(xhsCard, R.id.account_card_status));
        assertEquals("重新登录", text(xhsCard, R.id.account_card_login));
        assertEquals(View.VISIBLE, xhsCard.findViewById(R.id.account_card_logout).getVisibility());
        assertFalse(text(xhsCard, R.id.account_card_cookie_preview).contains("xhs-session-1234567890"));

        // 点击抖音登录 -> 抖音登录页；点击小红书登录 -> 小红书登录页。
        douyinCard.findViewById(R.id.account_card_login).performClick();
        idle();
        ShadowActivity.IntentForResult douyinIntent =
                Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(douyinIntent);
        assertEquals(LoginWebActivity.class.getName(),
                douyinIntent.intent.getComponent().getClassName());
        xhsCard.findViewById(R.id.account_card_login).performClick();
        idle();
        ShadowActivity.IntentForResult xhsIntent =
                Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(xhsIntent);
        assertEquals(XhsLoginWebActivity.class.getName(),
                xhsIntent.intent.getComponent().getClassName());

        // 管理 Cookie -> Cookie 管理页并携带平台 extra。
        xhsCard.findViewById(R.id.account_card_cookie).performClick();
        idle();
        Intent cookieIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(cookieIntent);
        assertEquals(CookieCenterActivity.class.getName(),
                cookieIntent.getComponent().getClassName());
        assertEquals(PlatformType.XHS.id, cookieIntent.getStringExtra(
                CookieCenterActivity.EXTRA_PLATFORM));
    }

    @Test
    public void loginCenterLogoutNeedsConfirmationAndOnlyClearsSelectedPlatform() {
        AccountServices services = AccountServices.get(context);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.DOUYIN,
                "sessionid=douyin-keep-1234567890").success);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=xhs-clear-1234567890").success);
        LoginCenterActivity activity = Robolectric.buildActivity(LoginCenterActivity.class)
                .setup().get();
        idle();
        PlatformAccountCardView xhsCard = activity.findViewById(R.id.login_center_card_xhs);

        xhsCard.findViewById(R.id.account_card_logout).performClick();
        idle();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("退出登录必须二次确认", confirm);
        String message = dialogMessage(confirm);
        assertTrue("确认框应说明仅影响小红书: " + message, message.contains("不影响抖音"));
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertTrue("取消退出后 Cookie 保留",
                services.cookieRepository().snapshot(PlatformType.XHS).configured);

        xhsCard.findViewById(R.id.account_card_logout).performClick();
        idle();
        AlertDialog confirm2 = (AlertDialog) ShadowDialog.getLatestDialog();
        confirm2.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitForText(xhsCard, R.id.account_card_status, "未登录");
        assertEquals("小红书 Cookie 应已清除",
                CookieStatus.NOT_CONFIGURED, services.cookieRepository()
                        .snapshot(PlatformType.XHS).status);
        assertEquals("退出小红书不得清除抖音 Cookie",
                "sessionid=douyin-keep-1234567890", Prefs.getCookie(activity));
        assertEquals("抖音状态不得受影响", CookieStatus.UNVERIFIED,
                services.cookieRepository().snapshot(PlatformType.DOUYIN).status);
        assertEquals("已退出小红书登录", ShadowToast.getTextOfLatestToast());
    }

    // ---------- Cookie 管理页面 ----------

    @Test
    public void cookieCenterImportValidatesThenConfirmsMaskedPreviewBeforeSaving() {
        CookieCenterActivity activity = openCookieCenter(PlatformType.XHS);
        assertEquals("未配置", text(activity, R.id.cookie_platform_status));
        assertEquals("未配置", text(activity, R.id.cookie_value_config));
        assertEquals("尚未检测", text(activity, R.id.cookie_value_validated));
        assertEquals("—", text(activity, R.id.cookie_value_result));
        assertEquals("未记录", text(activity, R.id.cookie_value_updated));
        assertFalse(activity.findViewById(R.id.cookie_btn_validate).isEnabled());
        assertFalse(activity.findViewById(R.id.cookie_btn_clear).isEnabled());
        assertEquals("手动导入 Cookie", text(activity, R.id.cookie_btn_import));

        // 缺少 web_session：内联报错，不进入确认框、不保存。
        activity.findViewById(R.id.cookie_btn_import).performClick();
        idle();
        AlertDialog importDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        EditText input = importDialog.findViewById(R.id.cookie_import_input);
        input.setText("a1=not-a-session-value");
        importDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertEquals(View.VISIBLE, importDialog.findViewById(R.id.cookie_import_error).getVisibility());
        assertTrue(((TextView) importDialog.findViewById(R.id.cookie_import_error))
                .getText().toString().contains("web_session"));
        assertTrue("格式错误时导入框不能关闭", importDialog.isShowing());
        assertFalse(AccountServices.get(activity).cookieRepository()
                .snapshot(PlatformType.XHS).configured);

        // 合法输入：出现脱敏确认框；取消不保存，确认后才保存为未验证。
        String raw = "Cookie: web_session=xhs-super-secret-1234567890; a1=xhs-a1-value";
        input.setText(raw);
        importDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotEquals(importDialog, confirm);
        String confirmText = dialogMessage(confirm);
        assertTrue("确认框应展示脱敏摘要: " + confirmText, confirmText.contains("****"));
        assertTrue(confirmText.contains("web_session="));
        assertFalse("确认框不得出现完整值", confirmText.contains("xhs-super-secret-1234567890"));
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertFalse("取消确认后不能保存",
                AccountServices.get(activity).cookieRepository()
                        .snapshot(PlatformType.XHS).configured);

        activity.findViewById(R.id.cookie_btn_import).performClick();
        idle();
        AlertDialog import2 = (AlertDialog) ShadowDialog.getLatestDialog();
        ((EditText) import2.findViewById(R.id.cookie_import_input)).setText(raw);
        import2.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        AlertDialog confirm2 = (AlertDialog) ShadowDialog.getLatestDialog();
        confirm2.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        CookieSnapshot saved = AccountServices.get(activity).cookieRepository()
                .snapshot(PlatformType.XHS);
        assertTrue(saved.configured);
        assertEquals(CookieStatus.UNVERIFIED, saved.status);
        assertEquals("已配置，未验证", text(activity, R.id.cookie_platform_status));
        assertEquals("已配置", text(activity, R.id.cookie_value_config));
        assertNotEquals("未记录", text(activity, R.id.cookie_value_updated));
        assertEquals("尚未检测", text(activity, R.id.cookie_value_validated));
        assertEquals("已配置，未验证", text(activity, R.id.cookie_value_result));
        assertEquals("更新 Cookie", text(activity, R.id.cookie_btn_import));
        assertTrue(activity.findViewById(R.id.cookie_btn_validate).isEnabled());
        assertTrue(activity.findViewById(R.id.cookie_btn_clear).isEnabled());
        String preview = text(activity, R.id.cookie_value_preview);
        assertTrue(preview.contains("****"));
        assertFalse("页面不能展示完整 Cookie", preview.contains("xhs-super-secret-1234567890"));
        assertEquals("小红书 Cookie 已保存（已配置，未验证）", ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void cookieCenterSwitchingPlatformKeepsDataIsolated() {
        AccountServices services = AccountServices.get(context);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.DOUYIN,
                "sessionid=douyin-secret-1234567890").success);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=xhs-secret-1234567890").success);

        CookieCenterActivity activity = openCookieCenter(PlatformType.DOUYIN);
        assertEquals("抖音", String.valueOf(activity.findViewById(R.id.cookie_platform_badge)
                .getContentDescription()));
        assertEquals("抖音", text(activity, R.id.cookie_platform_name));
        assertEquals("已配置，未验证", text(activity, R.id.cookie_platform_status));
        String douyinPreview = text(activity, R.id.cookie_value_preview);
        assertTrue(douyinPreview.contains("sessionid="));
        assertFalse(douyinPreview.contains("douyin-secret-1234567890"));
        assertFalse(douyinPreview.contains("xhs-secret-1234567890"));

        MaterialButtonToggleGroup group = activity.findViewById(R.id.cookie_platform_group);
        group.check(R.id.btn_cookie_tab_xhs);
        idle();
        assertEquals("小红书", String.valueOf(activity.findViewById(R.id.cookie_platform_badge)
                .getContentDescription()));
        assertEquals("小红书", text(activity, R.id.cookie_platform_name));
        String xhsPreview = text(activity, R.id.cookie_value_preview);
        assertTrue(xhsPreview.contains("web_session="));
        assertFalse(xhsPreview.contains("xhs-secret-1234567890"));
        assertFalse(xhsPreview.contains("douyin-secret-1234567890"));
        assertTrue(text(activity, R.id.cookie_isolation_note).contains("小红书"));

        group.check(R.id.btn_cookie_tab_douyin);
        idle();
        assertEquals(douyinPreview, text(activity, R.id.cookie_value_preview));
    }

    @Test
    public void cookieCenterValidationGuardsRapidClicksAndDistinguishesFailures() throws Exception {
        AccountServices services = AccountServices.get(context);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=validate-cookie-1234567890").success);
        CookieCenterActivity activity = openCookieCenter(PlatformType.XHS);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        services.validationService().setProbeForTest(PlatformType.XHS, (platform, cookie) -> {
            calls.incrementAndGet();
            started.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            return CookieValidationService.ProbeResult.valid("", "");
        });
        View validate = activity.findViewById(R.id.cookie_btn_validate);
        View clear = activity.findViewById(R.id.cookie_btn_clear);
        validate.performClick();
        assertTrue("检测应在后台线程启动", started.await(2, TimeUnit.SECONDS));
        idle();
        assertFalse("检测中必须禁用检测按钮", validate.isEnabled());
        assertFalse("检测中必须禁用清除按钮", clear.isEnabled());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cookie_busy_row).getVisibility());
        assertTrue(text(activity, R.id.cookie_busy_text).contains("正在检测"));
        validate.performClick();
        validate.performClick();
        assertEquals("快速连点不得启动第二次请求", 1, calls.get());
        release.countDown();
        waitForText(activity, R.id.cookie_platform_status, "验证有效");
        assertTrue(validate.isEnabled());
        assertTrue(clear.isEnabled());
        assertEquals(View.GONE, activity.findViewById(R.id.cookie_busy_row).getVisibility());
        assertEquals("验证有效", ShadowToast.getTextOfLatestToast());

        // 网络不可用：状态和文案明确区分，不判失效。
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=network-cookie-1234567890").success);
        activity.refreshStateForTest();
        idle();
        services.validationService().setProbeForTest(PlatformType.XHS,
                (platform, cookie) -> CookieValidationService.ProbeResult
                        .networkUnavailable("网络连接异常: UnknownHostException"));
        validate.performClick();
        waitForText(activity, R.id.cookie_platform_status, "网络不可用");
        assertEquals("网络不可用", text(activity, R.id.cookie_value_result));
        assertTrue("应展示具体验证失败原因: " + text(activity, R.id.cookie_value_reason),
                text(activity, R.id.cookie_value_reason).contains("网络连接异常"));
        assertEquals("网络不可用", text(activity, R.id.cookie_platform_status));
        assertEquals("网络不可用", ShadowToast.getTextOfLatestToast());
        assertEquals("网络不可用", services.accountStatusRepository()
                .snapshot(PlatformType.XHS).statusTitle);
        assertNotEquals("登录失效", services.accountStatusRepository()
                .snapshot(PlatformType.XHS).accountName);

        // 验证失败，原因未知：也不能当作失效。
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=unknown-cookie-1234567890").success);
        activity.refreshStateForTest();
        idle();
        services.validationService().setProbeForTest(PlatformType.XHS,
                (platform, cookie) -> CookieValidationService.ProbeResult
                        .unknownFailure("响应格式异常"));
        validate.performClick();
        waitForText(activity, R.id.cookie_platform_status, "验证失败，原因未知");
        assertEquals("验证失败，原因未知", text(activity, R.id.cookie_value_result));
        assertTrue(text(activity, R.id.cookie_value_reason).contains("响应格式异常"));
        assertEquals("验证失败", services.accountStatusRepository()
                .snapshot(PlatformType.XHS).statusTitle);

        // 明确失效。
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=invalid-cookie-1234567890").success);
        activity.refreshStateForTest();
        idle();
        services.validationService().setProbeForTest(PlatformType.XHS,
                (platform, cookie) -> CookieValidationService.ProbeResult
                        .invalid("小红书登录状态已失效"));
        validate.performClick();
        waitForText(activity, R.id.cookie_platform_status, "验证失效");
        assertEquals("验证失效", text(activity, R.id.cookie_value_result));
        assertEquals("登录已失效", services.accountStatusRepository()
                .snapshot(PlatformType.XHS).accountName);
    }

    @Test
    public void cookieCenterClearRequiresConfirmAndOnlyClearsCurrentPlatform() {
        AccountServices services = AccountServices.get(context);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.DOUYIN,
                "sessionid=douyin-keep-1234567890").success);
        assertTrue(services.cookieRepository().saveCookie(PlatformType.XHS,
                "web_session=xhs-keep-1234567890").success);
        CookieCenterActivity activity = openCookieCenter(PlatformType.DOUYIN);

        activity.findViewById(R.id.cookie_btn_clear).performClick();
        idle();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("清除必须二次确认", confirm);
        String message = dialogMessage(confirm);
        assertTrue(message.contains("抖音"));
        assertTrue(message.contains("不影响另一平台"));
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertTrue(services.cookieRepository().snapshot(PlatformType.DOUYIN).configured);

        activity.findViewById(R.id.cookie_btn_clear).performClick();
        idle();
        AlertDialog confirm2 = (AlertDialog) ShadowDialog.getLatestDialog();
        confirm2.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitForText(activity, R.id.cookie_platform_status, "未配置");
        assertEquals(View.GONE, activity.findViewById(R.id.cookie_busy_row).getVisibility());
        assertEquals("", Prefs.getCookie(activity));
        assertTrue("清除抖音不得影响小红书", services.cookieRepository()
                .snapshot(PlatformType.XHS).configured);
        assertEquals("已清除抖音 Cookie", ShadowToast.getTextOfLatestToast());
    }

    // ---------- 小红书登录页 ----------

    @Test
    public void xhsLoginWebClearsOnlyXhsCookiesBeforeLoadingLoginPage() throws Exception {
        CookieManager manager = CookieManager.getInstance();
        manager.setCookie("https://www.xiaohongshu.com/", "web_session=old-xhs-session");
        manager.setCookie("https://www.xiaohongshu.com/", "a1=old-xhs-a1");
        manager.setCookie("https://www.douyin.com/", "sessionid=douyin-keep-session");
        manager.flush();

        ActivityController<XhsLoginWebActivity> controller =
                Robolectric.buildActivity(XhsLoginWebActivity.class).setup();
        XhsLoginWebActivity activity = controller.get();
        WebView web = activity.findViewById(R.id.web_view);
        assertNotNull(web);
        long deadline = System.currentTimeMillis() + 2500;
        while (Shadows.shadowOf(web).getLastLoadedUrl() == null
                && System.currentTimeMillis() < deadline) {
            idle();
            Thread.sleep(25);
        }
        String loaded = Shadows.shadowOf(web).getLastLoadedUrl();
        assertNotNull("必须等待小红书 Cookie 清理完成后再加载登录页", loaded);
        assertEquals("https://www.xiaohongshu.com/login", loaded);

        String xhsAfter = manager.getCookie("https://www.xiaohongshu.com/");
        assertTrue("小红书登录前应清除旧 web_session，实际: " + xhsAfter,
                xhsAfter == null || !xhsAfter.contains("web_session=old-xhs-session"));
        String douyinAfter = manager.getCookie("https://www.douyin.com/");
        assertNotNull("小红书登录页不得清除抖音 Cookie", douyinAfter);
        assertTrue(douyinAfter.contains("sessionid=douyin-keep-session"));

        WebSettings settings = web.getSettings();
        assertTrue(settings.getJavaScriptEnabled());
        assertEquals("小红书登录页应使用统一桌面 UA",
                UnifiedUserAgent.VALUE, settings.getUserAgentString());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.qr_loading).getVisibility());
        controller.close();
    }

    @Test
    public void xhsLoginReusesOriginalNativeQrAndWebModeUi() {
        ActivityController<XhsLoginWebActivity> controller =
                Robolectric.buildActivity(XhsLoginWebActivity.class).setup();
        XhsLoginWebActivity activity = controller.get();
        waitForText(activity, R.id.tv_qr_status, "正在获取二维码…");
        assertEquals("取消", text(activity, R.id.btn_cancel));
        assertEquals("帮助", text(activity, R.id.btn_help));
        assertEquals("刷新二维码", text(activity, R.id.btn_refresh_qr));
        assertEquals("正在获取二维码…", text(activity, R.id.tv_qr_status));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.native_root).getVisibility());
        assertNotNull(activity.findViewById(R.id.iv_qr));
        assertNotNull(activity.findViewById(R.id.qr_expired));
        assertNotNull(activity.findViewById(R.id.qr_scanned));
        assertNotNull(activity.findViewById(R.id.row_cookie_login));
        assertTrue("二维码页面应复用原始 DOM 二维码提取规则",
                XhsLoginWebActivity.qrSnapshotScript().contains("img.qrcode-img"));

        // 「网页登录」进入原始 WebView 容器，「‹ 扫码登录」返回原生二维码页。
        activity.findViewById(R.id.row_web_login).performClick();
        idle();
        assertEquals(View.GONE, activity.findViewById(R.id.native_root).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.web_root).getVisibility());
        activity.findViewById(R.id.btn_web_back).performClick();
        idle();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.native_root).getVisibility());
        controller.close();
    }

    @Test
    public void xhsGuestWebSessionCookieIsNotTreatedAsLoggedIn() throws Exception {
        // 小红书会给访客写入 web_session，必须等待页面 loggedIn=true 才能自动保存退出。
        assertTrue(XhsLoginWebActivity.isLoggedInProbeValue("true"));
        assertTrue(XhsLoginWebActivity.isLoggedInProbeValue("\"true\""));
        assertFalse(XhsLoginWebActivity.isLoggedInProbeValue("false"));
        assertFalse(XhsLoginWebActivity.isLoggedInProbeValue("\"false\""));
        assertFalse(XhsLoginWebActivity.isLoggedInProbeValue(null));
        assertFalse(XhsLoginWebActivity.isLoggedInProbeValue("1"));
        String script = XhsLoginWebActivity.loginStateScript();
        assertTrue(script.contains("__INITIAL_STATE__"));
        assertTrue(script.contains("loggedIn===true"));

        ActivityController<XhsLoginWebActivity> controller =
                Robolectric.buildActivity(XhsLoginWebActivity.class).setup();
        XhsLoginWebActivity activity = controller.get();
        WebView web = activity.findViewById(R.id.web_view);
        long deadline = System.currentTimeMillis() + 2500;
        while (Shadows.shadowOf(web).getLastLoadedUrl() == null
                && System.currentTimeMillis() < deadline) {
            idle();
            Thread.sleep(25);
        }
        assertNotNull(Shadows.shadowOf(web).getLastLoadedUrl());
        // 模拟首页给访客下发的 web_session（尚未真正登录）。
        CookieManager manager = CookieManager.getInstance();
        manager.setCookie("https://www.xiaohongshu.com/", "web_session=guest-session-123456");
        manager.flush();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
        idle();
        assertFalse("访客 web_session 不能自动保存为登录成功",
                AccountServices.get(activity).cookieRepository()
                        .snapshot(PlatformType.XHS).configured);
        assertFalse("不能在未登录时关闭登录页", activity.isFinishing());
        controller.close();
    }

    @Test
    public void xhsLoginManualImportValidatesMasksConfirmsAndSaves() {
        CookieManager manager = CookieManager.getInstance();
        manager.setCookie("https://www.douyin.com/", "sessionid=douyin-manual-keep");
        manager.flush();
        assertTrue(AccountServices.get(context).cookieRepository().saveCookie(
                PlatformType.DOUYIN, "sessionid=douyin-manual-keep").success);
        ActivityController<XhsLoginWebActivity> controller =
                Robolectric.buildActivity(XhsLoginWebActivity.class).setup();
        XhsLoginWebActivity activity = controller.get();
        idle();

        activity.showManualDialog();
        idle();
        AlertDialog dialog = activity.getManualDialog();
        assertNotNull("应弹出手动粘贴对话框", dialog);
        assertTrue(dialog.isShowing());
        EditText input = dialog.findViewById(R.id.cookie_import_input);
        assertNotNull(input);
        input.setText("a1=missing-session");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.cookie_import_error).getVisibility());
        assertTrue(((TextView) dialog.findViewById(R.id.cookie_import_error))
                .getText().toString().contains("web_session"));
        assertTrue(dialog.isShowing());

        input.setText("Cookie: web_session=xhs-manual-session-123456; a1=xhs-manual-a1");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("保存前必须展示脱敏确认框", confirm);
        String confirmText = dialogMessage(confirm);
        assertTrue(confirmText.contains("****"));
        assertFalse(confirmText.contains("xhs-manual-session-123456"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        CookieSnapshot xhs = AccountServices.get(activity).cookieRepository()
                .snapshot(PlatformType.XHS);
        assertTrue(xhs.configured);
        assertEquals(CookieStatus.UNVERIFIED, xhs.status);
        assertTrue("应保存规范化后的 web_session",
                AccountServices.get(activity).cookieRepository()
                        .getCookieForValidation(PlatformType.XHS).startsWith("web_session="));
        assertEquals("抖音 Cookie 不得受影响",
                "sessionid=douyin-manual-keep", Prefs.getCookie(activity));
        assertTrue("保存成功后应关闭登录页", activity.isFinishing());
        assertEquals("小红书 Cookie 已保存", ShadowToast.getTextOfLatestToast());
    }

    // ---------- 设置页入口 ----------

    @Test
    public void settingsRowsOpenNewLoginAndCookieCenters() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        activity.findViewById(R.id.nav_settings).performClick();
        idle();
        SettingsFragment settings = (SettingsFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("settings");
        assertNotNull(settings);

        activity.findViewById(R.id.settings_row_login_center).performClick();
        Intent loginIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(loginIntent);
        assertEquals(LoginCenterActivity.class.getName(),
                loginIntent.getComponent().getClassName());

        activity.findViewById(R.id.settings_row_cookie_xhs).performClick();
        Intent xhsIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(xhsIntent);
        assertEquals(CookieCenterActivity.class.getName(),
                xhsIntent.getComponent().getClassName());
        assertEquals(PlatformType.XHS.id,
                xhsIntent.getStringExtra(CookieCenterActivity.EXTRA_PLATFORM));

        activity.findViewById(R.id.settings_row_cookie_center).performClick();
        Intent centerIntent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(centerIntent);
        assertEquals(CookieCenterActivity.class.getName(),
                centerIntent.getComponent().getClassName());
    }

    // ---------- 架构约束 ----------

    @Test
    public void newUiClassesDoNotAccessCookieStorageOrNetworkDirectly() throws Exception {
        File root = new File(System.getProperty("user.dir"));
        if (!new File(root, "src/main/java").exists()) {
            root = new File(root, "app");
        }
        File uiDir = new File(root, "src/main/java/com/douyinparse/app/ui");
        assertTrue("应能定位 UI 源码目录: " + uiDir.getAbsolutePath(), uiDir.isDirectory());
        String[] forbidden = {
                "import android.content.SharedPreferences",
                "import android.webkit.CookieManager",
                "import okhttp3.",
                "getSharedPreferences(",
                "CookieManager.getInstance",
                "new OkHttpClient",
                "new XhsNetworkClient",
                "Prefs.getCookie(",
                "Prefs.setCookie(",
                "Prefs.clearProfile("
        };
        for (String name : new String[]{
                "LoginCenterActivity.java", "CookieCenterActivity.java",
                "XhsLoginWebActivity.java", "LoginWebActivity.java",
                "PlatformAccountCardView.java", "StatusPillView.java"}) {
            File file = new File(uiDir, name);
            assertTrue("缺少源文件: " + file.getAbsolutePath(), file.isFile());
            String source = new String(Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8);
            for (String token : forbidden) {
                assertFalse(name + " 不应直接使用 " + token, source.contains(token));
            }
        }
        // 静态检查通过后，再确认 UI 字段类型不包含存储/网络实现。
        for (Class<?> cls : new Class<?>[]{LoginCenterActivity.class,
                CookieCenterActivity.class, XhsLoginWebActivity.class,
                PlatformAccountCardView.class}) {
            for (java.lang.reflect.Field field : cls.getDeclaredFields()) {
                String type = field.getType().getName();
                assertFalse(cls.getSimpleName() + " 不应持有 SharedPreferences",
                        type.contains("SharedPreferences"));
                assertFalse(cls.getSimpleName() + " 不应持有 CookieManager",
                        type.contains("CookieManager"));
                assertFalse(cls.getSimpleName() + " 不应持有 OkHttpClient",
                        type.contains("OkHttpClient"));
                assertFalse(cls.getSimpleName() + " 不应持有 XhsNetworkClient",
                        type.contains("XhsNetworkClient"));
            }
        }
    }

    // ---------- 辅助 ----------

    private static CookieCenterActivity openCookieCenter(PlatformType platform) {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), CookieCenterActivity.class);
        intent.putExtra(CookieCenterActivity.EXTRA_PLATFORM, platform.id);
        CookieCenterActivity activity = Robolectric.buildActivity(CookieCenterActivity.class, intent)
                .setup().get();
        idle();
        return activity;
    }

    private static String text(android.app.Activity activity, int id) {
        TextView view = activity.findViewById(id);
        assertNotNull("找不到视图: " + activity.getResources().getResourceEntryName(id), view);
        return view.getText().toString();
    }

    private static String text(PlatformAccountCardView card, int id) {
        TextView view = card.findViewById(id);
        assertNotNull("找不到卡片视图: " + card.getResources().getResourceEntryName(id), view);
        return view.getText().toString();
    }

    private static String dialogMessage(AlertDialog dialog) {
        TextView message = dialog.findViewById(android.R.id.message);
        return message == null ? "" : message.getText().toString();
    }

    private static void waitForText(android.app.Activity activity, int viewId, String expected) {
        for (int i = 0; i < 120; i++) {
            idle();
            TextView view = activity.findViewById(viewId);
            if (view != null && expected.contentEquals(view.getText())) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        TextView view = activity.findViewById(viewId);
        assertEquals("状态未按预期更新", expected,
                view == null ? "" : view.getText().toString());
    }

    private static void waitForText(PlatformAccountCardView card, int viewId, String expected) {
        for (int i = 0; i < 120; i++) {
            idle();
            TextView view = card.findViewById(viewId);
            if (view != null && expected.contentEquals(view.getText())) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        TextView view = card.findViewById(viewId);
        assertEquals("卡片状态未按预期更新", expected,
                view == null ? "" : view.getText().toString());
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}
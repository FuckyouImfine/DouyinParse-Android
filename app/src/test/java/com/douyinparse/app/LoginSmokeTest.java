package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.ui.LoginWebActivity;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.button.MaterialButtonToggleGroup;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowWebView;

/**
 * 登录页冒烟：扫码入口、短信入口、超长 Cookie 弹窗、Cookie 抓取与保存。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LoginSmokeTest {

    @Test
    public void loginPageLoadsQrModeByDefault() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idleFor(2);

        assertTrue("默认应为扫码登录", Prefs.isDesktopUa(activity));
        MaterialButtonToggleGroup group = activity.findViewById(R.id.ua_group);
        assertEquals("默认选中扫码登录", R.id.btn_ua_desktop, group.getCheckedButtonId());

        WebView web = activity.findViewById(R.id.login_web);
        assertEquals("扫码模式应显示原生二维码面板", View.VISIBLE,
                activity.findViewById(R.id.qr_panel).getVisibility());
        assertEquals("网页应保持正常渲染，由不透明面板盖住", 1f, web.getAlpha(), 0.01f);
        assertNotNull("二维码面板必须有背景，不能透出网页",
                activity.findViewById(R.id.qr_panel).getBackground());
        WebSettings settings = web.getSettings();
        String ua = settings.getUserAgentString();
        assertEquals("扫码页应使用统一桌面 UA", UnifiedUserAgent.VALUE, ua);
        assertTrue("统一 UA 应为 Windows Chrome 159", ua.contains("Windows NT")
                && ua.contains("Chrome/159.0.0.0"));
        assertFalse("UA 不应带 WebView 标记", ua.contains("; wv"));

        String url = Shadows.shadowOf(web).getLastLoadedUrl();
        assertNotNull("应加载登录页", url);
        assertTrue("默认应进入抖音 Passport 扫码页，实际：" + url, url.contains("get_qrcode"));
        assertTrue("应接受 Cookie", CookieManager.getInstance().acceptCookie());
    }

    @Test
    public void smsModeLoadsMobileDouyinPage() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idleFor(2);

        MaterialButtonToggleGroup group = activity.findViewById(R.id.ua_group);
        group.check(R.id.btn_ua_mobile);
        idleFor(2);

        assertFalse("切到短信登录后偏好应更新", Prefs.isDesktopUa(activity));
        WebView web = activity.findViewById(R.id.login_web);
        String ua = web.getSettings().getUserAgentString();
        assertTrue("短信登录应使用手机版 UA，实际：" + ua, ua.contains("Mobile"));
        assertTrue("短信登录移动 UA 的 Chrome 主版本应与统一 UA 一致，实际：" + ua,
                ua.contains("Chrome/159.0.0.0"));
        assertEquals("短信模式不应显示二维码面板", View.GONE,
                activity.findViewById(R.id.qr_panel).getVisibility());
        assertEquals("短信模式应显示网页", 1f, web.getAlpha(), 0.01f);

        String url = Shadows.shadowOf(web).getLastLoadedUrl();
        assertNotNull(url);
        assertTrue("短信登录应直接进入验证码登录页，实际：" + url, url.contains("login_page"));
        assertTrue("短信登录仍应停留在抖音域内，实际：" + url, url.contains("www.douyin.com"));
        assertFalse("短信登录不应继续停在扫码页", url.contains("get_qrcode"));

        String status = ((android.widget.TextView) activity.findViewById(R.id.login_status))
                .getText().toString();
        assertTrue("短信模式状态应提示输入手机号，实际：" + status, status.contains("短信登录"));
    }

    @Test
    public void manualCookieInputIsBoundedAndScrollable() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();

        StringBuilder huge = new StringBuilder("sessionid=manual-test; ttwid=1%7C");
        for (int i = 0; i < 400; i++) {
            huge.append("abcdefghij");
        }
        EditText input = activity.buildManualCookieInput(huge.toString());

        assertEquals("超长 Cookie 应完整保留", huge.toString(), input.getText().toString());
        assertEquals("打开时应停在 Cookie 开头，先看到 sessionid", 0, input.getSelectionStart());
        assertTrue("输入框应限制最多 5 行，避免撑爆对话框", input.getMaxLines() <= 5);
        assertTrue("输入框应保留至少 3 行可读区域", input.getMinLines() >= 3);
        assertTrue("输入框应可内部滚动", input.isVerticalScrollBarEnabled());
        assertTrue("输入框应支持多行",
                (input.getInputType() & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0);

        int width = Math.round(350 * activity.getResources().getDisplayMetrics().density);
        input.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int maxHeight = Math.round(150 * activity.getResources().getDisplayMetrics().density);
        assertTrue("长文本不应把输入框撑高到 " + input.getMeasuredHeight() + "px",
                input.getMeasuredHeight() <= maxHeight);
    }

    @Test
    public void manualCookieDialogResizesForKeyboardAndSaves() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();

        activity.showManualDialog();
        idle();

        AlertDialog dialog = activity.getManualDialog();
        assertNotNull("应弹出手动粘贴对话框", dialog);
        assertTrue("对话框应已显示", dialog.isShowing());
        assertNotNull("对话框窗口不应为空", dialog.getWindow());
        int mode = dialog.getWindow().getAttributes().softInputMode
                & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST;
        assertEquals("键盘弹出时应压缩对话框而不是顶出按钮",
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, mode);

        EditText input = dialog.findViewById(R.id.manual_cookie_input);
        assertNotNull("对话框内应有 Cookie 输入框", input);
        input.setText("sessionid=manual-123; ttwid=1%7Cabc");

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        // Phase 2 UI：格式校验通过后先弹出脱敏确认框，确认后才保存。
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("应弹出保存确认框", confirm);
        assertTrue(confirm.isShowing());
        assertTrue("确认框应提示脱敏摘要，而不是展示完整 Cookie",
                String.valueOf(((TextView) confirm.findViewById(android.R.id.message)).getText())
                        .contains("****"));
        assertFalse("确认框不能出现完整 Cookie",
                String.valueOf(((TextView) confirm.findViewById(android.R.id.message)).getText())
                        .contains("manual-123"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        String saved = Prefs.getCookie(activity);
        assertTrue("确认保存后应写入 Cookie，实际：" + saved, saved.contains("sessionid=manual-123"));
        assertTrue("保存后应关闭页面", activity.isFinishing());
    }

    @Test
    public void detectsSessionCookieAndSavesIt() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();

        CookieManager manager = CookieManager.getInstance();
        // Robolectric 的 CookieManager 影子实现只接受单个键值对，真实设备上一次可写多个
        manager.setCookie("https://www.douyin.com/", "ttwid=1%7Cabc");
        manager.setCookie("https://www.douyin.com/", "sessionid=deadbeef");
        manager.setCookie("https://www.douyin.com/", "odin_tt=xyz");
        manager.flush();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));

        String saved = Prefs.getCookie(activity);
        assertNotNull(saved);
        assertTrue("应保存 sessionid，实际：" + saved, saved.contains("sessionid=deadbeef"));
        assertTrue("应合并 ttwid", saved.contains("ttwid="));
        assertEquals("App.api 也应拿到 Cookie", saved, App.api().getCookie());
        assertTrue("保存后应关闭页面", activity.isFinishing());
    }

    @Test
    public void loginPageStartsWithFreshWebSession() {
        CookieManager manager = CookieManager.getInstance();
        manager.setCookie("https://www.douyin.com/", "sessionid=previous-account");
        manager.flush();

        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        idle();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1));

        String cookie = manager.getCookie("https://www.douyin.com/");
        assertTrue("登录页不应沿用旧账号 Cookie，实际：" + cookie,
                cookie == null || !cookie.contains("sessionid=previous-account"));
        controller.close();
    }

    @Test
    public void qrDataUrlJsonIsDecoded() {
        assertEquals("data:image/jpeg;base64,abc123",
                LoginWebActivity.jsString("\"data:image/jpeg;base64,abc123\""));
        assertNull("空结果不应被当成二维码", LoginWebActivity.jsString("\"\""));
        assertNull(LoginWebActivity.jsString("null"));
        assertNull(LoginWebActivity.jsString("not-json"));
    }

    @Test
    public void qrReadScriptFindsCurrentHashedQrImage() {
        String js = LoginWebActivity.qrReadScript();
        assertNotNull("应有二维码提取脚本", js);
        assertTrue("应接受 data:image 二维码", js.contains("data:image"));
        assertTrue("应扫描大尺寸正方形图片，不能依赖随机 class",
                js.contains("naturalWidth>=200") && js.contains("Math.abs"));
        assertTrue("应保留旧版选择器兜底",
                js.contains("web-login-scan-code__content__qrcode-wrapper__qrcode"));
    }

    @Test
    public void qrDefaultMigrationOnlyRunsOnce() {
        ActivityController<LoginWebActivity> controller =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity activity = controller.get();
        idle();

        Prefs.setDesktopUa(activity, false);
        Prefs.applyQrDefaultOnce(activity);
        assertFalse("迁移只执行一次，之后应尊重用户选择", Prefs.isDesktopUa(activity));

        activity.getSharedPreferences("douyin_prefs", 0).edit()
                .putBoolean("qr_default_applied", false).apply();
        Prefs.applyQrDefaultOnce(activity);
        assertTrue("首次升级应默认扫码登录", Prefs.isDesktopUa(activity));
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void idleFor(int seconds) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(seconds));
    }
}
package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.os.Looper;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.DouyinParser;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.ui.CookieCenterActivity;
import com.douyinparse.app.ui.LiquidGlassBottomNav;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.ui.SettingsFragment;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Method;

/**
 * 在 JVM 上（Robolectric）真实启动 MainActivity，验证布局加载、三页切换、解析结果渲染、
 * 清晰度 chips、图集多选与 Cookie 保存逻辑。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class UiSmokeTest {

    @Test
    public void mainActivityStartsAndSwitchesTabs() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        idle();

        LiquidGlassBottomNav nav = activity.findViewById(R.id.bottom_nav);
        assertNotNull("底部导航应存在", nav);
        assertEquals("初始选中解析页", 0, nav.getSelectedIndex());
        assertNotNull("导航应有解析入口", activity.findViewById(R.id.nav_parse));
        assertNotNull("导航应有历史入口", activity.findViewById(R.id.nav_history));
        assertNotNull("导航应有设置入口", activity.findViewById(R.id.nav_settings));
        assertNotNull("解析页应已加载", activity.findViewById(R.id.input_text));

        activity.findViewById(R.id.nav_history).performClick();
        idle();
        assertEquals("选中胶囊应移动到历史页", 1, nav.getSelectedIndex());
        assertTrue("历史导航项应为选中状态", activity.findViewById(R.id.nav_history).isSelected());
        assertNotNull("历史页应已创建", activity.getSupportFragmentManager().findFragmentByTag("history"));
        assertFalse("解析页应被隐藏",
                activity.getSupportFragmentManager().findFragmentByTag("parse").isVisible());
        assertNotNull("历史搜索框应存在", activity.findViewById(R.id.history_search));

        activity.findViewById(R.id.nav_settings).performClick();
        idle();
        assertEquals("选中胶囊应移动到设置页", 2, nav.getSelectedIndex());
        assertNotNull("设置页应已创建", activity.getSupportFragmentManager().findFragmentByTag("settings"));
        assertNotNull("Cookie 脱敏预览应存在", activity.findViewById(R.id.cookie_preview));

        activity.findViewById(R.id.nav_parse).performClick();
        idle();
        assertEquals("选中胶囊应移回解析页", 0, nav.getSelectedIndex());
        assertTrue("切回解析页应可见",
                activity.getSupportFragmentManager().findFragmentByTag("parse").isVisible());
    }

    @Test
    public void parseFragmentRendersVideoResult() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        assertNotNull(fragment);

        Aweme aweme = DouyinParser.parse(new JSONObject(videoJson()));
        bind(fragment, aweme);
        idle();

        assertEquals("视频作品不应展示图集", View.GONE, activity.findViewById(R.id.album_section).getVisibility());
        assertEquals("清晰度分段应展示", View.VISIBLE,
                activity.findViewById(R.id.quality_layout).getVisibility());
        assertEquals("作者昵称应写入界面", "测试作者",
                ((TextView) activity.findViewById(R.id.author)).getText().toString());
        assertEquals("结果卡片应可见", View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        assertTrue("统计信息应包含点赞数",
                ((TextView) activity.findViewById(R.id.stats)).getText().toString().contains("1.2"));
        assertTrue("类型徽标应包含视频",
                ((TextView) activity.findViewById(R.id.type_badge)).getText().toString().startsWith("视频"));

        MaterialButtonToggleGroup group = activity.findViewById(R.id.quality_group);
        assertEquals("清晰度应有 2 个分段", 2, group.getChildCount());
        MaterialButton first = (MaterialButton) group.getChildAt(0);
        assertTrue("第一个分段应是最高清晰度，实际：" + first.getText(), first.getText().toString().contains("1080P"));
        assertTrue("默认选中最高清晰度", first.isChecked());
        assertEquals("封面角标应显示当前清晰度", "1080P",
                ((TextView) activity.findViewById(R.id.cover_quality)).getText().toString());
    }

    @Test
    public void parseFragmentRendersAlbumResult() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");

        Aweme aweme = DouyinParser.parse(new JSONObject(albumJson()));
        bind(fragment, aweme);
        idle();

        androidx.recyclerview.widget.RecyclerView grid = activity.findViewById(R.id.album_grid);
        assertEquals("图集区域应展示", View.VISIBLE,
                activity.findViewById(R.id.album_section).getVisibility());
        assertEquals("清晰度分段应隐藏", View.GONE,
                activity.findViewById(R.id.quality_layout).getVisibility());
        assertEquals("图集应有 3 张", 3, grid.getAdapter().getItemCount());
        assertEquals("类型徽标应为图集", "图集",
                ((TextView) activity.findViewById(R.id.type_badge)).getText().toString());
        assertEquals("下载按钮文案应为保存图集", "保存全部 3 张",
                ((TextView) activity.findViewById(R.id.btn_download)).getText().toString());
    }

    @Test
    public void albumPreviewOpensAtClickedIndexAndCloses() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        bind(fragment, DouyinParser.parse(new JSONObject(albumJson())));
        idle();

        Method openPreview = ParseFragment.class.getDeclaredMethod("openImagePreview", int.class);
        openPreview.setAccessible(true);

        int[] indexes = {0, 1, 2};
        String[] expected = {"1 / 3", "2 / 3", "3 / 3"};
        androidx.fragment.app.FragmentManager childFm = fragment.getChildFragmentManager();
        for (int i = 0; i < indexes.length; i++) {
            openPreview.invoke(fragment, indexes[i]);
            idle();
            childFm.executePendingTransactions();

            androidx.fragment.app.DialogFragment preview =
                    (androidx.fragment.app.DialogFragment) childFm.findFragmentByTag("image_preview");
            assertNotNull("全屏预览 Fragment 应显示", preview);
            assertNotNull("全屏预览视图应创建", preview.getView());
            View root = preview.getView();

            assertEquals("页码应定位到点击图片", expected[i],
                    ((TextView) root.findViewById(R.id.preview_count)).getText().toString());
            assertEquals("保存按钮应可见", View.VISIBLE,
                    root.findViewById(R.id.preview_save).getVisibility());
            assertEquals("三张图应显示三个圆点", 3,
                    ((LinearLayout) root.findViewById(R.id.preview_dots)).getChildCount());

            root.findViewById(R.id.preview_close).performClick();
            idle();
            childFm.executePendingTransactions();
        }
    }

    @Test
    public void albumLongPressEntersMultiSelect() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        bind(fragment, DouyinParser.parse(new JSONObject(albumJson())));
        idle();

        Method enter = ParseFragment.class.getDeclaredMethod("enterSelection", int.class);
        enter.setAccessible(true);
        enter.invoke(fragment, 0);
        idle();

        assertEquals("进入多选后标题显示已选数量", "已选 1 张",
                ((TextView) activity.findViewById(R.id.album_title)).getText().toString());
        assertEquals("副按钮变全选", "全选",
                ((TextView) activity.findViewById(R.id.btn_copy)).getText().toString());
        assertEquals("主按钮变保存所选", "保存所选 1 张",
                ((TextView) activity.findViewById(R.id.btn_download)).getText().toString());
        assertEquals("取消按钮应显示", View.VISIBLE,
                activity.findViewById(R.id.album_cancel).getVisibility());

        activity.findViewById(R.id.album_cancel).performClick();
        idle();
        assertEquals("退出多选后恢复保存全部", "保存全部 3 张",
                ((TextView) activity.findViewById(R.id.btn_download)).getText().toString());
        assertEquals("退出后取消按钮隐藏", View.GONE,
                activity.findViewById(R.id.album_cancel).getVisibility());
    }

    @Test
    public void settingsSavesCookieWithMaskedPreviewAndRealStatus() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        AccountServices.get(activity).cookieRepository().clearCookie(PlatformType.DOUYIN);
        activity.findViewById(R.id.nav_settings).performClick();
        idle();

        SettingsFragment settings = (SettingsFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("settings");
        assertNotNull(settings);
        settings.setCookieValidatorForTest(cookie -> {
            DouyinApi.SelfProfile profile = new DouyinApi.SelfProfile();
            profile.nickname = "测试用户";
            profile.avatarUrl = "";
            return profile;
        });
        assertEquals("设置页初始应显示未配置", "未配置",
                ((TextView) activity.findViewById(R.id.cookie_status)).getText().toString());

        CookieCenterActivity center = openCookieCenter(activity, PlatformType.DOUYIN);
        String raw = "sessionid=super-secret-session-value; ttwid=1%7Cabcdefghijk";
        startImport(center, raw);
        // 保存前确认框只展示脱敏摘要，不出现完整 Cookie。
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("保存前应展示确认框", confirm);
        String confirmText = dialogText(confirm);
        assertTrue("确认框应保留字段名", confirmText.contains("sessionid="));
        assertTrue("确认框应脱敏", confirmText.contains("****"));
        assertFalse("确认框不能出现完整 Cookie", confirmText.contains(raw));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        assertEquals("原始 Cookie 仍应完整保存", raw, Prefs.getCookie(activity));
        assertEquals("保存后应显示已配置未验证", "已配置，未验证",
                ((TextView) center.findViewById(R.id.cookie_platform_status)).getText().toString());
        String preview = ((TextView) center.findViewById(R.id.cookie_value_preview))
                .getText().toString();
        assertFalse("保存后页面仍不能展示完整 Cookie", preview.contains("super-secret-session-value"));

        center.findViewById(R.id.cookie_btn_validate).performClick();
        waitForText(center, R.id.cookie_platform_status, "验证有效");
        assertEquals("检测后账号卡应展示验证后的昵称", "测试用户",
                AccountServices.get(activity).accountStatusRepository()
                        .snapshot(PlatformType.DOUYIN).accountName);
        assertEquals("验证有效后账号卡应给出可解析说明", "Cookie 验证有效，可正常解析",
                AccountServices.get(activity).accountStatusRepository()
                        .snapshot(PlatformType.DOUYIN).statusDetail);

        settings.onResume();
        idle();
        assertEquals("设置页应同步显示有效状态", "验证有效",
                ((TextView) activity.findViewById(R.id.cookie_status)).getText().toString());
        assertFalse("设置页摘要必须脱敏", ((TextView) activity.findViewById(R.id.cookie_preview))
                .getText().toString().contains("super-secret-session-value"));
    }

    private static void waitForText(android.app.Activity activity, int viewId, String expected) {
        for (int i = 0; i < 80; i++) {
            idle();
            TextView status = activity.findViewById(viewId);
            if (status != null && expected.contentEquals(status.getText())) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        TextView status = activity.findViewById(viewId);
        assertEquals("状态未按预期更新", expected,
                status == null ? "" : status.getText().toString());
    }

    @Test
    public void invalidCookieShowsInvalidInsteadOfConfigured() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        AccountServices.get(activity).cookieRepository().clearCookie(PlatformType.DOUYIN);
        activity.findViewById(R.id.nav_settings).performClick();
        idle();

        SettingsFragment settings = (SettingsFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("settings");
        assertNotNull(settings);
        settings.setCookieValidatorForTest(cookie -> null);

        CookieCenterActivity center = openCookieCenter(activity, PlatformType.DOUYIN);
        importAndConfirm(center, "sessionid=expired-cookie");
        center.findViewById(R.id.cookie_btn_validate).performClick();
        waitForText(center, R.id.cookie_platform_status, "验证失效");

        assertEquals("失效 Cookie 不应显示已登录", "登录已失效",
                AccountServices.get(activity).accountStatusRepository()
                        .snapshot(PlatformType.DOUYIN).accountName);
        settings.onResume();
        idle();
        assertEquals("设置页状态应为验证失效", "验证失效",
                ((TextView) activity.findViewById(R.id.cookie_status)).getText().toString());
        assertTrue("设置页摘要应显示登录失效",
                ((TextView) activity.findViewById(R.id.settings_login_summary))
                        .getText().toString().contains("抖音 登录失效"));
    }

    @Test
    public void settingsUsesRecentValidationCacheWhenSwitchingTabs() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        AccountServices.get(activity).cookieRepository().clearCookie(PlatformType.DOUYIN);
        activity.findViewById(R.id.nav_settings).performClick();
        idle();

        SettingsFragment settings = (SettingsFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("settings");
        assertNotNull(settings);
        final int[] calls = {0};
        settings.setCookieValidatorForTest(cookie -> {
            calls[0]++;
            DouyinApi.SelfProfile profile = new DouyinApi.SelfProfile();
            profile.nickname = "测试用户";
            return profile;
        });

        CookieCenterActivity center = openCookieCenter(activity, PlatformType.DOUYIN);
        importAndConfirm(center, "sessionid=fresh-cookie");
        center.findViewById(R.id.cookie_btn_validate).performClick();
        waitForText(center, R.id.cookie_platform_status, "验证有效");
        assertEquals("保存后手动检测应只调用一次网络", 1, calls[0]);

        settings.onHiddenChanged(true);
        settings.onHiddenChanged(false);
        settings.onResume();
        idle();

        assertEquals("切换 Tab 不应重复请求校验", 1, calls[0]);
        assertEquals("应直接展示缓存的有效状态", "验证有效",
                ((TextView) activity.findViewById(R.id.cookie_status)).getText().toString());
    }

    private static CookieCenterActivity openCookieCenter(MainActivity host, PlatformType platform) {
        Intent intent = new Intent(host, CookieCenterActivity.class);
        intent.putExtra(CookieCenterActivity.EXTRA_PLATFORM, platform.id);
        CookieCenterActivity center = Robolectric.buildActivity(CookieCenterActivity.class, intent)
                .setup().get();
        idle();
        return center;
    }

    private static void startImport(CookieCenterActivity center, String raw) {
        center.findViewById(R.id.cookie_btn_import).performClick();
        idle();
        AlertDialog importDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("应弹出手动导入对话框", importDialog);
        android.widget.EditText input = importDialog.findViewById(R.id.cookie_import_input);
        assertNotNull(input);
        input.setText(raw);
        importDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
    }

    private static void importAndConfirm(CookieCenterActivity center, String raw) {
        startImport(center, raw);
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("应弹出保存确认框", confirm);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
    }

    private static String dialogText(AlertDialog dialog) {
        StringBuilder out = new StringBuilder();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            out.append(message.getText());
        }
        android.view.View title = dialog.findViewById(androidx.appcompat.R.id.alertTitle);
        if (title instanceof TextView) {
            out.append(' ').append(((TextView) title).getText());
        }
        return out.toString();
    }

    @Test
    public void parsePageRemovesSaveHintAndPlaceholder() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        bind(fragment, DouyinParser.parse(new JSONObject(albumJson())));
        idle();

        assertEquals("布局中不应再存在 save_hint 视图", 0,
                activity.getResources().getIdentifier("save_hint", "id", activity.getPackageName()));
        View resultCard = activity.findViewById(R.id.result_card);
        assertNotNull(resultCard);
        assertFalse("结果卡片不应保留旧的保存目录描述",
                containsText(resultCard, "保存到 Pictures/猫の梦"));
        assertFalse("结果卡片不应保留 Live 图按视频保存描述",
                containsText(resultCard, "Live 图按视频保存"));
        assertFalse("结果卡片不应保留旧视频保存描述",
                containsText(resultCard, "保存到 Movies/猫の梦"));
    }

    @Test
    public void manualPasteRejectsNonDouyinWithoutChangingInputOrParsing() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ShadowToast.reset();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("share", "https://www.bilibili.com/"));

        activity.findViewById(R.id.btn_paste).performClick();
        idle();

        assertEquals("请输入抖音或小红书分享链接", ShadowToast.getTextOfLatestToast());
        TextView input = activity.findViewById(R.id.input_text);
        assertEquals("非法链接不应写入输入框", "", input.getText().toString());

        ShadowToast.reset();
        ShadowDialog.reset();
        input.setText("https://www.bilibili.com/");
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertEquals("请输入抖音或小红书分享链接", ShadowToast.getTextOfLatestToast());
        assertEquals("校验失败不应弹出登录/进入解析", 0, ShadowDialog.getShownDialogs().size());
    }

    @Test
    public void manualPasteValidShareTextUsesSameValidationAndPassesToLoginGate() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ShadowToast.reset();
        ShadowDialog.reset();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);
        String share = "复制打开抖音 https://v.douyin.com/sEr2uLcMDe0/ 看看作品";
        clipboard.setPrimaryClip(ClipData.newPlainText("share", share));
        Prefs.setCookie(activity, "");

        activity.findViewById(R.id.btn_paste).performClick();
        idle();
        TextView input = activity.findViewById(R.id.input_text);
        assertEquals("合法分享文本应写入输入框", share, input.getText().toString());

        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertEquals("合法链接应通过校验到达登录检查", 1, ShadowDialog.getShownDialogs().size());
    }

    @Test
    public void autoClipboardRejectsInvalidAndAcceptsNewValidLink() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        Prefs.setAutoClipboard(activity, true);
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);

        clipboard.setPrimaryClip(ClipData.newPlainText("share", "https://example.com/?url=douyin.com"));
        fragment.detectClipboard();
        idle();
        TextView input = activity.findViewById(R.id.input_text);
        assertEquals("非法剪贴板不应自动填入", "", input.getText().toString());
        assertEquals("非法剪贴板不应显示抖音链接提示", View.GONE,
                activity.findViewById(R.id.clipboard_hint).getVisibility());

        clipboard.setPrimaryClip(ClipData.newPlainText("share", "https://v.douyin.com/sEr2uLcMDe0/"));
        fragment.detectClipboard();
        idle();
        assertEquals("新的合法剪贴板链接应自动填入",
                "https://v.douyin.com/sEr2uLcMDe0/", input.getText().toString());
    }

    @Test
    public void parseSuccessClearsInputWithoutHidingResult() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        fragment.fillLink("https://v.douyin.com/sEr2uLcMDe0/");

        bind(fragment, DouyinParser.parse(new JSONObject(videoJson())));
        idle();

        TextView input = activity.findViewById(R.id.input_text);
        assertEquals("解析成功后输入框不应残留链接", "", input.getText().toString());
        assertEquals("解析结果卡片应保持显示", View.VISIBLE,
                activity.findViewById(R.id.result_card).getVisibility());
        assertEquals("结果内容应正常渲染", "测试作者",
                ((TextView) activity.findViewById(R.id.author)).getText().toString());
    }

    @Test
    public void parseInputIsSingleLineAndShowsLinkStart() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);

        StringBuilder link = new StringBuilder("https://v.douyin.com/");
        for (int i = 0; i < 120; i++) {
            link.append("abcdefghij");
        }
        fragment.fillLink(link.toString());
        idle();

        android.widget.EditText input = activity.findViewById(R.id.input_text);
        assertTrue("输入框应单行显示", input.isSingleLine());
        assertEquals("输入框最多一行", 1, input.getMaxLines());
        assertFalse("输入框不应启用多行输入",
                (input.getInputType() & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0);
        assertEquals("填入长链接后应显示开头", 0, input.getSelectionStart());
        assertTrue("输入框内容应完整保留", input.getText().toString().equals(link.toString()));
    }

    @Test
    public void autoClipboardFillsExtractedLinkWhenInputEmpty() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        Prefs.setAutoClipboard(activity, true);
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("share",
                "7.43 复制打开抖音，看看【猫猫摄影师】的作品 "
                        + "https://v.douyin.com/iAbC123/ 复制此链接"));

        fragment.detectClipboard();
        idle();

        android.widget.EditText input = activity.findViewById(R.id.input_text);
        assertEquals("应从分享文案提取链接并自动填入",
                "https://v.douyin.com/iAbC123/", input.getText().toString());
        assertEquals("自动填入后不展示点击填入提示", View.GONE,
                activity.findViewById(R.id.clipboard_hint).getVisibility());
    }

    @Test
    public void autoClipboardDoesNotOverwriteExistingInput() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        Prefs.setAutoClipboard(activity, true);
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        fragment.fillLink("https://v.douyin.com/existing/");

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("share",
                "新链接 https://v.douyin.com/newLink/"));

        fragment.detectClipboard();
        idle();

        android.widget.EditText input = activity.findViewById(R.id.input_text);
        assertEquals("已有内容时不应直接覆盖",
                "https://v.douyin.com/existing/", input.getText().toString());
        assertEquals("应展示替换提示", View.VISIBLE,
                activity.findViewById(R.id.clipboard_hint).getVisibility());

        activity.findViewById(R.id.clipboard_hint).performClick();
        idle();
        assertEquals("点击提示后才替换为剪贴板链接",
                "https://v.douyin.com/newLink/", input.getText().toString());
    }

    @Test
    public void autoClipboardRespectsDisabledSwitch() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        Prefs.setAutoClipboard(activity, false);
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("share",
                "https://v.douyin.com/disabled/"));

        fragment.detectClipboard();
        idle();

        android.widget.EditText input = activity.findViewById(R.id.input_text);
        assertEquals("关闭自动识别后不应填入", "", input.getText().toString());
        assertEquals("关闭后不应展示提示", View.GONE,
                activity.findViewById(R.id.clipboard_hint).getVisibility());
    }

    @Test
    public void qualityChipSwitchUpdatesCoverBadge() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");

        bind(fragment, DouyinParser.parse(new JSONObject(videoJson())));
        idle();

        MaterialButtonToggleGroup group = activity.findViewById(R.id.quality_group);
        MaterialButton second = (MaterialButton) group.getChildAt(1);
        group.check(second.getId());
        idle();
        assertEquals("切换分段后封面角标同步", "720P",
                ((TextView) activity.findViewById(R.id.cover_quality)).getText().toString());
    }

    @Test
    public void qualityChipsDedupeSameRatioAndKeepReadableLabels() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");

        Aweme aweme = DouyinParser.parse(new JSONObject(qualityHeavyJson()));
        assertEquals("同一清晰度只保留最高码率一档", 5, aweme.qualities.size());
        assertEquals("最高清晰度应排第一", "1080p", aweme.qualities.get(0).ratio);
        assertEquals("1080p 应保留最高码率", 3000000, aweme.qualities.get(0).bitRate);

        bind(fragment, aweme);
        idle();
        MaterialButtonToggleGroup group = activity.findViewById(R.id.quality_group);
        assertEquals("应展示 5 个清晰度档位", 5, group.getChildCount());
        for (int i = 0; i < group.getChildCount(); i++) {
            String text = ((MaterialButton) group.getChildAt(i)).getText().toString();
            assertTrue("清晰度文案应可读，实际：" + text, text.contains("P"));
            assertFalse("清晰度文案不应只剩省略号，实际：" + text, text.contains("…"));
        }
    }

    @Test
    public void clickingCaptionCopiesTextWithoutHashtags() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");

        bind(fragment, DouyinParser.parse(new JSONObject(captionJson())));
        idle();
        assertEquals("有正文时应显示复制提示", View.VISIBLE,
                activity.findViewById(R.id.desc_copy_hint).getVisibility());

        activity.findViewById(R.id.desc).performClick();
        idle();

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                android.content.Context.CLIPBOARD_SERVICE);
        assertNotNull(clipboard);
        assertTrue("点击文案后应写入剪贴板", clipboard.hasPrimaryClip());
        String copied = clipboard.getPrimaryClip().getItemAt(0).coerceToText(activity).toString();
        assertEquals("复制时应过滤 # 话题标签", "性格测试", copied);
        assertFalse("复制内容不应包含 #", copied.contains("#"));
    }

    // ---- 辅助 ----

    private static void bind(ParseFragment fragment, Aweme aweme) throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod("bind", Aweme.class);
        method.setAccessible(true);
        method.invoke(fragment, aweme);
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static boolean containsText(View view, String expected) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.toString().contains(expected)) {
                return true;
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), expected)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String captionJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000010\","
                + "\"desc\":\"性格测试 #人类幼崽 #萌娃日常 #宝宝有趣行为\","
                + "\"author\":{\"nickname\":\"测试作者\"},"
                + "\"video\":{"
                + "  \"duration\":16000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static String qualityHeavyJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000009\","
                + "\"desc\":\"多清晰度测试\","
                + "\"author\":{\"nickname\":\"测试作者\"},"
                + "\"video\":{"
                + "  \"duration\":16000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"bit_rate\":2500000,\"quality_type\":{\"name\":\"1080p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080-low.mp4\"]}},"
                + "    {\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"bit_rate\":1500000,\"quality_type\":{\"name\":\"720p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}},"
                + "    {\"bit_rate\":900000,\"quality_type\":{\"name\":\"540p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/540.mp4\"]}},"
                + "    {\"bit_rate\":600000,\"quality_type\":{\"name\":\"480p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/480.mp4\"]}},"
                + "    {\"bit_rate\":400000,\"quality_type\":{\"name\":\"360p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/360.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static String videoJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000001\","
                + "\"desc\":\"测试视频文案\","
                + "\"create_time\":1700000000,"
                + "\"aweme_type\":0,"
                + "\"author\":{\"nickname\":\"测试作者\",\"sec_uid\":\"MS4wLjABAAAA\"},"
                + "\"statistics\":{\"digg_count\":12345,\"comment_count\":678,\"share_count\":90},"
                + "\"video\":{"
                + "  \"duration\":15000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"gear_name\":\"normal_1080_0\",\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},"
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"gear_name\":\"normal_720_0\",\"bit_rate\":1500000,\"quality_type\":\"720p\","
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static String albumJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000003\","
                + "\"aweme_type\":68,"
                + "\"desc\":\"图集\","
                + "\"author\":{\"nickname\":\"图集作者\"},"
                + "\"images\":["
                + "  {\"url_list\":[\"https://p3.douyinpic.com/a.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/b.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/c.jpeg\"]}"
                + "]}}";
    }
}
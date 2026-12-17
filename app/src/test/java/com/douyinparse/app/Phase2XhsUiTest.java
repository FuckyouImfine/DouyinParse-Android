package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.RecyclerView;

import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.history.HistoryStore;
import com.douyinparse.app.ui.CookieCenterActivity;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.ui.SettingsFragment;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.xhs.model.XhsWorkData;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Phase 2 统一 UI 回归：小红书结果复用主工程卡片/图集多选/下载中心/历史/设置 Cookie 隔离。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase2XhsUiTest {

    @Test
    public void xhsImageNoteRendersInExistingResultUiSavesHistoryAndUsesUnifiedDownload() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(parse);
        DownloadCenter center = DownloadCenter.get(activity);
        resetCenter(center);

        UnifiedParseResult result = xhsImageResult("https://sns-img-bd.xhscdn.com/1040g2sgimg1.jpg",
                "https://sns-img-bd.xhscdn.com/1040g2sgimg2.png");
        bindXhs(parse, result);
        idle();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        assertEquals("小红书", ((TextView) activity.findViewById(R.id.author)).getText().toString());
        String desc = ((TextView) activity.findViewById(R.id.desc)).getText().toString();
        assertTrue(desc.contains("测试标题"));
        assertTrue(desc.contains("正文内容"));
        assertTrue("标签应展示", desc.contains("#旅行"));
        assertTrue(desc.contains("#摄影"));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.album_section).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.cover_frame).getVisibility());
        String albumTitle = ((TextView) activity.findViewById(R.id.album_title)).getText().toString();
        assertTrue(albumTitle.contains("2"));
        RecyclerView grid = activity.findViewById(R.id.album_grid);
        assertNotNull(grid.getAdapter());
        assertEquals("图集应复用 AlbumAdapter 展示两张原图",
                2, grid.getAdapter().getItemCount());

        // 历史记录保存平台标识且 URL 可重新解析
        List<HistoryRecord> history = HistoryStore.load(activity);
        HistoryRecord saved = null;
        for (HistoryRecord record : history) {
            if ("xhs_65a1".equals(record.awemeId)) {
                saved = record;
            }
        }
        assertNotNull("小红书解析成功后应写入统一历史", saved);
        assertEquals(PlatformType.XHS.id, saved.platform);
        assertEquals("https://www.xiaohongshu.com/explore/65a1", saved.url);
        assertEquals("测试标题", saved.title);
        assertEquals("image", saved.type);
        assertEquals(2, saved.imageCount);

        // 多图批量下载：所有任务统一命名、平台与目标目录
        activity.findViewById(R.id.btn_download).performClick();
        idle();
        DownloadCenter.State state = center.snapshot();
        assertEquals("多图批量下载应生成 2 个任务", 2, state.tasks.size());
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        Set<String> extensions = new HashSet<>();
        for (DownloadCenter.TaskState task : state.tasks) {
            assertEquals(PlatformType.XHS, task.platformType);
            assertEquals("红书解析", task.targetDirectory);
            assertEquals(DownloadCenter.Kind.IMAGE, task.mediaType);
            assertTrue("文件名必须符合 IMG_#####.<ext>: " + task.name,
                    task.name.matches("^IMG_\\d{5}\\.(jpg|png)$"));
            assertTrue(DownloadNamingPolicy.isValidFileName(task.name));
            assertTrue("并发/批量任务 taskId 必须唯一", ids.add(task.taskId));
            assertTrue("同一批任务文件名不得重复", names.add(task.name));
            extensions.add(task.name.substring(task.name.lastIndexOf('.')));
            assertEquals(DownloadCenter.Kind.IMAGE, task.kind);
        }
        assertTrue("应保留真实扩展名 .jpg", extensions.contains(".jpg"));
        assertTrue("应保留真实扩展名 .png", extensions.contains(".png"));
        waitCenterIdle(center, 8000);
        resetCenter(center);

        // 图集多选后仅下载所选图片
        Method enterSelection = ParseFragment.class.getDeclaredMethod("enterSelection", int.class);
        enterSelection.setAccessible(true);
        enterSelection.invoke(parse, 1);
        idle();
        assertEquals("已选 1 张", ((TextView) activity.findViewById(R.id.album_title))
                .getText().toString());
        activity.findViewById(R.id.btn_download).performClick();
        idle();
        DownloadCenter.State selectedState = center.snapshot();
        assertEquals("多选下载应只生成 1 个任务", 1, selectedState.tasks.size());
        assertEquals("https://sns-img-bd.xhscdn.com/1040g2sgimg2.png",
                selectedState.tasks.get(0).url);
        assertTrue(selectedState.tasks.get(0).name.matches("^IMG_\\d{5}\\.png$"));
        waitCenterIdle(center, 8000);
        resetCenter(center);
    }

    @Test
    public void xhsVideoNoteAndLivePairUseUnifiedDownload() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        DownloadCenter center = DownloadCenter.get(activity);
        resetCenter(center);

        UnifiedParseResult videoResult = xhsVideoResult();
        bindXhs(parse, videoResult);
        idle();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cover_frame).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.album_section).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.quality_layout).getVisibility());
        activity.findViewById(R.id.btn_download).performClick();
        idle();
        DownloadCenter.State state = center.snapshot();
        assertEquals(1, state.tasks.size());
        assertEquals(DownloadCenter.Kind.VIDEO, state.tasks.get(0).kind);
        assertEquals(PlatformType.XHS, state.tasks.get(0).platformType);
        assertEquals("红书解析", state.tasks.get(0).targetDirectory);
        assertTrue(state.tasks.get(0).name.matches("^IMG_\\d{5}\\.mp4$"));
        waitCenterIdle(center, 8000);
        resetCenter(center);
    }

    @Test
    public void settingsXhsCookieIsIsolatedFromDouyinCookie() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        activity.findViewById(R.id.nav_settings).performClick();
        idle();
        SettingsFragment settings = (SettingsFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("settings");
        assertNotNull(settings);

        DouyinCookieProvider douyin = new DouyinCookieProvider();
        XhsCookieProvider xhs = new XhsCookieProvider();
        AccountServices.get(activity).cookieRepository().clearCookie(PlatformType.XHS);
        douyin.saveCookie(activity, "sessionid=douyin-keep");

        Intent intent = new Intent(activity, CookieCenterActivity.class);
        intent.putExtra(CookieCenterActivity.EXTRA_PLATFORM, PlatformType.XHS.id);
        CookieCenterActivity center = Robolectric.buildActivity(
                CookieCenterActivity.class, intent).setup().get();
        idle();
        assertEquals("未配置", ((TextView) center.findViewById(R.id.cookie_platform_status))
                .getText().toString());

        center.findViewById(R.id.cookie_btn_import).performClick();
        idle();
        AlertDialog importDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(importDialog);
        android.widget.EditText input = importDialog.findViewById(R.id.cookie_import_input);
        input.setText("web_session=xhs-secret; a1=xhs-a1");
        importDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("导入保存前应弹出脱敏确认框", confirm);
        assertFalse("确认框不能展示完整 Cookie", dialogAllText(confirm).contains("xhs-secret"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        assertTrue(xhs.getCookie(activity).contains("web_session=xhs-secret"));
        assertEquals("保存小红书 Cookie 不得影响抖音登录态",
                "sessionid=douyin-keep", douyin.getCookie(activity));
        TextView status = center.findViewById(R.id.cookie_platform_status);
        assertEquals("已配置，未验证", status.getText().toString());
        TextView preview = center.findViewById(R.id.cookie_value_preview);
        assertFalse("Cookie 预览必须脱敏", preview.getText().toString().contains("xhs-secret"));

        settings.onResume();
        idle();
        assertEquals("设置页应展示小红书未验证状态", "已配置，未验证",
                ((TextView) activity.findViewById(R.id.xhs_cookie_status)).getText().toString());
        assertFalse("设置页摘要必须脱敏", ((TextView) activity.findViewById(R.id.xhs_cookie_preview))
                .getText().toString().contains("xhs-secret"));

        center.findViewById(R.id.cookie_btn_clear).performClick();
        idle();
        AlertDialog clearConfirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("清除前必须二次确认", clearConfirm);
        clearConfirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitForText(center, R.id.cookie_platform_status, "未配置");
        assertEquals("", xhs.getCookie(activity));
        assertEquals("清除小红书 Cookie 不得误伤抖音登录态",
                "sessionid=douyin-keep", douyin.getCookie(activity));

        // 测试结束清理本地存储，避免影响其他测试
        douyin.clearCookie(activity);
        xhs.clearCookie(activity);
        AccountServices.get(activity).cookieRepository().clearCookie(PlatformType.DOUYIN);
        HistoryStore.clear(activity);
    }

    private static void waitForText(android.app.Activity activity, int viewId, String expected) {
        for (int i = 0; i < 80; i++) {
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
        assertEquals(expected, view == null ? "" : view.getText().toString());
    }

    private static String dialogAllText(AlertDialog dialog) {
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

    private static UnifiedParseResult xhsImageResult(String... imageUrls) {
        XhsWorkData data = new XhsWorkData();
        data.workId = "65a1";
        data.sourceUrl = "https://www.xiaohongshu.com/explore/65a1";
        data.title = "测试标题";
        data.description = "正文内容";
        data.authorId = "u1";
        data.authorName = "小红书";
        data.authorAvatar = "";
        data.coverUrl = imageUrls[0];
        data.mediaType = "image";
        data.likedCount = 12000;
        data.collectedCount = 345;
        data.commentCount = 12;
        data.tags.add("旅行");
        data.tags.add("摄影");
        for (int i = 0; i < imageUrls.length; i++) {
            UnifiedMediaItem item = new UnifiedMediaItem();
            item.url = imageUrls[i];
            item.originalUrl = imageUrls[i];
            item.thumbnailUrl = imageUrls[i];
            item.coverUrl = imageUrls[i];
            item.title = data.title;
            item.mediaType = "image";
            item.extension = DownloadNamingPolicy.resolveExtension(imageUrls[i], ".jpg");
            item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
            item.index = i;
            data.mediaResources.add(item);
        }
        data.detailJson = "{\"noteId\":\"65a1\"}";
        return UnifiedParseResult.fromXhs(data.sourceUrl, data.sourceUrl, data);
    }

    private static UnifiedParseResult xhsVideoResult() {
        XhsWorkData data = new XhsWorkData();
        data.workId = "v1";
        data.sourceUrl = "https://www.xiaohongshu.com/explore/v1";
        data.title = "视频标题";
        data.description = "视频正文";
        data.authorName = "视频作者";
        data.coverUrl = "https://sns-img-bd.xhscdn.com/cover";
        data.mediaType = "video";
        data.videoUrl = "https://sns-video-bd.xhscdn.com/video";
        UnifiedMediaItem video = new UnifiedMediaItem();
        video.url = data.videoUrl;
        video.originalUrl = data.videoUrl;
        video.thumbnailUrl = data.coverUrl;
        video.coverUrl = data.coverUrl;
        video.mediaType = "video";
        video.extension = ".mp4";
        video.mimeType = "video/mp4";
        video.index = 0;
        data.mediaResources.add(video);
        return UnifiedParseResult.fromXhs(data.sourceUrl, data.sourceUrl, data);
    }

    private static void bindXhs(ParseFragment fragment, UnifiedParseResult result) throws Exception {
        Method bind = ParseFragment.class.getDeclaredMethod(
                "bindXhs", UnifiedParseResult.class);
        bind.setAccessible(true);
        bind.invoke(fragment, result);
    }

    private static void resetCenter(DownloadCenter center) throws Exception {
        Field stateField = DownloadCenter.class.getDeclaredField("state");
        stateField.setAccessible(true);
        stateField.set(center, new DownloadCenter.State());
    }

    private static void waitCenterIdle(DownloadCenter center, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (center.isRunning() && System.currentTimeMillis() < deadline) {
            idle();
            Thread.sleep(20);
        }
        idle();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}
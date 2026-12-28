package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.account.CookieStatus;
import com.douyinparse.app.core.cookie.KuaishouCookieProvider;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.history.HistoryStore;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.ui.CookieCenterActivity;
import com.douyinparse.app.ui.LoginCenterActivity;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.ui.PlatformAccountCardView;
import com.douyinparse.app.util.Fmt;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.button.MaterialButtonToggleGroup;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 快手接入回归：直接复用主工程结果卡片、图集多选、复制、历史与账号/Cookie 页面，
 * 不新增快手专属页面或重复下载流程。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase3KuaishouUiTest {

    private static final String VIDEO_WORK_ID = "123456789012345678";
    private static final String GALLERY_WORK_ID = "3xbrvyvx9tc925y";
    private static final String IMAGE_WORK_ID = "3xxkqegxgaex5aw";

    @Before
    public void setUp() {
        AccountServices.resetForTest();
    }

    @Test
    public void kuaishouVideoRendersInExistingResultCardAndSavesUnifiedHistory() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(parse);
        HistoryStore.clear(activity);

        bindKuaishou(parse, kuaishouVideoResult());
        idle();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        assertEquals("快手作者", text(activity, R.id.author));
        assertEquals("快手平台",
                String.valueOf(activity.findViewById(R.id.type_pill).getContentDescription()));
        assertEquals(Fmt.date(1700000000L) + " · 快手", text(activity, R.id.publish_time));
        assertTrue(text(activity, R.id.desc).contains("合成视频文案"));
        assertEquals("赞 7   ·   评论 3   ·   分享 2", text(activity, R.id.stats));
        assertEquals("视频 · 0:07", text(activity, R.id.type_badge));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cover_frame).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.album_section).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.quality_layout).getVisibility());
        assertEquals("下载视频", text(activity, R.id.btn_download));

        HistoryRecord saved = findHistory(activity, "ks_" + VIDEO_WORK_ID);
        assertNotNull("快手视频解析成功后应写入统一历史", saved);
        assertEquals(PlatformType.KUAISHOU.id, saved.platform);
        assertEquals("video", saved.type);
        assertEquals(0, saved.imageCount);
        assertEquals("合成视频文案", saved.title);
        assertEquals("快手作者", saved.author);
        assertEquals("https://v.m.chenzhongtech.com/fw/photo/" + VIDEO_WORK_ID
                + "?photoId=" + VIDEO_WORK_ID, saved.url);

        HistoryStore.clear(activity);
    }

    @Test
    public void kuaishouGalleryReusesAlbumMultiSelectAndCopyWithoutNewAdapter() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(parse);
        HistoryStore.clear(activity);

        bindKuaishou(parse, kuaishouGalleryResult());
        idle();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.album_section).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.cover_frame).getVisibility());
        assertEquals("图集", text(activity, R.id.type_badge));
        assertEquals("图集 · 2 张", text(activity, R.id.album_title));
        assertEquals("保存全部 2 张", text(activity, R.id.btn_download));
        RecyclerView grid = activity.findViewById(R.id.album_grid);
        assertNotNull(grid.getAdapter());
        assertEquals("快手图集应复用 AlbumAdapter 展示两张原图",
                2, grid.getAdapter().getItemCount());

        HistoryRecord saved = findHistory(activity, "ks_" + GALLERY_WORK_ID);
        assertNotNull("快手图集解析成功后应写入统一历史", saved);
        assertEquals(PlatformType.KUAISHOU.id, saved.platform);
        assertEquals("image", saved.type);
        assertEquals(2, saved.imageCount);

        invokeInt(parse, "enterSelection", 1);
        idle();
        assertEquals("已选 1 张", text(activity, R.id.album_title));
        assertEquals("保存所选 1 张", text(activity, R.id.btn_download));

        invokeNoArg(parse, "selectAll");
        idle();
        assertEquals("已选 2 张", text(activity, R.id.album_title));

        invokeNoArg(parse, "exitSelection");
        idle();
        assertEquals("图集 · 2 张", text(activity, R.id.album_title));
        assertEquals("保存全部 2 张", text(activity, R.id.btn_download));

        // 「复制」复用图集首图地址。
        invokeNoArg(parse, "copyLink");
        idle();
        ClipboardManager clipboard = (ClipboardManager) activity
                .getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(clipboard.getPrimaryClip());
        assertEquals("https://p2.a.yximgs.com/atlas/1.jpg",
                clipboard.getPrimaryClip().getItemAt(0).getText().toString());

        HistoryStore.clear(activity);
    }

    @Test
    public void kuaishouSingleImageUsesImageBadgeAndOneImageTask() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(parse);
        HistoryStore.clear(activity);

        bindKuaishou(parse, kuaishouSingleImageResult());
        idle();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.cover_frame).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.album_section).getVisibility());
        assertEquals("图片", text(activity, R.id.type_badge));
        assertEquals("下载图片", text(activity, R.id.btn_download));

        HistoryRecord saved = findHistory(activity, "ks_" + IMAGE_WORK_ID);
        assertNotNull("快手单图解析成功后应写入统一历史", saved);
        assertEquals(PlatformType.KUAISHOU.id, saved.platform);
        assertEquals("image", saved.type);
        assertEquals(1, saved.imageCount);

        HistoryStore.clear(activity);
    }

    @Test
    public void kuaishouCookieCenterAndLoginCenterReuseSharedAccountUi() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AccountServices services = AccountServices.get(context);
        services.cookieRepository().clearCookie(PlatformType.DOUYIN);
        services.cookieRepository().clearCookie(PlatformType.XHS);
        services.cookieRepository().clearCookie(PlatformType.KUAISHOU);
        assertTrue(services.cookieRepository()
                .saveCookie(PlatformType.DOUYIN, "sessionid=douyin-keep-1234567890").success);

        LoginCenterActivity login = Robolectric.buildActivity(LoginCenterActivity.class)
                .setup().get();
        idle();
        PlatformAccountCardView ksCard = login.findViewById(R.id.login_center_card_kuaishou);
        assertNotNull("登录中心应复用 PlatformAccountCardView 展示快手卡片", ksCard);
        assertEquals("快手", text(ksCard, R.id.account_card_platform));
        assertEquals("未登录", text(ksCard, R.id.account_card_name));
        assertEquals("导入快手 Cookie", text(ksCard, R.id.account_card_login));
        assertEquals(View.INVISIBLE, ksCard.findViewById(R.id.account_card_logout).getVisibility());

        ksCard.findViewById(R.id.account_card_login).performClick();
        idle();
        Intent cookieIntent = Shadows.shadowOf(login).getNextStartedActivity();
        assertNotNull("快手登录入口应进入共享 Cookie 管理页", cookieIntent);
        assertEquals(CookieCenterActivity.class.getName(),
                cookieIntent.getComponent().getClassName());
        assertEquals(PlatformType.KUAISHOU.id,
                cookieIntent.getStringExtra(CookieCenterActivity.EXTRA_PLATFORM));

        CookieCenterActivity center = Robolectric.buildActivity(
                CookieCenterActivity.class, cookieIntent).setup().get();
        idle();
        assertEquals("快手", text(center, R.id.cookie_platform_name));
        assertEquals("独立存储 · 本地校验", text(center, R.id.cookie_platform_subtitle));
        assertEquals("未配置", text(center, R.id.cookie_platform_status));
        MaterialButtonToggleGroup tabs = center.findViewById(R.id.cookie_platform_group);
        assertEquals(R.id.btn_cookie_tab_kuaishou, tabs.getCheckedButtonId());
        assertTrue(text(center, R.id.cookie_value_reason).contains("检测有效性"));
        assertEquals(View.VISIBLE, center.findViewById(R.id.cookie_value_reason).getVisibility());
        assertFalse("未配置 Cookie 时检测按钮应禁用",
                center.findViewById(R.id.cookie_btn_validate).isEnabled());

        String longToken = "ks-secret-token-0123456789abcdefghijklmnopqrstuvwxyzABCD";
        center.findViewById(R.id.cookie_btn_import).performClick();
        idle();
        AlertDialog importDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(importDialog);
        EditText input = importDialog.findViewById(R.id.cookie_import_input);
        input.setText("kuaishou.server.webday7_st=" + longToken
                + "; kuaishou.server.webday7_ph=0123456789abcdef0123456789abcdef0123"
                + "; userId=199920825; did=web_abc");
        importDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("导入保存前应弹出脱敏确认框", confirm);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        assertTrue(new KuaishouCookieProvider().getCookie(center).contains(longToken));
        assertEquals("保存快手 Cookie 不得影响抖音登录态",
                "sessionid=douyin-keep-1234567890", Prefs.getCookie(center));
        assertEquals("已配置，未验证", text(center, R.id.cookie_platform_status));
        assertFalse("Cookie 预览必须脱敏",
                text(center, R.id.cookie_value_preview).contains(longToken));
        View validate = center.findViewById(R.id.cookie_btn_validate);
        assertTrue("快手 Cookie 配置后可点击检测有效性", validate.isEnabled());
        validate.performClick();
        waitForText(center, R.id.cookie_platform_status, "本地校验通过");
        assertEquals("本地校验通过", text(center, R.id.cookie_value_result));
        assertTrue("应说明是本地校验未联网: " + text(center, R.id.cookie_value_reason),
                text(center, R.id.cookie_value_reason).contains("未联网核验"));
        assertTrue(String.valueOf(ShadowToast.getTextOfLatestToast()).contains("本地校验通过"));
        assertEquals(CookieStatus.VALID, services.cookieRepository()
                .snapshot(PlatformType.KUAISHOU).status);
        assertEquals("本地校验通过", services.accountStatusRepository()
                .snapshot(PlatformType.KUAISHOU).statusTitle);

        assertTrue(services.cookieRepository().saveCookie(PlatformType.KUAISHOU,
                "did=web_abc").success);
        center.refreshStateForTest();
        idle();
        assertEquals("已配置，未验证", text(center, R.id.cookie_platform_status));
        validate.performClick();
        waitForText(center, R.id.cookie_platform_status, "校验未通过");
        assertEquals("校验未通过", text(center, R.id.cookie_value_result));
        assertTrue("应说明缺少快手登录凭据: " + text(center, R.id.cookie_value_reason),
                text(center, R.id.cookie_value_reason).contains("缺少快手登录凭据"));
        assertEquals("校验未通过", services.accountStatusRepository()
                .snapshot(PlatformType.KUAISHOU).statusTitle);

        center.findViewById(R.id.btn_cookie_tab_douyin).performClick();
        idle();
        assertEquals("抖音", text(center, R.id.cookie_platform_name));
        center.findViewById(R.id.btn_cookie_tab_kuaishou).performClick();
        idle();
        assertEquals("快手", text(center, R.id.cookie_platform_name));

        services.cookieRepository().clearCookie(PlatformType.KUAISHOU);
        services.cookieRepository().clearCookie(PlatformType.DOUYIN);
        services.cookieRepository().clearCookie(PlatformType.XHS);
    }

    private static UnifiedParseResult kuaishouVideoResult() {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = VIDEO_WORK_ID;
        data.sourceUrl = "https://v.m.chenzhongtech.com/fw/photo/" + VIDEO_WORK_ID
                + "?photoId=" + VIDEO_WORK_ID;
        data.resolvedUrl = data.sourceUrl;
        data.canonicalUrl = "https://www.kuaishou.com/short-video/" + VIDEO_WORK_ID;
        data.authorId = "author-1";
        data.authorName = "快手作者";
        data.title = "合成视频文案";
        data.caption = "合成视频文案";
        data.coverUrl = "https://p2.a.yximgs.com/cover.jpg";
        data.mediaType = "video";
        data.publishTimestampMillis = 1700000000000L;
        data.likeCount = 7;
        data.viewCount = 99;
        data.commentCount = 3;
        data.shareCount = 2;
        data.durationMs = 7033L;
        data.parserVariant = "app-html";
        UnifiedMediaItem video = new UnifiedMediaItem();
        video.url = "https://txmov2.a.kwimgs.com/video.mp4";
        video.originalUrl = video.url;
        video.mediaType = "video";
        video.extension = ".mp4";
        video.index = 0;
        data.mediaResources.add(video);
        return UnifiedParseResult.fromKuaishou("https://v.kuaishou.com/Abcd1234",
                data.resolvedUrl, data);
    }

    private static UnifiedParseResult kuaishouGalleryResult() {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = GALLERY_WORK_ID;
        data.sourceUrl = "https://v.m.chenzhongtech.com/fw/photo/" + GALLERY_WORK_ID
                + "?photoId=" + GALLERY_WORK_ID;
        data.resolvedUrl = data.sourceUrl;
        data.canonicalUrl = data.sourceUrl;
        data.authorId = "author-2";
        data.authorName = "图集作者";
        data.title = "合成图集";
        data.caption = "合成图集 #旅行";
        data.coverUrl = "https://p2.a.yximgs.com/atlas/cover.jpg";
        data.mediaType = "gallery";
        data.publishTimestampMillis = 1700000000000L;
        data.likeCount = 12;
        data.commentCount = 4;
        data.shareCount = 1;
        data.parserVariant = "app-html";
        for (int i = 1; i <= 2; i++) {
            UnifiedMediaItem image = new UnifiedMediaItem();
            image.url = "https://p2.a.yximgs.com/atlas/" + i + ".jpg";
            image.originalUrl = image.url;
            image.mediaType = "image";
            image.extension = ".jpg";
            image.index = i - 1;
            data.mediaResources.add(image);
        }
        return UnifiedParseResult.fromKuaishou("https://v.kuaishou.com/Gallery1", data.resolvedUrl,
                data);
    }

    private static UnifiedParseResult kuaishouSingleImageResult() {
        KuaishouWorkData data = new KuaishouWorkData();
        data.workId = IMAGE_WORK_ID;
        data.sourceUrl = "https://v.m.chenzhongtech.com/fw/photo/" + IMAGE_WORK_ID
                + "?photoId=" + IMAGE_WORK_ID;
        data.resolvedUrl = data.sourceUrl;
        data.canonicalUrl = data.sourceUrl;
        data.authorId = "author-3";
        data.authorName = "单图作者";
        data.title = "合成单图";
        data.caption = "合成单图";
        data.coverUrl = "https://p23.a.yximgs.com/single.jpg";
        data.mediaType = "image";
        data.singleImage = true;
        data.publishTimestampMillis = 1700000000000L;
        data.likeCount = 257;
        data.commentCount = 27;
        data.shareCount = 12;
        data.parserVariant = "app-html";
        UnifiedMediaItem image = new UnifiedMediaItem();
        image.url = "https://p23.a.yximgs.com/single.jpg";
        image.originalUrl = image.url;
        image.mediaType = "image";
        image.extension = ".jpg";
        image.index = 0;
        data.mediaResources.add(image);
        return UnifiedParseResult.fromKuaishou("https://v.kuaishou.com/Single1", data.resolvedUrl,
                data);
    }

    private static HistoryRecord findHistory(Context context, String awemeId) {
        List<HistoryRecord> history = HistoryStore.load(context);
        for (HistoryRecord record : history) {
            if (record != null && awemeId.equals(record.awemeId)) {
                return record;
            }
        }
        return null;
    }

    private static void bindKuaishou(ParseFragment fragment, UnifiedParseResult result)
            throws Exception {
        Method bind = ParseFragment.class.getDeclaredMethod(
                "bindKuaishou", UnifiedParseResult.class);
        bind.setAccessible(true);
        bind.invoke(fragment, result);
    }

    private static void invokeInt(ParseFragment fragment, String name, int value) throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod(name, int.class);
        method.setAccessible(true);
        method.invoke(fragment, value);
    }

    private static void invokeNoArg(ParseFragment fragment, String name) throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(fragment);
    }

    private static String text(View root, int id) {
        TextView view = root.findViewById(id);
        return view == null || view.getText() == null ? "" : view.getText().toString();
    }

    private static String text(android.app.Activity activity, int id) {
        return text(activity.findViewById(id), id);
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void waitForText(android.app.Activity activity, int id, String expected)
            throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            idle();
            if (text(activity, id).contains(expected)) {
                return;
            }
            Thread.sleep(20L);
        }
        idle();
        assertEquals(expected, text(activity, id));
    }
}
package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.DouyinParser;
import com.douyinparse.app.ui.ImagePreviewDialogFragment;
import com.douyinparse.app.ui.LivePhotoView;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.util.DownloadCenter;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class PreviewSaveBehaviorTest {

    @Before
    public void setUp() {
        LivePhotoView.clearPreparedCache();
    }

    @After
    public void tearDown() {
        LivePhotoView.clearPreparedCache();
    }

    @Test
    public void previewSaveFlowKeepsDialogOpenQueuesAndPairsLive() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        assertNotNull(parse);
        DownloadCenter center = DownloadCenter.get(activity);
        restoreCenterIdle(center);

        bind(parse, DouyinParser.parse(new JSONObject(albumJson("https://v3-web.douyinvod.com/a.jpg",
                "https://v3-web.douyinvod.com/b.jpg", "https://v3-web.douyinvod.com/c.jpg"))));
        idle();
        openPreview(parse, 0);
        FragmentManager childFm = parse.getChildFragmentManager();
        childFm.executePendingTransactions();
        DialogFragment preview = (DialogFragment) childFm.findFragmentByTag("image_preview");
        assertNotNull(preview);
        assertNotNull(preview.getView());
        Dialog previewDialog = ShadowDialog.getLatestDialog();
        View root = preview.getView();
        assertEquals("普通图不应显示实况徽标", View.GONE,
                root.findViewById(R.id.preview_live_badge).getVisibility());
        assertEquals("普通图保存按钮文案", "保存这张",
                ((android.widget.TextView) root.findViewById(R.id.preview_save_text))
                        .getText().toString());

        root.findViewById(R.id.preview_save).performClick();
        idle();
        assertTrue("保存后预览页必须保持显示",
                preview.getDialog() != null && preview.getDialog().isShowing());
        assertEquals("保存后不得自动弹出下载弹层", previewDialog, ShadowDialog.getLatestDialog());
        assertEquals("保存成功应提示已加入下载任务", "已加入下载任务", ShadowToast.getTextOfLatestToast());
        DownloadCenter.State state = center.snapshot();
        assertEquals("普通图应创建一个图片任务", 1, state.tasks.size());
        assertEquals("https://v3-web.douyinvod.com/a.jpg", state.tasks.get(0).url);
        assertEquals(DownloadCenter.Kind.IMAGE, state.tasks.get(0).kind);

        root.findViewById(R.id.preview_save).performClick();
        idle();
        assertEquals("短时间重复点击不得重复提交", 1, center.snapshot().tasks.size());

        waitCenterIdle(center, 5000);
        Method updatePage = ImagePreviewDialogFragment.class.getDeclaredMethod("updatePage", int.class);
        updatePage.setAccessible(true);
        updatePage.invoke(preview, 1);
        idle();
        root.findViewById(R.id.preview_save).performClick();
        idle();
        assertEquals("切换图片后应可继续保存下一张",
                "https://v3-web.douyinvod.com/b.jpg", center.snapshot().tasks.get(0).url);
        assertTrue("连续保存时预览页仍保持显示",
                preview.getDialog() != null && preview.getDialog().isShowing());
        assertEquals("连续保存仍不得弹出下载弹层", previewDialog, ShadowDialog.getLatestDialog());
        waitCenterIdle(center, 5000);

        // 模拟下载中心忙：预览侧应排队，待上一批结束后自动转交。
        Field stateField = DownloadCenter.class.getDeclaredField("state");
        stateField.setAccessible(true);
        DownloadCenter.State busy = new DownloadCenter.State();
        busy.running = true;
        busy.tasks.add(new DownloadCenter.TaskState(new DownloadCenter.Task(
                "https://v3-web.douyinvod.com/busy.jpg", "busy", DownloadCenter.Kind.IMAGE)));
        stateField.set(center, busy);
        updatePage.invoke(preview, 2);
        idle();
        root.findViewById(R.id.preview_save).performClick();
        idle();
        assertEquals("下载中心忙时应先进入预览侧队列", "https://v3-web.douyinvod.com/busy.jpg",
                center.snapshot().tasks.get(0).url);
        Method publish = DownloadCenter.class.getDeclaredMethod("publish", DownloadCenter.State.class);
        publish.setAccessible(true);
        publish.invoke(center, new DownloadCenter.State());
        idle();
        idle();
        assertEquals("上一批结束后应自动提交排队图片", "https://v3-web.douyinvod.com/c.jpg",
                center.snapshot().tasks.get(0).url);
        assertTrue("排队提交后预览页仍保持显示",
                preview.getDialog() != null && preview.getDialog().isShowing());
        assertEquals("排队提交后仍不得弹出下载弹层", previewDialog, ShadowDialog.getLatestDialog());
        waitCenterIdle(center, 5000);

        // Live 图：图片与实况视频应作为同一批任务联合提交。
        root.findViewById(R.id.preview_close).performClick();
        idle();
        childFm.executePendingTransactions();
        bind(parse, DouyinParser.parse(new JSONObject(liveAlbumJson())));
        idle();
        openPreview(parse, 0);
        childFm.executePendingTransactions();
        preview = (DialogFragment) childFm.findFragmentByTag("image_preview");
        assertNotNull(preview);
        assertNotNull(preview.getView());
        previewDialog = ShadowDialog.getLatestDialog();
        assertEquals("Live 图应显示实况徽标", View.VISIBLE,
                preview.getView().findViewById(R.id.preview_live_badge).getVisibility());
        assertEquals("Live 图保存按钮文案", "保存图片和实况",
                ((android.widget.TextView) preview.getView().findViewById(R.id.preview_save_text))
                        .getText().toString());
        preview.getView().findViewById(R.id.preview_save).performClick();
        idle();
        state = center.snapshot();
        assertEquals("Live 图应联合提交图片与视频两个任务", 2, state.tasks.size());
        assertEquals("第一项应为 Live 封面图片",
                "https://v3-web.douyinvod.com/cover.jpg", state.tasks.get(0).url);
        assertEquals(DownloadCenter.Kind.IMAGE, state.tasks.get(0).kind);
        assertEquals("第二项应为 Live 视频",
                "https://v3-web.douyinvod.com/live.mp4", state.tasks.get(1).url);
        assertEquals(DownloadCenter.Kind.VIDEO, state.tasks.get(1).kind);
        assertTrue("Live 保存后预览页仍保持显示",
                preview.getDialog() != null && preview.getDialog().isShowing());
        assertEquals("Live 保存后不得自动弹出下载弹层", previewDialog, ShadowDialog.getLatestDialog());
        waitCenterIdle(center, 5000);
        restoreCenterIdle(center);
    }

    @Test
    public void zoomStateHidesChromeAndShowsZoomChip() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        assertNotNull(parse);
        bind(parse, DouyinParser.parse(new JSONObject(albumJson("https://v3-web.douyinvod.com/a.jpg",
                "https://v3-web.douyinvod.com/b.jpg"))));
        idle();
        openPreview(parse, 0);
        FragmentManager childFm = parse.getChildFragmentManager();
        childFm.executePendingTransactions();
        DialogFragment preview = (DialogFragment) childFm.findFragmentByTag("image_preview");
        assertNotNull(preview);
        View root = preview.getView();
        assertNotNull(root);
        View topBar = root.findViewById(R.id.preview_top_bar);
        View bottomPanel = root.findViewById(R.id.preview_bottom_panel);
        View zoomChip = root.findViewById(R.id.preview_zoom_chip);
        View zoomValue = root.findViewById(R.id.preview_zoom_value);
        assertEquals("初始状态不显示缩放胶囊", View.GONE, zoomChip.getVisibility());

        Method updatePage = ImagePreviewDialogFragment.class.getDeclaredMethod("updatePage", int.class);
        updatePage.setAccessible(true);
        updatePage.invoke(preview, 0);
        idle();
        Method onZoomChanged = ImagePreviewDialogFragment.class.getDeclaredMethod(
                "onZoomChanged", int.class, float.class);
        onZoomChanged.setAccessible(true);
        onZoomChanged.invoke(preview, 0, 2.0f);
        assertEquals("放大后显示缩放胶囊", View.VISIBLE, zoomChip.getVisibility());
        assertEquals("放大倍率文案", "2.0×",
                ((android.widget.TextView) zoomValue).getText().toString());

        onZoomChanged.invoke(preview, 0, 1.0f);
        assertEquals("复原后隐藏缩放胶囊", View.GONE, zoomChip.getVisibility());
        assertEquals("初始顶部栏仍在布局中", View.VISIBLE, topBar.getVisibility());
        assertEquals("初始底部保存栏仍在布局中", View.VISIBLE, bottomPanel.getVisibility());
    }

    @Test
    public void livePreviewShowsPlaybackHintAndTogglesPauseState() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        assertNotNull(parse);
        bind(parse, DouyinParser.parse(new JSONObject(liveAlbumJson())));
        idle();
        openPreview(parse, 0);
        FragmentManager childFm = parse.getChildFragmentManager();
        childFm.executePendingTransactions();
        DialogFragment preview = (DialogFragment) childFm.findFragmentByTag("image_preview");
        assertNotNull(preview);
        View root = preview.getView();
        assertNotNull(root);

        Field pageLoadedField = ImagePreviewDialogFragment.class.getDeclaredField("pageLoaded");
        pageLoadedField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Integer, Boolean> loaded = (Map<Integer, Boolean>) pageLoadedField.get(preview);
        loaded.put(0, true);
        Method updatePage = ImagePreviewDialogFragment.class.getDeclaredMethod("updatePage", int.class);
        updatePage.setAccessible(true);
        updatePage.invoke(preview, 0);
        idle();

        Field liveUrlField = ImagePreviewDialogFragment.class.getDeclaredField("currentLiveVideoUrl");
        liveUrlField.setAccessible(true);
        assertEquals("Live 预览应关联实况视频地址",
                "https://v3-web.douyinvod.com/live.mp4", liveUrlField.get(preview));

        TextView hint = root.findViewById(R.id.preview_gesture_hint);
        assertEquals("预览加载完成显示实况提示", View.VISIBLE, hint.getVisibility());
        assertEquals("实况初始提示", "实况加载中…", hint.getText().toString());

        Method onLiveState = ImagePreviewDialogFragment.class.getDeclaredMethod(
                "onLiveStateChanged", int.class, int.class);
        onLiveState.setAccessible(true);
        onLiveState.invoke(preview, 0, LivePhotoView.STATE_PLAYING);
        assertEquals("实况播放中提示", "实况播放中 · 轻点画面暂停", hint.getText().toString());

        Method toggle = ImagePreviewDialogFragment.class.getDeclaredMethod("toggleLivePlayback");
        toggle.setAccessible(true);
        toggle.invoke(preview);
        idle();
        Field userPausedField = ImagePreviewDialogFragment.class.getDeclaredField("liveUserPaused");
        userPausedField.setAccessible(true);
        assertEquals("轻点后进入用户暂停状态", true, userPausedField.get(preview));
        assertEquals("实况暂停提示", "实况已暂停 · 轻点画面播放", hint.getText().toString());

        toggle.invoke(preview);
        idle();
        assertEquals("再次轻点恢复播放意图", false, userPausedField.get(preview));
        assertEquals("恢复后显示加载/播放提示", true,
                hint.getText().toString().startsWith("实况加载中") || hint.getText().toString().startsWith("实况播放中"));

        Method onZoomChanged = ImagePreviewDialogFragment.class.getDeclaredMethod(
                "onZoomChanged", int.class, float.class);
        onZoomChanged.setAccessible(true);
        onZoomChanged.invoke(preview, 0, 2.0f);
        assertEquals("放大时不标记为用户暂停", false, userPausedField.get(preview));
    }

    @Test
    public void previewPagerInsetsReserveTopAndBottomChromeForCenteredImage() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        assertNotNull(parse);
        bind(parse, DouyinParser.parse(new JSONObject(albumJson(
                "https://v3-web.douyinvod.com/a.jpg"))));
        idle();
        openPreview(parse, 0);
        parse.getChildFragmentManager().executePendingTransactions();
        DialogFragment preview = (DialogFragment) parse.getChildFragmentManager()
                .findFragmentByTag("image_preview");
        assertNotNull(preview);
        View root = preview.getView();
        assertNotNull(root);

        int width = 1080;
        int height = 2408;
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        Method updateInsets = ImagePreviewDialogFragment.class.getDeclaredMethod(
                "updatePagerContentInsets");
        updateInsets.setAccessible(true);
        updateInsets.invoke(preview);

        View pager = root.findViewById(R.id.preview_pager);
        View topBar = root.findViewById(R.id.preview_top_bar);
        View bottomPanel = root.findViewById(R.id.preview_bottom_panel);
        assertTrue("顶部图片区域必须避开顶部控制栏",
                pager.getPaddingTop() >= topBar.getBottom());
        assertTrue("底部图片区域必须完整避开底部保存栏，避免图片整体偏下",
                pager.getPaddingBottom() >= bottomPanel.getHeight()
                        + Math.round(12 * root.getResources().getDisplayMetrics().density));
        assertTrue("扣除顶部与底部控制区后仍应有可显示区域",
                pager.getHeight() - pager.getPaddingTop() - pager.getPaddingBottom() > 0);
    }

    private static void restoreCenterIdle(DownloadCenter center) throws Exception {
        Field stateField = DownloadCenter.class.getDeclaredField("state");
        stateField.setAccessible(true);
        stateField.set(center, new DownloadCenter.State());
    }

    private static void waitCenterIdle(DownloadCenter center, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (center.isRunning() && System.currentTimeMillis() < deadline) {
            idle();
            Thread.sleep(20);
        }
        idle();
    }

    private static void openPreview(ParseFragment fragment, int index) throws Exception {
        Method open = ParseFragment.class.getDeclaredMethod("openImagePreview", int.class);
        open.setAccessible(true);
        open.invoke(fragment, index);
        idle();
    }

    private static void bind(ParseFragment fragment, Aweme aweme) throws Exception {
        Method bind = ParseFragment.class.getDeclaredMethod("bind", Aweme.class);
        bind.setAccessible(true);
        bind.invoke(fragment, aweme);
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static String albumJson(String... urls) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"aweme_id\":\"7300000000000000099\",\"aweme_type\":68,")
                .append("\"desc\":\"预览保存测试\",\"author\":{\"nickname\":\"测试作者\"},\"images\":[");
        for (int i = 0; i < urls.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"url_list\":[\"").append(urls[i]).append("\"]}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String liveAlbumJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000098\","
                + "\"aweme_type\":68,"
                + "\"desc\":\"Live 预览保存测试\","
                + "\"author\":{\"nickname\":\"测试作者\"},"
                + "\"images\":[{"
                + "  \"url_list\":[\"https://v3-web.douyinvod.com/cover.jpg\"],"
                + "  \"live_photo_type\":1,"
                + "  \"video\":{\"play_addr\":{\"url_list\":[\"https://v3-web.douyinvod.com/live.mp4\"]}}"
                + "}]}";
    }
}
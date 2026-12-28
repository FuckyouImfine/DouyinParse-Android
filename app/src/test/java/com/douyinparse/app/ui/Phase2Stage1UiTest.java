package com.douyinparse.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;


import com.douyinparse.app.MainActivity;
import com.douyinparse.app.R;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.DownloadCenter;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;

import java.util.Collections;

/** Stage 1B：P2-03 下载状态字段展示与 P2-06 未知域名/多链接提示文案。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class Phase2Stage1UiTest {

    @Test
    public void doneTaskWithCaveatShowsDiagnosticMessageInsteadOfPlainDone() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        DownloadCenter.TaskState item = new DownloadCenter.TaskState(new DownloadCenter.Task(
                "https://sns-img-bd.xhscdn.com/a.jpg", "IMG_00001.jpg", "", "title",
                DownloadCenter.Kind.IMAGE, PlatformType.XHS, ".jpg", "红书解析"));
        item.status = DownloadCenter.ItemStatus.DONE;
        item.percent = 100;
        item.progress = 100;
        item.bytes = 10;
        item.totalBytes = 10;
        item.visibilityRisk = true;
        item.mediaLibraryVisibilityConfirmed = false;
        item.publishState = "NON_ATOMIC_FALLBACK";
        item.message = "已保存（非原子提交，存在可见性风险）";

        DownloadTaskAdapter adapter = new DownloadTaskAdapter();
        adapter.submit(Collections.singletonList(item));
        DownloadTaskAdapter.Holder holder = adapter.onCreateViewHolder(
                new FrameLayout(activity), 0);
        adapter.onBindViewHolder(holder, 0);
        TextView speed = holder.itemView.findViewById(R.id.download_item_speed);
        assertEquals("已保存（非原子提交，存在可见性风险）", speed.getText().toString());
        TextView status = holder.itemView.findViewById(R.id.download_item_status);
        assertEquals("已完成", status.getText().toString());
    }

    @Test
    public void unknownHostEmptyAndMultiLinkToastsMentionBothPlatforms() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                Context.CLIPBOARD_SERVICE);

        ShadowToast.reset();
        clipboard.setPrimaryClip(ClipData.newPlainText("share", "https://www.bilibili.com/"));
        activity.findViewById(R.id.btn_paste).performClick();
        idle();
        assertEquals("请输入抖音、小红书或快手分享链接", ShadowToast.getTextOfLatestToast());

        ShadowToast.reset();
        TextView input = activity.findViewById(R.id.input_text);
        input.setText("https://www.xiaohongshu.com/explore/a,"
                + "https://www.xiaohongshu.com/explore/b");
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertEquals("请检查输入内容，仅支持抖音、小红书或快手分享链接",
                ShadowToast.getTextOfLatestToast());

        ShadowToast.reset();
        input.setText("");
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertEquals("请先粘贴抖音、小红书或快手分享链接", ShadowToast.getTextOfLatestToast());
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}

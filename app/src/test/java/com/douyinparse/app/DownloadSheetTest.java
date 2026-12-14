package com.douyinparse.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.os.Looper;
import android.view.View;

import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.util.DownloadCenter;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloadSheetTest {

    @Test
    public void sheetPopsUpAndCanBeCollapsed() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        DownloadCenter center = DownloadCenter.get(activity);
        DownloadCenter.TaskState task = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/a.mp4", "海边的日落",
                        "", "海边的日落也太治愈了", DownloadCenter.Kind.VIDEO));
        task.status = DownloadCenter.ItemStatus.DOWNLOADING;
        task.percent = 42;
        DownloadCenter.State state = new DownloadCenter.State();
        state.running = true;
        state.total = 1;
        state.finished = 0;
        state.tasks = Collections.singletonList(task);
        Field stateField = DownloadCenter.class.getDeclaredField("state");
        stateField.setAccessible(true);
        stateField.set(center, state);

        ParseFragment parse = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(parse);
        Method show = ParseFragment.class.getDeclaredMethod("showDownloadSheet");
        show.setAccessible(true);
        show.invoke(parse);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull("下载开始后应自动弹出下载任务弹层", dialog);
        assertTrue(dialog.isShowing());
        assertNotNull(dialog.findViewById(R.id.download_list));

        dialog.findViewById(R.id.download_close).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertFalse("点收起后弹层应关闭", dialog.isShowing());
        View headerDownload = activity.findViewById(R.id.btn_header_download);
        assertNotNull(headerDownload);
        assertTrue("收起后右上角应保留下载入口",
                headerDownload.getVisibility() == View.VISIBLE);

        stateField.set(center, new DownloadCenter.State());
    }
}